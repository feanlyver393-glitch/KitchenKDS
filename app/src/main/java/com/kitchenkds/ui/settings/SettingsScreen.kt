package com.kitchenkds.ui.settings

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kitchenkds.BuildConfig
import com.kitchenkds.domain.model.AlertSounds
import com.kitchenkds.ui.common.ConnectionDot
import com.kitchenkds.ui.common.KdsDivider
import com.kitchenkds.ui.theme.KdsTheme
import com.kitchenkds.ui.viewmodel.KdsUiState
import com.kitchenkds.ui.viewmodel.KdsViewModel
import java.util.Locale

/**
 * P1-2 一级菜单：设置（3 个分组 · 6 个入口 · 横屏居中限宽 720dp）。
 *
 * 分组 1「界面与显示」：尺寸调整、主题设置（既有二级页直达）
 * 分组 2「接单与提醒」：接单连接方式 → SettingsIntake 二级页；音效设置（既有二级页直达）
 * 分组 3「数据与系统」：数据与同步 → SettingsData 二级页；关于与维护 → SettingsAbout 二级页
 * 顶部保留「连接状态」条（圆点 + 状态文字）→ 既有 Connection 页。
 */
@Composable
fun SettingsScreen(
    state: KdsUiState,
    vm: KdsViewModel,
    onBack: () -> Unit,
    onOpenConnection: () -> Unit,
    onOpenSize: () -> Unit,
    onOpenTheme: () -> Unit,
    onOpenSound: () -> Unit,
    onOpenIntakePage: () -> Unit,
    onOpenDataPage: () -> Unit,
    onOpenAboutPage: () -> Unit
) {
    val c = KdsTheme.colors
    val s = state.settings

    SettingsScaffold(title = "设置", onBack = onBack) {
        // ── 顶部连接状态条（纯 TCP 监听中即为绿点，不再误报橙点）──
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable { onOpenConnection() }
                .padding(horizontal = 16.dp, vertical = 13.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            ConnectionDot(connected = state.isConnected)
            Spacer(Modifier.width(10.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(text = "连接状态", color = c.textPrimary, fontSize = 15.sp)
                Spacer(Modifier.height(3.dp))
                Text(text = connectionStatusText(state), color = c.textSecondary, fontSize = 12.sp)
            }
            SettingsChevron()
        }

        // ── 分组 1：界面与显示（2 入口）──
        KdsDivider()
        SettingsGroupLabel("界面与显示")

        SettingsEntryRow(
            title = "尺寸调整",
            subtitle = "宽度 " + s.cardWidth.toInt() + "dp · 高度 " +
                String.format(Locale.US, "%.0f", s.cardHeightRatio * 100f) + "%屏 · 字号 " +
                String.format(Locale.US, "%.1f", s.fontScale) + "x · 行距 " +
                s.itemSpacing.toInt() + "dp",
            onClick = onOpenSize
        ) { SettingsChevron() }

        SettingsEntryRow(
            title = "主题设置",
            subtitle = s.themeMode.label,
            onClick = onOpenTheme
        ) { SettingsChevron() }

        // ── 分组 2：接单与提醒（2 入口）──
        KdsDivider()
        SettingsGroupLabel("接单与提醒")

        SettingsEntryRow(
            title = "接单连接方式",
            subtitle = s.intakeMode.label + " · " + connectionStatusText(state),
            onClick = onOpenIntakePage
        ) { SettingsChevron() }

        SettingsEntryRow(
            title = "音效设置",
            subtitle = if (s.soundEnabled) {
                AlertSounds.labelOf(s.soundMode, s.customSoundName) + " · " +
                    s.soundTimes + " 声 · 间隔 " + s.soundIntervalSec + "秒" +
                    if (s.soundUseAlarmChannel) " · 闹钟通道" else " · 媒体通道"
            } else {
                "已关闭"
            },
            onClick = onOpenSound
        ) { SettingsChevron() }

        // ── 分组 3：数据与系统（2 入口 → 新增二级页）──
        KdsDivider()
        SettingsGroupLabel("数据与系统")

        SettingsEntryRow(
            title = "数据与同步",
            subtitle = "订单导出 / 数据重置 · 云端诊断日志同步",
            onClick = onOpenDataPage
        ) { SettingsChevron() }

        SettingsEntryRow(
            title = "关于与维护",
            subtitle = "当前版本 v" + BuildConfig.VERSION_NAME + " · 在线更新 · 重启菜单",
            onClick = onOpenAboutPage
        ) { SettingsChevron() }

        Spacer(Modifier.height(24.dp))
    }
}
