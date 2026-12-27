package com.kitchenkds.domain.usecase

import com.kitchenkds.core.log.RingLog
import com.kitchenkds.data.local.OrderDao
import com.kitchenkds.data.local.entity.OrderEntity
import com.kitchenkds.data.local.entity.OrderItemEntity
import com.kitchenkds.data.local.entity.OrderWithItems
import com.kitchenkds.data.parser.RawFrame
import com.kitchenkds.data.pipeline.OrderPipeline
import com.kitchenkds.data.repository.OrderRepository
import com.kitchenkds.domain.dict.MenuDictionary
import com.kitchenkds.domain.model.Order
import com.kitchenkds.domain.model.OrderKind
import java.nio.charset.Charset
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * V5.8.2 热修复：REPRINT 去重过严导致正常加单被误删（OrderIngestUseCase 闸门收紧后的回归）。
 *
 * 覆盖 5 类边界：
 *   ① 12-27 真实复现：NEW 명품양갈비(250g) 1 后 32 秒来带空格加单（compact=false）→ 必须放行入库
 *   ② 防误伤 NEW + 紧凑 1추가 → 必须放行入库并记 reason=existing_is_new
 *   ③ 保留 6 号桌乱序紧凑重打拦截（命中活跃 REPRINT）→ 必须丢弃 reason=compact_reprint
 *   ④ 保留 12-26 粘包拆帧去重（fromGluedSplit=true）→ 只保留 1 份，过滤表头
 *   ⑤ 原有边界回归：已完成再加单放行 / 超过 5 分钟放行 / 退菜换菜混合单放行
 */
class IngestV582DedupTest {

    private val eucKr: Charset = try {
        Charset.forName("x-windows-949")
    } catch (t: Throwable) {
        Charset.forName("EUC-KR")
    }

    private lateinit var dao: FakeOrderDao
    private lateinit var repository: OrderRepository
    private lateinit var useCase: OrderIngestUseCase

    @Before
    fun setUp() {
        MenuDictionary.build()
        RingLog.clear()
        dao = FakeOrderDao()
        repository = OrderRepository(dao)
        useCase = OrderIngestUseCase(repository, AssembleOrderUseCase())
    }

    private fun frame(kind: OrderKind, vararg lines: String, at: Long): RawFrame =
        RawFrame(kind, lines.toList(), at)

    private fun ingest(frame: RawFrame, seq: Int = 1): OrderIngestUseCase.Outcome =
        runBlocking { useCase.ingest(frame, seq) }

    private fun active(tableNo: String): List<Order> = runBlocking { repository.activeOrdersByTable(tableNo) }

    // ── ① 12-27 真实复现：NEW 首单 32 秒后的带空格加单必须放行 ──
    @Test
    fun spacedAddAfterNewOrderIsInserted() {
        val t0 = 1_766_000_000_000L
        val first = ingest(frame(OrderKind.NEW, "[주문서]", "[] 1", "명품양갈비(250g)   1", at = t0))
        assertTrue("NEW 首单应正常入库", first.inserted)
        val existingId = active("1").single().id

        val add = ingest(
            frame(OrderKind.REPRINT, "[재주문서]", "[] 1", "명품양갈비(250g)   1 추가", at = t0 + 32_086L),
            seq = 2
        )
        assertTrue("V5.8.2：NEW 后 32 秒的带空格加单必须放行入库", add.inserted)

        val orders = active("1")
        assertEquals("应有两张卡（NEW 首单 + REPRINT 加单）", 2, orders.size)
        assertEquals(1, orders.count { it.kind == OrderKind.NEW })
        assertEquals(1, orders.count { it.kind == OrderKind.REPRINT })

        val log = RingLog.dump()
        assertTrue(
            "应输出 existing_is_new 观测日志，实际日志：\n" + log,
            log.contains(
                "reprint-like allowed table=1 items=1 compact=false existing=$existingId elapsed=32086ms reason=existing_is_new"
            )
        )
        assertFalse("绝不能再出现 duplicate reprint dropped", log.contains("duplicate reprint dropped"))
    }

