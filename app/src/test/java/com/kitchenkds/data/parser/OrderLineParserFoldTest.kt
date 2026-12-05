package com.kitchenkds.data.parser

import com.kitchenkds.domain.dict.MenuDictionary
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test

/**
 * V5.7：无括号长菜名被 POS 硬拆时的折行合并。
 * 现场案例（2026-12-05 17:07:59，8 号桌重打）：
 *   #2 | 건고추소고기 1 추가
 *   #3 | 볶음
 * 旧逻辑把 "볶음" 当成独立菜品（MISS），屏幕上出现两条错误菜；
 * 新逻辑拼成 "건고추소고기볶음" → 干辣椒炒牛肉，数量 1。
 */
class OrderLineParserFoldTest {

    @Before
    fun setUp() {
        MenuDictionary.build()
    }

    @Test
    fun unbracketedLongNameIsMergedWithQuantity() {
        val folded = OrderLineParser.foldWrappedLines(
            listOf("[] 8", "건고추소고기 1 추가", "볶음")
        )
        assertEquals(2, folded.size)
        assertEquals("건고추소고기볶음 1 추가", folded[1])

        val parsed = OrderLineParser.parse(folded[1])
        assertEquals("건고추소고기볶음", parsed?.name)
        assertEquals(1, parsed?.quantity ?: -1)
        assertEquals("干辣椒炒牛肉", MenuDictionary.lookup(parsed?.name ?: "")?.chinese)
    }

    @Test
    fun separateDishesAreNotMerged() {
        // "진로" + "테라" 拼起来不是任何词条 → 必须保持三行（桌号 + 两道菜）
        val folded = OrderLineParser.foldWrappedLines(listOf("[] 8", "진로 1 추가", "테라"))
        assertEquals(3, folded.size)
        assertEquals("진로 1 추가", folded[1])
        assertEquals("테라", folded[2])
    }

    @Test
    fun bracketedWrapStillWorks() {
        val folded = OrderLineParser.foldWrappedLines(
            listOf("SET A(특미+갈비꼬   1", "치+꿔바로우)")
        )
        assertEquals(1, folded.size)
        assertEquals("SET A(특미+갈비꼬치+꿔바로우)   1", folded[0])
    }

    @Test
    fun fragmentWithOwnQuantityIsNotMerged() {
        // 续行自带数量时不合并，避免拼出 "1 추가 1 추가"
        val folded = OrderLineParser.foldWrappedLines(
            listOf("[] 8", "건고추소고기 1 추가", "볶음 1 추가")
        )
        assertEquals(3, folded.size)
    }
}
