package com.kitchenkds.domain.order

import com.kitchenkds.domain.model.Order
import com.kitchenkds.domain.model.OrderItem
import com.kitchenkds.domain.model.OrderKind
import com.kitchenkds.domain.parser.CancelSignal

/**
 * 【V5.6 / V5.8.2】重打（REPRINT）幂等去重。
 *
 * 现场问题：收银员点"厨房重打"或重新保存桌台时，Easy POS 会再下发一张内容完全相同的
 * REPRINT 小票 —— 菜品顺序被按后台商品库重排、数量与 추가 之间的空格消失（1추가）。
 *
 * 【V5.8.2 收紧】v5.8.1 现场误删：NEW 首单之后 32 秒来的正常带空格加单
 * （REPRINT "명품양갈비(250g) 1 추가"，compact=false）被 90 秒兜底窗口当成重复重打静默丢弃。
 * 现规则（前提：incoming.kind == REPRINT 且不含任何退菜行；按排序后的整单签名比对同桌活跃单）：
 *
 *   ① 绝不拿 REPRINT 去丢 NEW 首单：签名命中 existing.kind == NEW → 放行入库并响铃，
 *      仅记录观测日志 reason=existing_is_new（便于观察 POS 是否会对 NEW 首单重复重打）。
 *   ② 取消带空格 "N 추가"（compact=false）的 90 秒丢弃窗口：不是同帧粘包拆出的重复子段时
 *      一律放行入库并响铃；命中活跃 REPRINT 且 90 秒内仅记录观测日志 reason=spaced_add。
 *   ③ 仅以下两类高置信度场景静默丢弃：
 *        场景 A（POS 无空格紧凑重打）：compact=true（"1추가"）+ existing.kind == REPRINT
 *               + 签名一致 + elapsedMs ∈ 0..300_000（5 分钟）→ reason=compact_reprint
 *        场景 B（同帧粘包拆出的重复追加子段）：fromGluedSplit=true + 签名一致
 *               + elapsedMs ∈ 0..5_000（5 秒）→ reason=glued_split
 *      （场景 B 优先于规则①：粘包首段通常被识别为 NEW，但同帧拆出的重复子段仍必须丢弃）
 *
 * 边界：已完成/已划单不在 activeOrders 里（天然放行）；超过窗口放行；部分重合放行。
 */
object ReprintDeduplicator {

    /** 场景 A：紧凑重打（1추가）的时间窗：5 分钟 */
    const val COMPACT_WINDOW_MS = 300_000L

    /** 带空格加单（N 추가）的观测窗口：仅用于打印观测日志，不再作为丢弃窗口 */
    const val SPACED_OBSERVE_WINDOW_MS = 90_000L

    /** 场景 B：同帧粘包拆出的重复子段的时间窗：5 秒 */
    const val GLUED_SPLIT_WINDOW_MS = 5_000L

    const val REASON_EXISTING_IS_NEW = "existing_is_new"
    const val REASON_SPACED_ADD = "spaced_add"
    const val REASON_COMPACT_REPRINT = "compact_reprint"
    const val REASON_GLUED_SPLIT = "glued_split"

    /** 一道菜的标准化签名 */
    data class ItemKey(val name: String, val spec: String, val quantity: Int)

    /** 桌面上的一张活跃单快照 */
    data class Candidate(
        val orderId: String,
        val receivedAtMillis: Long,
        val items: List<OrderItem>,
        val kind: OrderKind = OrderKind.NEW
    )

    /** 去重判定结果 */
    sealed interface Decision {
        /** 高置信度重复 → 静默丢弃（不 save、不响铃） */
        data class Drop(val existingId: String, val elapsedMs: Long, val reason: String) : Decision

        /** 放行入库并响铃，但记录观测日志（existing_is_new / spaced_add） */
        data class AllowObserved(val existingId: String, val elapsedMs: Long, val reason: String) : Decision

        /** 无命中或超出窗口 → 正常放行，不额外打日志 */
        data object Allow : Decision
    }