    // ── ② 防误伤：NEW 首单后的紧凑 1추가 也必须放行（不得拿 REPRINT 丢 NEW） ──
    @Test
    fun compactAddAfterNewOrderIsInsertedWithExistingIsNewReason() {
        val t0 = 1_766_000_100_000L
        assertTrue(ingest(frame(OrderKind.NEW, "[주문서]", "[] 1", "참이슬   1", at = t0)).inserted)
        val existingId = active("1").single().id

        val add = ingest(
            frame(OrderKind.REPRINT, "[재주문서]", "[] 1", "참이슬   1추가", at = t0 + 20_000L),
            seq = 2
        )
        assertTrue("V5.8.2：命中 NEW 首单的 REPRINT（即使 compact=true）必须放行入库", add.inserted)
        assertEquals(2, active("1").size)

        val log = RingLog.dump()
        assertTrue(
            "应输出 existing_is_new 观测日志，实际日志：\n" + log,
            log.contains(
                "reprint-like allowed table=1 items=1 compact=true existing=$existingId elapsed=20000ms reason=existing_is_new"
            )
        )
        assertFalse("不得出现 duplicate reprint dropped", log.contains("duplicate reprint dropped"))
    }

    // ── ③ 保留原 6 号桌重打拦截：带空格首单后 79 秒乱序紧凑重打（命中活跃 REPRINT） ──
    @Test
    fun compactReprintAgainstActiveReprintIsStillDropped() {
        val t0 = 1_766_000_200_000L
        val original = ingest(
            frame(OrderKind.REPRINT, "[재주문서]", "[] 6", "참이슬   1", "옥수수튀김   1", "콜라   1", at = t0)
        )
        assertTrue("原始 REPRINT 单应入库", original.inserted)
        val existingId = active("6").single().id

        val reprint = ingest(
            frame(
                OrderKind.REPRINT, "[재주문서]", "[] 6",
                "참이슬   1추가", "콜라   1추가", "옥수수튀김   1추가",
                at = t0 + 79_000L
            ),
            seq = 2
        )
        assertFalse("紧凑 1추가 乱序重打命中活跃 REPRINT 必须拦截丢弃", reprint.inserted)
        assertEquals("被拦截后仍只有 1 张卡", 1, active("6").size)

        val log = RingLog.dump()
        assertTrue(
            "应输出带 reason=compact_reprint 的丢弃日志，实际日志：\n" + log,
            log.contains(
                "duplicate reprint dropped table=6 items=3 compact=true gluedSplit=false existing=$existingId elapsed=79000ms reason=compact_reprint"
            )
        )
    }

    // ── ④ 保留 12-26 粘包拆帧去重：同帧拆出的重复子段（fromGluedSplit=true）只保留 1 份 ──
    @Test
    fun gluedStickyPacketDuplicatesAreDropped() {
        val pipeline = OrderPipeline()
        val frames = ArrayList<RawFrame>()
        val text = listOf(
            "문 서]",
            "[] 8",
            "마파두부 1 추가",
            "주문  구분",
            "[] 8",
            "마파두부 1 추가",
            "주문  구분",
            "[] 8",
            "마파두부 1 추가"
        ).joinToString("\n") + "\n"
        pipeline.onData(text.toByteArray(eucKr), System.currentTimeMillis()) { frames.add(it) }
        pipeline.onEof(System.currentTimeMillis() + 1) { frames.add(it) }

        assertEquals("应拆成 3 段独立小票", 3, frames.size)
        assertFalse("首段是普通子帧，fromGluedSplit 必须为 false", frames[0].fromGluedSplit)
        assertTrue("第 2 段是同帧粘包拆出的重复子段，fromGluedSplit 必须为 true", frames[1].fromGluedSplit)
        assertTrue("EOF 切出的尾巴同属这次粘包拆分，fromGluedSplit 必须为 true", frames[2].fromGluedSplit)
        assertEquals(OrderKind.REPRINT, frames[1].kind)
        assertEquals(OrderKind.REPRINT, frames[2].kind)

        val outcomes = frames.mapIndexed { index, f -> ingest(f, index + 1) }
        assertTrue("首段应入库", outcomes[0].inserted)
        assertFalse("第 2 段重复子段应被丢弃", outcomes[1].inserted)
        assertFalse("第 3 段重复子段应被丢弃", outcomes[2].inserted)

        val orders = active("8")
        assertEquals("同帧粘包只保留 1 张卡", 1, orders.size)
        val item = orders.single().allItems.single()
        assertEquals("마파두부", item.koreanName)
        assertEquals("只保留 1 份（不能粘成 ×3）", 1, item.quantity)
        assertFalse("表头 주문 구분 不能作为菜品入库", item.koreanName.replace(" ", "").contains("주문구분"))

        val log = RingLog.dump()
        assertTrue("应输出 glued_split 丢弃原因，实际日志：\n" + log, log.contains("reason=glued_split"))
        assertTrue("丢弃日志应带 gluedSplit=true", log.contains("gluedSplit=true"))
    }

