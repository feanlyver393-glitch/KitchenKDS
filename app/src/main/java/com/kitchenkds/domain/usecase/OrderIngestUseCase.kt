package com.kitchenkds.domain.usecase

import com.kitchenkds.core.log.RingLog
import com.kitchenkds.data.parser.GarbledFrameFilter
import com.kitchenkds.data.parser.RawFrame
import com.kitchenkds.data.repository.OrderRepository
import com.kitchenkds.domain.model.Order
import com.kitchenkds.domain.model.OrderItem
import com.kitchenkds.domain.model.OrderKind
import com.kitchenkds.domain.model.StapleGrouping
import com.kitchenkds.domain.order.ReprintDeduplicator
import com.kitchenkds.domain.parser.CancelMatcher
import com.kitchenkds.domain.parser.CancelSignal

/**
 * 入库前的"取消 / 重单 / 移桌"闸门（V5.5）。
 *
 *  ① 取消单（-N취소）
 *     → 在该桌**所有**未完成订单里倒序找目标（未出餐优先、已出餐兜底）
 *     → 按份数扣减；扣完则打 isCancelled（UI 双红线）；整单全取消则收卡
 *
 *  ② 取消后重新下单 → 复活同名菜（同样按整桌范围）
 *
 *  ③ Easy POS 移桌帧（TABLE_MOVE）
 *     → 情况 A：整桌迁移（改桌号 + 记录来源桌）
 *     → 情况 B：部分迁移（按份数搬运，保留出餐状态）
 *     → 情况 C：源桌已无活跃单 → 以目标桌入库兜底，绝不产生 ? 号单
 *
 *  ④ 纯新单 / 混合单 → 剩下的菜组装成新卡插入
 */
