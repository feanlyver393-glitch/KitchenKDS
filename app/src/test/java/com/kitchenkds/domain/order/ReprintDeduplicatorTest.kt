package com.kitchenkds.domain.order

import com.kitchenkds.domain.model.ItemCategory
import com.kitchenkds.domain.model.Order
import com.kitchenkds.domain.model.OrderItem
import com.kitchenkds.domain.model.OrderKind
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * V5.6 重打去重规则的必测边界：
 *   ① 乱序重打（紧凑 1추가）→ 拦截
 *   ② 已完成/已划单后再加同样的菜 → 放行（活跃单里没有它，天然不命中）
 *   ③ 超过时间窗口 → 放行
 *   ④ 退菜 / 换菜混合单 → 放行
 */
class ReprintDeduplicatorTest {

    private val t0 = 1_700_000_000_000L

    private fun item(
        name: String,
        qty: Int,
        category: ItemCategory = ItemCategory.FOOD,
        spec: String? = null
    ) = OrderItem(
        koreanName = name,
        chineseName = name,
        category = category,
        quantity = qty,
        unitHint = spec
    )

    private fun order(
        items: List<OrderItem>,
        at: Long,
        kind: OrderKind = OrderKind.REPRINT,
        compact: Boolean = false
    ) = Order(
        tableNo = "6",
        kind = kind,
        receivedAtMillis = at,
        seq = 0,
        foodItems = items.filter { it.category == ItemCategory.FOOD },
        beverageItems = items.filter { it.category == ItemCategory.BEVERAGE },
        hasCompactReprintAdd = compact
    )

    private fun candidate(order: Order) = ReprintDeduplicator.Candidate(
        orderId = order.id,
        receivedAtMillis = order.receivedAtMillis,
        items = order.allItems,
        kind = order.kind
    )

    /** ① 乱序重打：菜品顺序不同、紧凑 1추가、79 秒后重发 → 必须拦下 */
    @Test
    fun compactReprintWithShuffledItemsIsDropped() {
        val original = order(
            listOf(
                item("참이슬", 1, ItemCategory.BEVERAGE),
                item("옥수수튀김", 1),
                item("콜라", 1, ItemCategory.BEVERAGE)
            ),
            at = t0
        )
        val reprint = order(
            listOf(
                item("콜라", 1, ItemCategory.BEVERAGE),
                item("참이슬", 1, ItemCategory.BEVERAGE),
                item("옥수수튀김", 1)
            ),
            at = t0 + 79_000L,
            compact = true
        )

        val hit = ReprintDeduplicator.findDuplicate(reprint, listOf(candidate(original)), reprint.receivedAtMillis)
        assertNotNull("乱序的同内容重打单必须被识别为重复", hit)
    }

    /** ② 已划单完成后再点同样菜品：活跃单里已没有旧单 → 必须放行 */
    @Test
    fun newOrderAfterExistingOrderCompletedIsAllowed() {
        val reprint = order(
            listOf(item("옥수수튀김", 1), item("참이슬", 1, ItemCategory.BEVERAGE)),
            at = t0 + 30_000L,
            compact = true
        )

        // 旧单已完成，不在 activeOrders 里（DAO 只返回 isCompleted = 0）
        val hit = ReprintDeduplicator.findDuplicate(reprint, emptyList(), reprint.receivedAtMillis)
        assertNull("已完成订单不参与去重，必须允许新单", hit)
    }

