package com.kitchenkds.data.parser

import com.kitchenkds.domain.model.OrderKind
import com.kitchenkds.domain.model.OrderItem

/**
 * 【V5.8】纯乱码 UNKNOWN 帧拦截。
 *
 * 现场样本（12-25 17:51 重连后 1 秒）：
 *   ~|<|@ I껧 H  €@ ! 鷗
 * 这类帧桌号提取不到（"?"）、类型是 UNKNOWN、所有条目都查不到词典（MISS），
 * 并且含私有区字符（U+F8F7）、替换符/控制符或 "€" + 连续符号噪声。
 * 旧逻辑会把它当普通新单入库成 "?号" 卡片并响铃 —— 后厨被吓一跳。
 */
object GarbledFrameFilter {

    private val symbolRun = Regex("[^\\p{L}\\p{N}\\s]{2,}")

    /** 文本里是否含异常字符：私有区 / 替换符 / 不可打印控制符 / "€" 乱码 */
    fun hasAnomalousChars(text: String): Boolean {
        for (ch in text) {
            if (ch in '\uE000'..'\uF8FF') return true
            if (ch == '\uFFFD' || ch == '\uFFFE' || ch == '\uFFFF') return true
            if (ch == '€') return true
            if (ch.code < 0x20 && ch != '\n' && ch != '\r' && ch != '\t') return true
            if (ch.code == 0x7F) return true
        }
        return false
    }

    /** 乱码特征：异常字符 + 符号噪声（连续非字母数字符号） */
    fun looksGarbled(text: String): Boolean {
        if (text.isBlank()) return false
        if (!hasAnomalousChars(text)) return false
        return symbolRun.containsMatchIn(text) || text.any { it in '\uE000'..'\uF8FF' }
    }

    /**
     * 入库前拦截判定：table=="?" 且 kind==UNKNOWN 且全部条目 MISS（译文等于原名），
     * 且原文是乱码。
     */
    fun shouldDrop(frameKind: OrderKind, tableNo: String, items: List<OrderItem>, rawText: String): Boolean {
        if (frameKind != OrderKind.UNKNOWN) return false
        if (tableNo != "?") return false
        if (items.isNotEmpty() && items.any { it.chineseName != it.koreanName }) return false
        return looksGarbled(rawText)
    }
}