class OrderIngestUseCase(
    private val repository: OrderRepository,
    private val assembleOrderUseCase: AssembleOrderUseCase
) {

    private companion object {
        const val TAG = "Ingest"
    }

    data class Outcome(
        val inserted: Boolean,
        val cancelledCount: Int = 0,
        val revivedCount: Int = 0,
        val tableNo: String = ""
    )

    suspend fun ingest(frame: RawFrame, seq: Int): Outcome {
        val order = assembleOrderUseCase.invoke(frame, seq) ?: return Outcome(false)

        // ── 【V5.8】纯乱码 UNKNOWN 帧拦截：不建 "?号" 卡片、不响铃 ──
        if (GarbledFrameFilter.shouldDrop(frame.kind, order.tableNo, order.allItems, frame.text())) {
            RingLog.w(TAG, "garbled unknown frame dropped")
            return Outcome(false)
        }

        // ── 移桌帧：不进普通单据流程 ──
        if (order.kind == OrderKind.TABLE_MOVE) return handleTableMove(order, seq)

        if (order.allItems.isEmpty()) return Outcome(false)

        val cancelItems = order.allItems.filter { CancelSignal.isCancelLine(it.koreanName) }
        val normalItems = order.allItems.filterNot { CancelSignal.isCancelLine(it.koreanName) }

        var cancelled = 0
        var revived = 0

        // ── ⓪ 【V5.6 / V5.8.2】重打幂等去重（收紧版）──
        // 前提：本单是 REPRINT 且不含任何退菜行；仍按排序后的整单签名比对同桌未取消活跃单。
        // V5.8.1 现场误删：NEW 首单后的正常带空格加单（REPRINT ... 1 추가, compact=false）被 90 秒窗口丢弃。
        // V5.8.2 仅两类高置信度场景静默丢弃（不 save、不改数量、不响铃）：
        //   场景 A：POS 无空格紧凑重打（1추가）+ 命中活跃 REPRINT（非 NEW）+ 5 分钟内；
        //   场景 B：同帧粘包拆出的重复追加子段（fromGluedSplit=true）+ 5 秒内。
        // 命中 NEW 首单（existing_is_new）或带空格加单命中活跃 REPRINT 90 秒内（spaced_add）→ 放行并只记观测日志。
        if (order.kind == OrderKind.REPRINT && cancelItems.isEmpty()) {
            val active = repository.activeOrdersByTable(order.tableNo)
            val decision = ReprintDeduplicator.decide(
                incoming = order,
                activeOrders = active.map { existing ->
                    ReprintDeduplicator.Candidate(
                        orderId = existing.id,
                        receivedAtMillis = existing.receivedAtMillis,
                        items = existing.allItems,
                        kind = existing.kind
                    )
                },
                nowMillis = order.receivedAtMillis
            )
            when (decision) {
                is ReprintDeduplicator.Decision.Drop -> {
                    RingLog.d(
                        TAG,
                        "duplicate reprint dropped table=" + order.tableNo +
                            " items=" + order.allItems.size +
                            " compact=" + order.hasCompactReprintAdd +
                            " gluedSplit=" + order.fromGluedSplit +
                            " existing=" + decision.existingId +
                            " elapsed=" + decision.elapsedMs + "ms" +
                            " reason=" + decision.reason
                    )
                    return Outcome(false, 0, 0, order.tableNo)
                }
                is ReprintDeduplicator.Decision.AllowObserved -> {
                    RingLog.d(
                        TAG,
                        "reprint-like allowed table=" + order.tableNo +
                            " items=" + order.allItems.size +
                            " compact=" + order.hasCompactReprintAdd +
                            " existing=" + decision.existingId +
                            " elapsed=" + decision.elapsedMs + "ms" +
                            " reason=" + decision.reason
                    )
                }
                ReprintDeduplicator.Decision.Allow -> Unit
            }
        }

        // ── ① 处理取消项（整桌范围匹配） ──
        if (cancelItems.isNotEmpty()) {
            for (cancel in cancelItems) {
                val realName = CancelSignal.stripCancel(cancel.koreanName)
                if (realName.isEmpty()) continue
                val qty = CancelSignal.extractCancelQuantity(
                    cancel.rawLine.ifBlank { cancel.koreanName }
                )
                val hit = repository.findCancelTarget(order.tableNo, realName)
                if (hit != null && repository.applyCancel(hit, qty)) {
                    cancelled++
                } else {
                    RingLog.w(TAG, "cancel target not found: " + realName + " table=" + order.tableNo)
                }
            }
            // 纯取消单：到此为止，绝不插入新卡
            if (normalItems.isEmpty()) {
                RingLog.d(TAG, "pure cancel order, merged " + cancelled + " item(s)")
                return Outcome(false, cancelled, 0, order.tableNo)
            }
        }

        // ── ② 正常项：先尝试"复活"该桌任一未完成单里被取消的同名菜 ──
        val candidates = repository.activeOrdersByTable(order.tableNo).flatMap { it.allItems }
        val remaining = ArrayList<OrderItem>(normalItems.size)
        for (item in normalItems) {
            val hit = CancelMatcher.findTarget(
                candidates = candidates,
                cancelName = item.koreanName,
                includeCancelled = true
            )
            if (hit != null && hit.isCancelled) {
                repository.reviveItem(hit.id, item.quantity)
                revived++
                RingLog.d(TAG, "revived: " + item.koreanName + " qty=" + item.quantity)
            } else {
                remaining.add(item)
            }
        }

        if (remaining.isEmpty()) {
            return Outcome(false, cancelled, revived, order.tableNo)
        }

        // ── ②.5 同桌归拢：整张加单只有「主食加倍」且该桌已有主食 → 并入那张卡 ──
        if (remaining.all { StapleGrouping.isDoubler(it) } &&
            repository.appendDoublersToTable(order.tableNo, remaining)
        ) {
            RingLog.d(
                TAG,
                "doubler merged into table card: table=" + order.tableNo + " items=" + remaining.size
            )
            return Outcome(true, cancelled, revived, order.tableNo)
        }

        // ── ③ 剩下的作为新卡插入 ──
        val toInsert = Order.assemble(
            tableNo = order.tableNo,
            kind = order.kind,
            receivedAtMillis = order.receivedAtMillis,
            seq = order.seq,
            items = remaining
        )
        repository.save(toInsert, frame.text())
        RingLog.d(
            TAG,
            "inserted table=" + toInsert.tableNo +
                " items=" + remaining.size + " cancelled=" + cancelled + " revived=" + revived
        )
        return Outcome(true, cancelled, revived, order.tableNo)
    }

    // ───────────────── 移桌 ─────────────────

    private suspend fun handleTableMove(order: Order, seq: Int): Outcome {
        val from = order.movedFromTable.orEmpty()
        val to = order.tableNo
        if (from.isBlank() || to.isBlank() || from == to) {
            RingLog.w(TAG, "table move invalid from=[" + from + "] to=[" + to + "]")
            return Outcome(false, tableNo = to)
        }

        val sourceOrders = repository.activeOrdersByTable(from)
        val movedItems = order.allItems

        // ── 情况 C：源桌在 KDS 里已无未完成单 ──
        if (sourceOrders.isEmpty()) {
            if (movedItems.isEmpty()) {
                RingLog.w(TAG, "table move " + from + " -> " + to + " without source and without items")
                return Outcome(false, tableNo = to)
            }
            val fallback = Order.assemble(
                tableNo = to,
                kind = OrderKind.TABLE_MOVE,
                receivedAtMillis = order.receivedAtMillis,
                seq = seq,
                items = movedItems
            ).copy(movedFromTable = from)
            repository.save(fallback, "")
            RingLog.w(
                TAG,
                "move fallback (no source): inserted at " + to + " items=" + movedItems.size + " from=" + from
            )
            return Outcome(true, tableNo = to)
        }

        val sourceItems = sourceOrders.flatMap { it.allItems }.filter { !it.isCancelled }
        val wholeMove = movedItems.isEmpty() || sameItemSet(sourceItems, movedItems)

        // ── 情况 A：整桌迁移 ──
        if (wholeMove) {
            for (src in sourceOrders) repository.retable(src.id, to, from)
            RingLog.d(
                TAG,
                "move whole table " + from + " -> " + to + " orders=" + sourceOrders.size +
                    " items=" + sourceItems.size
            )
            return Outcome(true, tableNo = to)
        }

        // ── 情况 B：部分迁移 ──
        val target = repository.ensureMoveTargetOrder(to, from, seq)
        val movedQty = repository.moveItems(from, target, movedItems)
        RingLog.d(
            TAG,
            "move partial " + from + " -> " + to + " movedQty=" + movedQty +
                " sourceOrders=" + sourceOrders.size
        )
        return Outcome(true, tableNo = to)
    }

    /** 源桌活跃菜品与移桌单里的菜品集合是否完全一致（名称 + 数量） */
    private fun sameItemSet(source: List<OrderItem>, moved: List<OrderItem>): Boolean {
        if (source.size != moved.size) return false
        val a = source.groupBy { normalizeName(it.koreanName) }
            .mapValues { entry -> entry.value.sumOf { it.quantity } }
        val b = moved.groupBy { normalizeName(it.koreanName) }
            .mapValues { entry -> entry.value.sumOf { it.quantity } }
        if (a.keys != b.keys) return false
        return a.all { (key, qty) -> b[key] == qty }
    }

    private fun normalizeName(raw: String): String =
        raw.replace(Regex("\\s+"), "").uppercase()
}
