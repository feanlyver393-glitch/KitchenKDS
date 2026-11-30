package com.kitchenkds.data.repository

import com.kitchenkds.core.log.RingLog
import com.kitchenkds.data.local.OrderDao
import com.kitchenkds.data.local.OrderMapper.toDomain
import com.kitchenkds.data.local.OrderMapper.toEntity
import com.kitchenkds.data.local.OrderMapper.toItemEntities
import com.kitchenkds.data.local.OrderMapper.toItemEntity
import com.kitchenkds.data.local.entity.OrderWithItems
import com.kitchenkds.domain.model.Order
import com.kitchenkds.domain.model.OrderItem
import com.kitchenkds.domain.model.OrderKind
import com.kitchenkds.domain.model.StapleGrouping
import com.kitchenkds.domain.parser.CancelMatcher
import com.kitchenkds.domain.parser.CancelSignal
import java.util.UUID
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

/** 取消命中的目标：哪张单、哪个菜、是否已出餐 */
data class CancelTarget(
    val order: Order,
    val item: OrderItem,
    /** true = 该菜已出餐，走"已出餐兜底"那一档 */
    val served: Boolean
)

/**
 * V5.5 仓储。
 *
 * 与旧版的关键差异：
 *   ① 取消（-N취소）不再只看"该桌最新一张单"，而是遍历该桌**全部未完成订单**
 *      （NEW 首单 + 所有 REPRINT 加单），按"新 → 旧"倒序、未出餐优先匹配；
 *   ② 支持按取消份数扣减（-2취소 只退 2 份，不会整条划掉）；
 *   ③ 新增 Easy POS 移桌所需的改桌号 / 部分搬菜品能力。
 */
class OrderRepository(private val dao: OrderDao) {

    private companion object {
        const val TAG = "OrderRepo"
    }

    val activeOrders: Flow<List<Order>> =
        dao.observeActiveOrders().map { rows -> rows.map { it.toDomain() } }

    val historyOrders: Flow<List<Order>> =
        dao.observeHistoryOrders().map { rows -> rows.map { it.toDomain() } }

    suspend fun save(order: Order, rawText: String = "") {
        try {
            dao.insertFull(order.toEntity(rawText), order.toItemEntities())
            RingLog.d(TAG, "saved table=" + order.tableNo + " items=" + order.allItems.size)
        } catch (t: Throwable) {
            RingLog.e(TAG, "save fail: " + t.message)
        }
    }

    suspend fun setItemDone(itemId: String, done: Boolean) = dao.setItemDone(itemId, done)

    suspend fun latestActiveByTable(tableNo: String): Order? =
        dao.loadLatestActiveByTable(tableNo)?.toDomain()

    /** 该桌号下所有未完成订单（NEW + REPRINT），新的在前 */
    suspend fun activeOrdersByTable(tableNo: String): List<Order> =
        dao.loadActiveByTable(tableNo).map { it.toDomain() }

    // ───────────────── 取消（-N취소） ─────────────────

    /**
     * 【V5.5】在整桌范围内找取消目标。
     *
     * 顺序：该桌所有未完成订单（新单在前）→ 单内菜品 sortIndex 倒序（后打的先退）。
     * 两级优先：① 未出餐（isDone = false） ② 已出餐兜底（isDone = true）。
     * 全程跳过已经取消过的条目，避免同一道菜被退两次。
     */
    suspend fun findCancelTarget(tableNo: String, cancelName: String): CancelTarget? {
        val orders = dao.loadActiveByTable(tableNo).map { it.toDomain() }
        if (orders.isEmpty()) {
            RingLog.w(TAG, "cancel target not found: " + cancelName + " table=" + tableNo + " (no active order)")
            return null
        }

        val flat = ArrayList<Triple<Order, OrderItem, Boolean>>(orders.size * 3)
        for (order in orders) {
            // 同一张单里，后打的行先退（sortIndex 倒序）
            for (item in order.allItems.sortedByDescending { it.sortIndex }) {
                flat.add(Triple(order, item, item.isDone))
            }
        }

        // ① 未出餐优先
        val fresh = flat.filter { !it.second.isCancelled && !it.second.isDone }
        val freshHit = CancelMatcher.findTarget(fresh.map { it.second }, cancelName)
        if (freshHit != null) {
            val row = fresh.first { it.second.id == freshHit.id }
            RingLog.d(TAG, "cancel hit (not served): " + freshHit.koreanName + " table=" + tableNo + " order=" + row.first.id)
            return CancelTarget(row.first, row.second, false)
        }

        // ② 已出餐兜底：也要划线，防止后厨再端上桌
        val served = flat.filter { !it.second.isCancelled && it.second.isDone }
        val servedHit = CancelMatcher.findTarget(served.map { it.second }, cancelName)
        if (servedHit != null) {
            val row = served.first { it.second.id == servedHit.id }
            RingLog.d(TAG, "cancel hit (served fallback): " + servedHit.koreanName + " table=" + tableNo + " order=" + row.first.id)
            return CancelTarget(row.first, row.second, true)
        }

        RingLog.w(
            TAG,
            "cancel target not found: " + cancelName + " table=" + tableNo +
                " activeOrders=" + orders.size + " items=" + flat.size
        )
        return null
    }