    // ── 附加：带空格加单命中活跃 REPRINT 90 秒内 → 放行 + 观测日志 spaced_add ──
    @Test
    fun spacedAddAgainstActiveReprintIsAllowedWithSpacedAddObservation() {
        val t0 = 1_766_000_300_000L
        assertTrue(ingest(frame(OrderKind.REPRINT, "[재주문서]", "[] 2", "볶음밥   1 추가", at = t0)).inserted)
        val existingId = active("2").single().id

        val again = ingest(
            frame(OrderKind.REPRINT, "[재주문서]", "[] 2", "볶음밥   1 추가", at = t0 + 30_000L),
            seq = 2
        )
        assertTrue("带空格加单即使命中活跃 REPRINT 也必须放行入库", again.inserted)
        assertEquals(2, active("2").size)

        val log = RingLog.dump()
        assertTrue(
            "应输出 spaced_add 观测日志，实际日志：\n" + log,
            log.contains(
                "reprint-like allowed table=2 items=1 compact=false existing=$existingId elapsed=30000ms reason=spaced_add"
            )
        )
        assertFalse("不得出现 duplicate reprint dropped", log.contains("duplicate reprint dropped"))
    }

    // ── ⑤ 原有边界回归：已完成再加单放行 ──
    @Test
    fun completedOrderThenAddIsAllowed() {
        val t0 = 1_766_000_400_000L
        assertTrue(ingest(frame(OrderKind.NEW, "[주문서]", "[] 3", "볶음밥   1", at = t0)).inserted)
        val order = active("3").single()
        runBlocking { repository.strikeThrough(order.id) }
        assertTrue("已划单完成 → 不在活跃单里", active("3").isEmpty())

        val add = ingest(
            frame(OrderKind.REPRINT, "[재주문서]", "[] 3", "볶음밥   1추가", at = t0 + 10_000L),
            seq = 2
        )
        assertTrue("已完成订单不再参与去重，必须放行", add.inserted)
        assertEquals(1, active("3").size)
    }

    // ── ⑤ 原有边界回归：超过 5 分钟再加单放行 ──
    @Test
    fun compactAddBeyondFiveMinutesIsAllowed() {
        val t0 = 1_766_000_500_000L
        assertTrue(ingest(frame(OrderKind.REPRINT, "[재주문서]", "[] 4", "볶음밥   1 추가", at = t0)).inserted)

        val add = ingest(
            frame(OrderKind.REPRINT, "[재주문서]", "[] 4", "볶음밥   1추가", at = t0 + 300_001L),
            seq = 2
        )
        assertTrue("超过 5 分钟的紧凑重打必须放行", add.inserted)
        assertEquals(2, active("4").size)
        assertFalse(RingLog.dump().contains("duplicate reprint dropped"))
    }

    // ── ⑤ 原有边界回归：退菜 / 换菜混合单放行（走取消逻辑） ──
    @Test
    fun mixedCancelReprintIsAllowed() {
        val t0 = 1_766_000_600_000L
        assertTrue(ingest(frame(OrderKind.NEW, "[주문서]", "[] 5", "볶음밥   1", "짬뽕   1", at = t0)).inserted)

        val mixed = ingest(
            frame(OrderKind.REPRINT, "[재주문서]", "[] 5", "짬뽕   1추가", "볶음밥   -1취소", at = t0 + 20_000L),
            seq = 2
        )
        assertTrue("含退菜行的混合单必须放行（走取消逻辑，绝不整单丢弃）", mixed.inserted)
        assertEquals("应取消 1 项", 1, mixed.cancelledCount)
        assertEquals("原卡 + 换菜新卡", 2, active("5").size)
        assertFalse(RingLog.dump().contains("duplicate reprint dropped"))
    }

