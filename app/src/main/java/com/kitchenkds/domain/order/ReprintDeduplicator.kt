package com.kitchenkds.domain.order

import com.kitchenkds.domain.model.Order
import com.kitchenkds.domain.model.OrderItem
import com.kitchenkds.domain.model.OrderKind
import com.kitchenkds.domain.parser.CancelSignal

/**
 * 【V5.6】重打（REPRINT）幂等去重。
 *
 * 现场问题：收银员点"厨房重打"或重新保存桌台时，Easy POS 会再下发一张内容完全相同的
 * REPRINT 小票 —— 菜品顺序被按后台商品库重排、数量与 추가 之间的空格消失（1추가）。
 * 旧逻辑不校验，直接 insert + 再次响铃，屏幕上就多出一张一模一样的卡。
 *
 * 判定规则（三条同时满足才丢）：
 *   ① 新单是 REPRINT，且不含任何退菜行（-N취소）—— 退菜/换菜混合单必须走原逻辑；
 *   ② 与该桌某张活跃单的菜品签名完全一致（名称+规格+数量，排序后比较，忽略票面顺序）；
 *   ③ 时间差在窗口内：紧凑重打（1추가）5 分钟，普通重打 90 秒。
 *
 * 边界：已完成/已划单不在 activeOrders 里（天然放行）；超过窗口放行；部分重合放行。
 */
object ReprintDeduplicator {

    /** 紧凑重打（1추가）的时间窗：5 分钟 */
    const val COMPACT_WINDOW_MS = 300_000L

    /** 普通重打（1 추가）的时间窗：90 秒 */
    const val NORMAL_WINDOW_MS = 90_000L

    /** 一道菜的标准化签名 */
    data class ItemKey(val name: String, val spec: String, val quantity: Int)

    /** 桌面上的一张活跃单快照 */
    data class Candidate(
        val orderId: String,
        val receivedAtMillis: Long,
        val items: List<OrderItem>
    )

    /** 数字紧贴 추가："1추가"（正常加单是 "1 추가"，不会命中） */
    private val compactAddSuffix = Regex("\\d+추가\\s*$")
    private val spaces = Regex("\\s+")

    /** 该行是不是 POS 重打特有的紧凑追加行 */
    fun isCompactAddLine(raw: String): Boolean = compactAddSuffix.containsMatchIn(raw)

    /** 时间窗：紧凑重打宽一点，普通重打窄一点 */
    fun windowMs(compact: Boolean): Long =
        if (compact) COMPACT_WINDOW_MS else NORMAL_WINDOW_MS

    /** 标准化签名：忽略顺序、忽略已取消条目 */
    fun signature(items: List<OrderItem>): List<ItemKey> =
        items.asSequence()
            .filterNot { it.isCancelled }
            .map { ItemKey(normalize(it.koreanName), it.unitHint ?: "", it.quantity) }
            .sortedWith(compareBy({ it.name }, { it.spec }, { it.quantity }))
            .toList()

    /**
     * 在活跃单里找"重复重打单"。
     * @return 命中的活跃单；null = 不是重复单，应正常入库
     */
    fun findDuplicate(
        incoming: Order,
        activeOrders: List<Candidate>,
        nowMillis: Long
    ): Candidate? {
        if (incoming.kind != OrderKind.REPRINT) return null
        // 含退菜行的单是"退菜 / 换菜"，绝对不能当重复单丢掉
        if (incoming.allItems.any { CancelSignal.isCancelLine(it.koreanName) }) return null

        val incomingSignature = signature(incoming.allItems)
        if (incomingSignature.isEmpty()) return null

        val window = windowMs(incoming.hasCompactReprintAdd)
        for (candidate in activeOrders) {
            val elapsed = nowMillis - candidate.receivedAtMillis
            if (elapsed < 0L || elapsed > window) continue
            if (signature(candidate.items) == incomingSignature) return candidate
        }
        return null
    }

    private fun normalize(raw: String): String = spaces.replace(raw.trim(), "").uppercase()
}