    /**
     * 执行取消：
     *   - 退出份数 < 菜品数量 → 只扣减数量（剩几份还能继续上）；
     *   - 退出份数 >= 菜品数量 → 整条标 isCancelled（UI 画双红线）；已出餐的保留出餐态；
     *   - 该单所有菜品都被取消 → 整单按"完成"收掉，避免空卡占屏。
     */
    suspend fun applyCancel(target: CancelTarget, quantity: Int): Boolean {
        val qty = quantity.coerceIn(1, 99)
        val item = target.item
        if (item.quantity > qty) {
            val left = item.quantity - qty
            dao.setItemQuantity(item.id, left)
            RingLog.d(
                TAG,
                "cancel partial name=" + item.koreanName + " qty=" + qty + " left=" + left
            )
        } else {
            if (target.served) {
                // 已出餐：只打取消标，保留 isDone，后厨仍能看到"这盘已经出过"
                dao.setItemCancelled(item.id, true)
            } else {
                dao.applyCancel(item.id)
            }
            RingLog.d(
                TAG,
                "cancel full name=" + item.koreanName + " served=" + target.served + " order=" + target.order.id
            )
        }

        // 整单全取消 → 收卡（与"整单完成"同一套状态字段）
        val reloaded = dao.loadOrder(target.order.id)?.toDomain()
        if (reloaded != null && reloaded.allItems.isNotEmpty() &&
            reloaded.allItems.all { it.isCancelled }
        ) {
            dao.markCompleted(target.order.id, System.currentTimeMillis())
            RingLog.d(
                TAG,
                "order fully cancelled -> completed order=" + target.order.id +
                    " table=" + target.order.tableNo
            )
        }
        return true
    }

    // ───────────────── 移桌（Easy POS TABLE_MOVE） ─────────────────

    /** 情况 A：整单改桌号，并记录来源桌 */
    suspend fun retable(orderId: String, toTable: String, fromTable: String) {
        dao.retable(orderId, toTable, fromTable)
        RingLog.d(TAG, "retable order=" + orderId + " " + fromTable + " -> " + toTable)
    }

    /** 取目标桌的活跃单；没有就建一张空的移桌单 */
    suspend fun ensureMoveTargetOrder(toTable: String, fromTable: String, seq: Int): Order {
        val existing = dao.loadLatestActiveByTable(toTable)?.toDomain()
        if (existing != null) return existing
        val order = Order(
            tableNo = toTable,
            kind = OrderKind.TABLE_MOVE,
            receivedAtMillis = System.currentTimeMillis(),
            seq = seq,
            movedFromTable = fromTable
        )
        dao.insertFull(order.toEntity(""), emptyList())
        RingLog.d(TAG, "created move target order table=" + toTable + " from=" + fromTable)
        return order
    }