    /** 数字紧贴 추가："1추가"（正常加单是 "1 추가"，不会命中） */
    private val compactAddSuffix = Regex("\\d+추가\\s*$")
    private val spaces = Regex("\\s+")

    /** 该行是不是 POS 重打特有的紧凑追加行 */
    fun isCompactAddLine(raw: String): Boolean = compactAddSuffix.containsMatchIn(raw)

    /** 标准化签名：忽略顺序、忽略已取消条目 */
    fun signature(items: List<OrderItem>): List<ItemKey> =
        items.asSequence()
            .filterNot { it.isCancelled }
            .map { ItemKey(normalize(it.koreanName), it.unitHint ?: "", it.quantity) }
            .sortedWith(compareBy({ it.name }, { it.spec }, { it.quantity }))
            .toList()

    /**
     * 【V5.8.2】去重判定：仅返回高置信度重复（Drop）；其余情况放行（含观测日志）。
     */
    fun decide(
        incoming: Order,
        activeOrders: List<Candidate>,
        nowMillis: Long
    ): Decision {
        if (incoming.kind != OrderKind.REPRINT) return Decision.Allow
        // 含退菜行的单是"退菜 / 换菜"，绝对不能当重复单丢掉
        if (incoming.allItems.any { CancelSignal.isCancelLine(it.koreanName) }) return Decision.Allow

        val incomingSignature = signature(incoming.allItems)
        if (incomingSignature.isEmpty()) return Decision.Allow

        val compact = incoming.hasCompactReprintAdd
        val glued = incoming.fromGluedSplit

        var drop: Decision.Drop? = null
        var observed: Decision.AllowObserved? = null

        for (candidate in activeOrders) {
            val elapsed = nowMillis - candidate.receivedAtMillis
            if (elapsed < 0L) continue
            if (signature(candidate.items) != incomingSignature) continue

            // 场景 B：同帧粘包拆出的重复追加子段（5 秒内）→ 静默丢弃（优先于规则 ①）
            if (glued && elapsed <= GLUED_SPLIT_WINDOW_MS) {
                val d = Decision.Drop(candidate.orderId, elapsed, REASON_GLUED_SPLIT)
                if (drop == null || elapsed < drop.elapsedMs) drop = d
                continue
            }

            // 规则 ①：绝不拿 REPRINT 去丢 NEW 首单，仅记录观测日志
            if (candidate.kind == OrderKind.NEW) {
                if (observed == null || elapsed < observed.elapsedMs) {
                    observed = Decision.AllowObserved(candidate.orderId, elapsed, REASON_EXISTING_IS_NEW)
                }
                continue
            }

            // 规则 ②：带空格的 "N 추가"（且非粘包拆出）不再丢弃，90 秒内仅做观测
            if (!compact) {
                if (elapsed <= SPACED_OBSERVE_WINDOW_MS) {
                    if (observed == null || elapsed < observed.elapsedMs) {
                        observed = Decision.AllowObserved(candidate.orderId, elapsed, REASON_SPACED_ADD)
                    }
                }
                continue
            }

            // 场景 A：POS 无空格紧凑重打（1추가）命中活跃 REPRINT，5 分钟内 → 静默丢弃
            if (elapsed <= COMPACT_WINDOW_MS) {
                val d = Decision.Drop(candidate.orderId, elapsed, REASON_COMPACT_REPRINT)
                if (drop == null || elapsed < drop.elapsedMs) drop = d
            }
        }

        return drop ?: observed ?: Decision.Allow
    }

    /**
     * 兼容旧调用：仅返回"会被静默丢弃"的命中活跃单；放行（含观测放行）返回 null。
     */
    fun findDuplicate(
        incoming: Order,
        activeOrders: List<Candidate>,
        nowMillis: Long
    ): Candidate? {
        val decision = decide(incoming, activeOrders, nowMillis)
        if (decision !is Decision.Drop) return null
        return activeOrders.firstOrNull { it.orderId == decision.existingId }
    }

    private fun normalize(raw: String): String = spaces.replace(raw.trim(), "").uppercase()
}
