package com.kitchenkds.ui.settings

import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.kitchenkds.ui.common.KdsDivider
import com.kitchenkds.ui.viewmodel.KdsUiState
import com.kitchenkds.ui.viewmodel.KdsViewModel

/**
 * P1-2 二级页：数据与同步。
 *   ① 数据管理：数据导出（Export 页）、数据重置（DataReset 页 → 定时重置 ScheduleReset 页）
 *   ② 云端诊断与数据同步（沿用 CloudSyncSection）
 */
@Composable
fun SettingsDataScreen(
    state: KdsUiState,
    vm: KdsViewModel,
    onBack: () -> Unit,
    onOpenExport: () -> Unit,
    onOpenDataReset: () -> Unit
) {
    val s = state.settings

    SettingsScaffold(title = "数据与同步", onBack = onBack) {
        SettingsGroupLabel("数据管理")

        SettingsEntryRow(
            title = "数据导出",
            subtitle = "订单 TXT / CSV、运行日志",
            onClick = onOpenExport
        ) { SettingsChevron() }

        SettingsEntryRow(
            title = "数据重置",
            subtitle = if (s.autoResetEnabled) {
                "手动清空 · 每天 " + pad2(s.autoResetHour) + ":" + pad2(s.autoResetMinute) + " 自动清理"
            } else {
                "手动清空 · 定时清理未开启"
            },
            onClick = onOpenDataReset
        ) { SettingsChevron() }

        KdsDivider()
        SettingsGroupLabel("云端诊断与数据同步")
        CloudSyncSection(settings = s, vm = vm)

        Spacer(Modifier.height(24.dp))
    }
}
