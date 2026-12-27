package com.kitchenkds.domain.usecase

import com.kitchenkds.core.log.RingLog
import com.kitchenkds.data.decode.TextNormalizer
import com.kitchenkds.data.parser.OrderLineParser
import com.kitchenkds.data.parser.RawFrame
import com.kitchenkds.data.parser.TableNoExtractor
import com.kitchenkds.domain.dict.MenuDictionary
import com.kitchenkds.domain.dict.MenuTable
import com.kitchenkds.domain.model.ItemCategory
import com.kitchenkds.domain.model.Order
import com.kitchenkds.domain.model.OrderItem
import com.kitchenkds.domain.model.OrderKind
import com.kitchenkds.domain.order.ReprintDeduplicator

/**
 * 领域入口：把一帧原始文本行，变成一张可上屏的 Order。
 * 全 App 唯一"字符串 → 领域对象"的地方。
 *
 * V2 分类铁律：
 *   - 命中词典且条目是 BEVERAGE → BEVERAGE
 *   - 其余一切（含未命中词典的朝鲜文/中文/字母行）→ 强制 FOOD
 *   - 不存在"第三类"，DB 里也永远存不进第三种值
 *
 * V5.5 新增移桌帧：
 *   ! [테이블이동]
 *   -3      ← 源桌（from）
 *   -7      ← 目标桌（to）
 *   카스  1  ← movedItems
 * 这两行 "-N" 必须当作桌号消费掉，绝不能交给 LineParser（否则报 reject line 并落到 ?号）。
 */
class AssembleOrderUseCase {

    private companion object {
        const val TAG = "Assemble"

        /** "테이블이동"（容忍字间空格） */
        private val tableMoveHeader = Regex("테\\s*이\\s*블\\s*이\\s*동")

        /** 移桌帧里的桌号行： "-3" / "- 7" */
        private val signedTable = Regex("^\\s*-\\s*(\\d{1,3})\\s*$")
    }

    fun invoke(frame: RawFrame, seq: Int): Order? {
        // 移桌帧单独走一条通道：桌号来自帧内 -N 行，不做 TableNo 兜底
        if (frame.kind == OrderKind.TABLE_MOVE) return assembleTableMove(frame, seq)

        val raw = frame.lines.filter { !isMarkerLine(it) }
        if (raw.isEmpty()) return null

        // 【V4.3】拆菜之前先做折行合并：把被 POS 硬拆开的菜名续行拼回上一行
        val body = OrderLineParser.foldWrappedLines(raw)
        if (body.size != raw.size) {
            RingLog.d(TAG, "fold: " + raw.size + " -> " + body.size + " lines")
        }

        val tableNo = TableNoExtractor.extract(body)
        val collected = collectItems(body)
        val merged = collected.items
        if (merged.isEmpty()) {
            RingLog.w(TAG, "frame has no items, dropped")
            return null
        }

        RingLog.d(
            TAG,
            "order table=" + tableNo + " kind=" + frame.kind +
                " items=" + merged.size +
                " food=" + merged.count { it.category == ItemCategory.FOOD } +
                " bev=" + merged.count { it.category == ItemCategory.BEVERAGE }
        )

        return Order.assemble(
            tableNo = tableNo,
            kind = if (frame.kind == OrderKind.UNKNOWN) OrderKind.NEW else frame.kind,
            receivedAtMillis = frame.receivedAtMillis,
            seq = seq,
            items = merged
        ).copy(
            hasCompactReprintAdd = collected.hasCompactAdd,
            // 【V5.8.2】把 FrameSplitter 的"同帧粘包拆出"标记透传给入库去重闸门
            fromGluedSplit = frame.fromGluedSplit
        )
    }

    // ───────────────── 移桌帧 ─────────────────

