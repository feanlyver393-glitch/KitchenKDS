package com.kitchenkds.ui.main

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import com.kitchenkds.domain.model.OrderItem
import com.kitchenkds.domain.model.StapleGrouping
import com.kitchenkds.ui.common.SectionLabel

/** 分区容器：菜品区 / 饮品区，空列表整块 self-hide */
@Composable
fun ItemSection(
    title: String,
    items: List<OrderItem>,
    accent: Color,
    fontScale: Float,
    verticalSpacing: Float,
    onToggle: (String, Boolean) -> Unit,
    modifier: Modifier = Modifier
) {
    if (items.isEmpty()) return

    Column(modifier = modifier.fillMaxWidth()) {
        SectionLabel(text = title, color = accent)
        // 【V5.3】主食加倍只有在"紧跟在主食下方"时才做缩进 + ↳ 关联样式。
        // 单子里没有主食时它留在原位，按普通菜品显示，绝不丢失。
        var previousWasStaple = false
        for (index in items.indices) {
            val item = items[index]
            val isStaple = StapleGrouping.isStaple(item)
            val isDoubler = StapleGrouping.isDoubler(item)
            OrderItemRow(
                item = item,
                fontScale = fontScale,
                verticalSpacing = verticalSpacing,
                onToggle = onToggle,
                attachedToStaple = isDoubler && previousWasStaple,
                doublerEmphasis = isDoubler
            )
            previousWasStaple = isStaple
        }
    }
}
