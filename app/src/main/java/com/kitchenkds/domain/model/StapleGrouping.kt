package com.kitchenkds.domain.model

/**
 * 主食 <-> 主食加倍(곱배기) 归拢规则（V5.3）。
 *
 * 现场痛点：POS 把"主食加倍"当成独立一行打印，位置完全取决于收银员点的顺序
 * （最前面 / 中间 / 最后面都出现过）。后厨看到 "곱배기 2" 飘在炸串中间，
 * 根本对不上是给哪份主食加的，容易做漏或做重。
 *
 * 规则（与需求一一对应）：
 *   ① 只有 [STAPLE_KO] 里的 6 种主食才参与归拢 —— 우육탕면 / 홍소우육면 / 중국식볶음면 等一律不算；
 *   ② 单子里存在主食时：所有主食集中在前，主食加倍紧跟其后，其余菜品保持原相对顺序；
 *   ③ 单子里没有主食时：原样返回，主食加倍留在原位（绝不丢弃、也不乱挪）。
 *
 * 匹配同时看韩文名与中文译文（去空格、去括号规格），这样自定义词典里加的同义词也能命中。
 */
object StapleGrouping {

    /** 允许"加倍"的 6 种主食（韩文，词典标准写法） */
    private val STAPLE_KO = setOf("짜장면", "짬뽕", "볶음밥", "볶음면", "온면", "김치볶음밥")

    /** 同样的 6 种主食，用中文译文兜底 */
    private val STAPLE_ZH = setOf("炸酱面", "海鲜面", "炒饭", "炒面", "温面", "辣白菜炒饭")

    /** 主食加倍（곱배기）的两种常见拼写 */
    private val DOUBLER_KO = setOf("곱배기", "곱빼기")

    private val DOUBLER_ZH = setOf("主食加倍")

    private val parenBlock = Regex("\\([^)]*\\)")
    private val spaces = Regex("\\s+")

    /** 归一：去空白、去括号规格（"짬뽕(대)" -> "짬뽕"） */
    fun normalize(raw: String): String {
        var s = raw.trim()
        s = parenBlock.replace(s, "")
        s = spaces.replace(s, "")
        return s
    }

    /** 是否属于 6 种主食之一 */
    fun isStaple(item: OrderItem): Boolean {
        val ko = normalize(item.koreanName)
        val zh = normalize(item.chineseName)
        return STAPLE_KO.contains(ko) || STAPLE_ZH.contains(zh)
    }

    /** 是否为主食加倍（곱배기 / 곱빼기 / 主食加倍） */
    fun isDoubler(item: OrderItem): Boolean {
        val ko = normalize(item.koreanName)
        val zh = normalize(item.chineseName)
        return DOUBLER_KO.contains(ko) || DOUBLER_ZH.contains(zh)
    }

    /**
     * 按归拢规则重排，并把 sortIndex 重写成 0..n-1（保证入库顺序与屏幕顺序一致）。
     */
    fun arrange(items: List<OrderItem>): List<OrderItem> {
        if (items.isEmpty()) return items
        if (items.none { isStaple(it) }) return reindex(items)

        val staples = ArrayList<OrderItem>(items.size)
        val doublers = ArrayList<OrderItem>(2)
        val others = ArrayList<OrderItem>(items.size)
        for (item in items) {
            when {
                isStaple(item) -> staples.add(item)
                isDoubler(item) -> doublers.add(item)
                else -> others.add(item)
            }
        }

        val ordered = ArrayList<OrderItem>(items.size)
        ordered.addAll(staples)
        ordered.addAll(doublers)
        ordered.addAll(others)
        return reindex(ordered)
    }

    private fun reindex(items: List<OrderItem>): List<OrderItem> =
        items.mapIndexed { index, item ->
            if (item.sortIndex == index) item else item.copy(sortIndex = index)
        }
}