    /**
     * 解析 Easy POS 移桌帧：
     *   #1 ! [테이블이동]
     *   #2 -3
     *   #3 -7
     *   #4 카스     1
     * 第 1 个 -N = 源桌，第 2 个 -N = 目标桌；之后的行才是要移动的菜品。
     */
    private fun assembleTableMove(frame: RawFrame, seq: Int): Order? {
        val lines = frame.lines.map { it.trim() }.filter { it.isNotEmpty() }
        var fromTable: String? = null
        var toTable: String? = null
        var tablesSeen = 0
        val itemLines = ArrayList<String>(lines.size)

        for (line in lines) {
            if (tableMoveHeader.containsMatchIn(line)) continue
            val m = signedTable.matchEntire(line)
            if (m != null && tablesSeen < 2) {
                val value = m.groupValues[1]
                if (tablesSeen == 0) fromTable = value else toTable = value
                tablesSeen++
                continue
            }
            itemLines.add(line)
        }

        val from = fromTable
        val to = toTable
        if (from.isNullOrBlank() || to.isNullOrBlank()) {
            RingLog.e(TAG, "table move frame missing from/to, dropped. lines=" + lines.size)
            return null
        }

        val folded = OrderLineParser.foldWrappedLines(itemLines)
        val collected = collectItems(folded)
        val movedItems = collected.items
        val order = Order.assemble(
            tableNo = to,
            kind = OrderKind.TABLE_MOVE,
            receivedAtMillis = frame.receivedAtMillis,
            seq = seq,
            items = movedItems
        )
        RingLog.d(
            TAG,
            "table move " + from + " -> " + to + " movedItems=" + movedItems.size
        )
        return order.copy(
            movedFromTable = from,
            hasCompactReprintAdd = collected.hasCompactAdd
        )
    }

    // ───────────────── 公共解析 ─────────────────

    /** collectItems 的结果：菜品列表 + 是否出现过"1추가"这种紧凑重打后缀 */
    private class CollectedItems(val items: List<OrderItem>, val hasCompactAdd: Boolean)

    /** 把若干行解析成 OrderItem 列表（含同菜合并） */
    private fun collectItems(body: List<String>): CollectedItems {
        val collected = ArrayList<OrderItem>(body.size)
        var sortIndex = 0
        var hasCompactAdd = false

        for (line in body) {
            // 【V5.6】POS 重打特征：数量紧贴 추가（"1추가"），正常加单是 "1 추가"
            if (ReprintDeduplicator.isCompactAddLine(line)) hasCompactAdd = true

            val parsed = OrderLineParser.parse(line) ?: continue

            // 【V4.2】先洗掉行尾的「追加」状态（향라오징어 1 추가 → 향라오징어），再查词典
            val dishName = TextNormalizer.cleanDishName(parsed.name)
            if (dishName.isEmpty()) continue

            // 【V5.3】곱배기(主食加倍) 是正规菜品，不再走"修饰词整行丢弃"分支。
            val flat = dishName.replace(" ", "")
            if (MenuTable.IGNORED_TOKENS.contains(flat)) {
                RingLog.d(TAG, "ignored token dropped: " + dishName)
                continue
            }

            // 【V5.1】查词典只用纯菜名：上游若残留「空格 + 数量」，这里再剥一层
            val lookupName = TextNormalizer.stripQuantitySuffix(dishName)
            val entry = MenuDictionary.lookup(lookupName)
            val category = when {
                entry == null -> ItemCategory.FOOD
                entry.category == ItemCategory.BEVERAGE -> ItemCategory.BEVERAGE
                else -> ItemCategory.FOOD
            }

            collected.add(
                OrderItem(
                    koreanName = dishName,
                    chineseName = entry?.chinese ?: dishName,
                    category = category,
                    quantity = parsed.quantity,
                    unitHint = MenuDictionary.extractUnitHint(dishName),
                    sortIndex = sortIndex++,
                    rawLine = line
                )
            )
        }

        return CollectedItems(mergeSameItems(collected), hasCompactAdd)
    }

    private fun isMarkerLine(line: String): Boolean {
        val c = line.replace(Regex("\\s+"), "")
        return c.contains("[주문서]") || c.contains("재주문서")
    }

    /** 同一道菜被打印机拆成多行时合并数量；合并后重排 sortIndex 保持打印顺序 */
    private fun mergeSameItems(items: List<OrderItem>): List<OrderItem> {
        val merged = LinkedHashMap<String, OrderItem>()
        for (item in items) {
            val key = item.koreanName + "#" + (item.unitHint ?: "")
            val exist = merged[key]
            if (exist == null) {
                merged[key] = item
            } else {
                merged[key] = exist.copy(quantity = exist.quantity + item.quantity)
            }
        }
        return merged.values.mapIndexed { index, item -> item.copy(sortIndex = index) }
    }
}