    // ───────────────── 内存版 OrderDao（仅测试用） ─────────────────

    private class FakeOrderDao : OrderDao() {
        private val orders = LinkedHashMap<String, OrderEntity>()
        private val items = LinkedHashMap<String, OrderItemEntity>()

        private fun activeList(): List<OrderWithItems> =
            orders.values.filter { !it.isCompleted }.map { o ->
                OrderWithItems(o, items.values.filter { it.orderId == o.id })
            }

        private fun snapshotOf(id: String): OrderWithItems? {
            val o = orders[id] ?: return null
            return OrderWithItems(o, items.values.filter { it.orderId == id })
        }

        override fun observeActiveOrders(): Flow<List<OrderWithItems>> = flowOf(activeList())

        override fun observeHistoryOrders(): Flow<List<OrderWithItems>> = flowOf(emptyList())

        override suspend fun loadOrder(orderId: String): OrderWithItems? = snapshotOf(orderId)

        override suspend fun loadLatestActiveByTable(tableNo: String): OrderWithItems? =
            activeList().filter { it.order.tableNo == tableNo }
                .sortedWith(compareByDescending<OrderWithItems> { it.order.receivedAtMillis }.thenByDescending { it.order.seq })
                .firstOrNull()

        override suspend fun loadActiveByTable(tableNo: String): List<OrderWithItems> =
            activeList().filter { it.order.tableNo == tableNo }
                .sortedWith(compareByDescending<OrderWithItems> { it.order.receivedAtMillis }.thenByDescending { it.order.seq })

        override suspend fun loadAllOrders(): List<OrderEntity> = orders.values.sortedBy { it.receivedAtMillis }

        override suspend fun loadAllItems(): List<OrderItemEntity> = items.values.toList()

        override suspend fun countActive(): Int = orders.values.count { !it.isCompleted }

        override suspend fun countHistory(): Int = orders.values.count { it.isCompleted }

        override suspend fun upsertOrder(order: OrderEntity) {
            orders[order.id] = order
        }

        override suspend fun upsertItems(items: List<OrderItemEntity>) {
            for (item in items) this.items[item.id] = item
        }

        override suspend fun setItemDone(itemId: String, done: Boolean) {
            items[itemId]?.let { items[itemId] = it.copy(isDone = done) }
        }

        override suspend fun setItemCancelled(itemId: String, cancelled: Boolean) {
            items[itemId]?.let { items[itemId] = it.copy(isCancelled = cancelled) }
        }

        override suspend fun setItemQuantity(itemId: String, quantity: Int) {
            items[itemId]?.let { items[itemId] = it.copy(quantity = quantity) }
        }

        override suspend fun retable(orderId: String, toTable: String, fromTable: String) {
            orders[orderId]?.let { orders[orderId] = it.copy(tableNo = toTable, movedFromTable = fromTable) }
        }

        override suspend fun moveItemToOrder(itemId: String, targetOrderId: String) {
            items[itemId]?.let { items[itemId] = it.copy(orderId = targetOrderId) }
        }

        override suspend fun markCompleted(orderId: String, timestamp: Long) {
            orders[orderId]?.let { orders[orderId] = it.copy(isCompleted = true, completedAtMillis = timestamp) }
        }

        override suspend fun markActive(orderId: String) {
            orders[orderId]?.let { orders[orderId] = it.copy(isCompleted = false, completedAtMillis = null) }
        }

        override suspend fun deleteOrders(ids: List<String>) {
            for (id in ids) {
                orders.remove(id)
                items.values.removeAll { it.orderId == id }
            }
        }

        override suspend fun deleteAllCompleted() {
            val done = orders.values.filter { it.isCompleted }.map { it.id }
            for (id in done) {
                orders.remove(id)
                items.values.removeAll { it.orderId == id }
            }
        }

        override suspend fun deleteEverything() {
            orders.clear()
            items.clear()
        }
    }
}