    /**
     * 情况 B：把 moved 里列出的菜品/份数从 fromTable 的活跃条目搬到 target。
     * 保留原条目的 isDone / isCancelled 状态；源单搬空则整单收掉。
     *
     * @return 实际搬走的份数
     */
    suspend fun moveItems(fromTable: String, target: Order, moved: List<OrderItem>): Int {
        var total = 0
        for (want in moved) {
            var remaining = want.quantity.coerceAtLeast(1)
            val sources = dao.loadActiveByTable(fromTable).map { it.toDomain() }
            for (source in sources) {
                if (remaining <= 0) break
                val candidates = source.allItems
                    .filter { !it.isCancelled }
                    .sortedByDescending { it.sortIndex }
                for (item in candidates) {
                    if (remaining <= 0) break
                    if (!CancelSignal.sameDish(item.koreanName, want.koreanName)) continue
                    if (item.quantity <= remaining) {
                        // 整条搬走
                        dao.moveItemToOrder(item.id, target.id)
                        remaining -= item.quantity
                        total += item.quantity
                    } else {
                        // 只搬一部分：源单减量，目标单插一条新明细
                        dao.setItemQuantity(item.id, item.quantity - remaining)
                        val movedItem = item.copy(
                            id = UUID.randomUUID().toString(),
                            quantity = remaining
                        )
                        dao.upsertItems(listOf(movedItem.toItemEntity(target.id)))
                        total += remaining
                        remaining = 0
                    }
                }
            }
            if (remaining > 0) {
                // 源单里已经没有同名条目（可能已被后厨点完成）→ 兜底补到目标桌，绝不漏单
                val extra = want.copy(id = UUID.randomUUID().toString(), quantity = remaining)
                dao.upsertItems(listOf(extra.toItemEntity(target.id)))
                total += remaining
                RingLog.w(TAG, "move fallback item=" + want.koreanName + " qty=" + remaining)
            }
        }

        // 源单搬空 / 全取消 → 收掉
        for (left in dao.loadActiveByTable(fromTable).map { it.toDomain() }) {
            if (left.allItems.isEmpty() || left.allItems.all { it.isCancelled }) {
                dao.markCompleted(left.id, System.currentTimeMillis())
                RingLog.d(TAG, "source order emptied -> completed order=" + left.id)
            }
        }

        // 重算目标单统计（foodItemCount / totalQuantity 等冗余列）
        val stored = dao.loadOrder(target.id)?.items.orEmpty().sortedBy { it.sortIndex }
        val rebuilt = Order.assemble(
            tableNo = target.tableNo,
            kind = target.kind,
            receivedAtMillis = target.receivedAtMillis,
            seq = target.seq,
            items = stored.map { it.toDomain() }
        ).copy(id = target.id, movedFromTable = target.movedFromTable)
        dao.insertFull(rebuilt.toEntity(""), rebuilt.toItemEntities())
        RingLog.d(TAG, "move done " + fromTable + " -> " + target.tableNo + " qty=" + total)
        return total
    }

    // ───────────────── 其他原有能力 ─────────────────

    /**
     * 【V5.3】同桌加单归拢：把"主食加倍"并入该桌最新未完成单（该桌必须已有主食）。
     */
    suspend fun appendDoublersToTable(tableNo: String, doublers: List<OrderItem>): Boolean {
        if (doublers.isEmpty()) return false
        val base = dao.loadLatestActiveByTable(tableNo)?.toDomain() ?: return false
        if (base.allItems.none { StapleGrouping.isStaple(it) }) return false

        val merged = Order.assemble(
            tableNo = base.tableNo,
            kind = base.kind,
            receivedAtMillis = base.receivedAtMillis,
            seq = base.seq,
            items = base.allItems + doublers
        ).copy(id = base.id, movedFromTable = base.movedFromTable)

        dao.insertFull(merged.toEntity(""), merged.toItemEntities())
        RingLog.d(TAG, "doublers appended order=" + base.id + " count=" + doublers.size)
        return true
    }

    suspend fun markItemCancelled(itemId: String) {
        dao.applyCancel(itemId)
        RingLog.d(TAG, "cancel item=" + itemId)
    }

    suspend fun reviveItem(itemId: String, quantity: Int) {
        dao.applyRevive(itemId, quantity)
        RingLog.d(TAG, "revive item=" + itemId + " qty=" + quantity)
    }

    suspend fun strikeThrough(orderId: String) {
        dao.strikeThrough(orderId, System.currentTimeMillis())
    }

    suspend fun undoStrikeThrough(orderId: String) = dao.undoStrikeThrough(orderId)

    suspend fun deleteHistory(ids: List<String>) = dao.deleteHistory(ids)

    /** V4：数据重置 / 定时清理 */
    suspend fun deleteEverything() {
        dao.deleteEverything()
        RingLog.w(TAG, "ALL ORDERS DELETED")
    }

    suspend fun loadOrder(orderId: String): Order? = dao.loadOrder(orderId)?.toDomain()

    suspend fun snapshotAll(): List<Order> {
        val orders = dao.loadAllOrders()
        val itemsByOrder = dao.loadAllItems().groupBy { it.orderId }
        return orders
            .sortedBy { it.receivedAtMillis }
            .map { entity ->
                OrderWithItems(entity, itemsByOrder[entity.id] ?: emptyList()).toDomain()
            }
    }

    suspend fun countActive(): Int = dao.countActive()

    suspend fun countHistory(): Int = dao.countHistory()
}