    /** ③ 超过窗口：紧凑重打 > 5 分钟、普通重打 > 90 秒 → 必须放行 */
    @Test
    fun addBeyondTimeWindowIsAllowed() {
        val items = listOf(item("옥수수튀김", 1), item("참이슬", 1, ItemCategory.BEVERAGE))
        val original = order(items, at = t0)

        val compactLate = order(items, at = t0 + 300_001L, compact = true)
        assertNull(
            "紧凑重打超过 5 分钟必须放行",
            ReprintDeduplicator.findDuplicate(compactLate, listOf(candidate(original)), compactLate.receivedAtMillis)
        )

        val normalLate = order(items, at = t0 + 90_001L, compact = false)
        assertNull(
            "普通重打超过 90 秒必须放行",
            ReprintDeduplicator.findDuplicate(normalLate, listOf(candidate(original)), normalLate.receivedAtMillis)
        )

        // 【V5.8.2】带空格 "N 추가"（compact=false）已取消 90 秒丢弃窗口：90 秒整也放行，只记观测日志 spaced_add
        val normalEdge = order(items, at = t0 + 90_000L, compact = false)
        assertNull(
            "V5.8.2：带空格加单在 90 秒内不再丢弃（仅观测）",
            ReprintDeduplicator.findDuplicate(normalEdge, listOf(candidate(original)), normalEdge.receivedAtMillis)
        )
        val edgeDecision = ReprintDeduplicator.decide(normalEdge, listOf(candidate(original)), normalEdge.receivedAtMillis)
        assertTrue(
            "90 秒内带空格加单应命中观测日志 spaced_add",
            edgeDecision is ReprintDeduplicator.Decision.AllowObserved &&
                edgeDecision.reason == ReprintDeduplicator.REASON_SPACED_ADD
        )
    }

    /** ④ 退菜 / 换菜混合单：含 -1취소 的 REPRINT 必须走原逻辑 */
    @Test
    fun mixedCancelReprintIsAllowed() {
        val original = order(
            listOf(item("볶음밥", 1), item("참이슬", 1, ItemCategory.BEVERAGE)),
            at = t0
        )
        val mixed = order(
            listOf(
                item("볶음밥", 1),
                item("볶음밥 -1취소", 1),
                item("짬뽕", 1)
            ),
            at = t0 + 20_000L,
            compact = true
        )

        val hit = ReprintDeduplicator.findDuplicate(mixed, listOf(candidate(original)), mixed.receivedAtMillis)
        assertNull("含退菜行的混合单不能被当成重复单丢弃", hit)
    }

    /** 附加：V5.8.2 起带空格的普通加单（compact=false）不再丢弃；部分重合仍必须放行 */
    @Test
    fun normalSpacingDuplicateIsDroppedButPartialOverlapIsNot() {
        val original = order(
            listOf(item("참이슬", 1, ItemCategory.BEVERAGE), item("콜라", 1, ItemCategory.BEVERAGE)),
            at = t0
        )
        val full = order(
            listOf(item("콜라", 1, ItemCategory.BEVERAGE), item("참이슬", 1, ItemCategory.BEVERAGE)),
            at = t0 + 60_000L
        )
        assertNull(
            "V5.8.2：带空格的加单即使 60 秒内完全一致也必须放行（只记观测日志 spaced_add）",
            ReprintDeduplicator.findDuplicate(full, listOf(candidate(original)), full.receivedAtMillis)
        )
        val fullDecision = ReprintDeduplicator.decide(full, listOf(candidate(original)), full.receivedAtMillis)
        assertTrue(
            "带空格加单命中活跃 REPRINT 时应输出 spaced_add 观测日志",
            fullDecision is ReprintDeduplicator.Decision.AllowObserved &&
                fullDecision.reason == ReprintDeduplicator.REASON_SPACED_ADD
        )

        val partial = order(listOf(item("참이슬", 1, ItemCategory.BEVERAGE)), at = t0 + 60_000L)
        assertNull(
            "部分重合的正常加单必须放行",
            ReprintDeduplicator.findDuplicate(partial, listOf(candidate(original)), partial.receivedAtMillis)
        )
    }

    /** 附加：紧凑后缀识别只认"数字紧贴 추가"，带空格的正常加单不算 */
    @Test
    fun compactSuffixDetection() {
        assertTrue(ReprintDeduplicator.isCompactAddLine("참이슬          1추가"))
        assertTrue(ReprintDeduplicator.isCompactAddLine("옥수수튀김 2추가"))
        assertFalse(ReprintDeduplicator.isCompactAddLine("참이슬          1 추가"))
        assertFalse(ReprintDeduplicator.isCompactAddLine("참이슬          1"))
    }
}
