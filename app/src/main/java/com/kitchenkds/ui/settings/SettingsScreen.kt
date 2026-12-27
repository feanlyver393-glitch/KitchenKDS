package com.kitchenkds.ui.settings

import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.foundation.layout.size
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.kitchenkds.BuildConfig
import com.kitchenkds.R
import com.kitchenkds.domain.model.AlertSounds
import com.kitchenkds.core.state.SerialState
import com.kitchenkds.power.PowerMenuAccessibilityService
import com.kitchenkds.ui.common.BackTopBar
import com.kitchenkds.ui.common.ConnectionDot
import com.kitchenkds.ui.common.KdsDivider
import com.kitchenkds.ui.theme.KdsTheme
import com.kitchenkds.ui.viewmodel.KdsUiState
import com.kitchenkds.ui.viewmodel.KdsViewModel
import java.util.Locale

/**
 * 一级菜单：设置。
 *
 * V4：
 *   - 根布局加 verticalScroll，横屏小高度下也能滑到底
 *   - 「数据导出」收进独立的三级页，首页只留入口
 *   - 新增「音效设置」「数据重置」两个二级入口
 */
@Composable
fun SettingsScreen(
    state: KdsUiState,
    vm: KdsViewModel,
    onBack: () -> Unit,
    onOpenConnection: () -> Unit,
    onOpenSize: () -> Unit,
    onOpenTheme: () -> Unit,
    onOpenExport: () -> Unit,
    onOpenSound: () -> Unit,
    onOpenDataReset: () -> Unit
) {
    val c = KdsTheme.colors
    val s = state.settings
    // V5.1：在线更新状态（检查中 → 按钮转圈）
    val update by vm.updateState.collectAsStateWithLifecycle()

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
    ) {
        BackTopBar(title = "设置", onBack = onBack)
        KdsDivider()

        GroupLabel("显示与界面")

        SettingRow(
            title = "连接状态",
            subtitle = statusText(state.serial),
            onClick = onOpenConnection
        ) {
            ConnectionDot(connected = state.isConnected, modifier = Modifier.padding(end = 6.dp))
            Chevron()
        }

        SettingRow(
            title = "尺寸调整",
            subtitle = "宽度 " + s.cardWidth.toInt() + "dp · 高度 " +
                String.format(Locale.US, "%.0f", s.cardHeightRatio * 100f) + "%屏 · 字号 " +
                String.format(Locale.US, "%.1f", s.fontScale) + "x · 行距 " +
                s.itemSpacing.toInt() + "dp",
            onClick = onOpenSize
        ) { Chevron() }

        SettingRow(
            title = "主题设置",
            subtitle = s.themeMode.label,
            onClick = onOpenTheme
        ) { Chevron() }

        KdsDivider()
        GroupLabel("接单连接方式（串口 / 无线 TCP）")
        IntakeSection(settings = s, vm = vm)

        KdsDivider()
        GroupLabel("音效与提醒")

        SettingRow(
            title = "音效设置",
            subtitle = if (s.soundEnabled) {
                AlertSounds.labelOf(s.soundMode, s.customSoundName) + " · " +
                    s.soundTimes + " 声 · 间隔 " + s.soundIntervalSec + "秒" +
                    if (s.soundUseAlarmChannel) " · 闹钟通道" else " · 媒体通道"
            } else {
                "已关闭"
            },
            onClick = onOpenSound
        ) { Chevron() }

        KdsDivider()
        GroupLabel("数据管理")

        SettingRow(
            title = "数据导出",
            subtitle = "订单 TXT / CSV、运行日志",
            onClick = onOpenExport
        ) { Chevron() }

        SettingRow(
            title = "数据重置",
            subtitle = if (s.autoResetEnabled) {
                "手动清空 · 每天 " + pad(s.autoResetHour) + ":" + pad(s.autoResetMinute) + " 自动清理"
            } else {
                "手动清空 · 定时清理未开启"
            },
            onClick = onOpenDataReset
        ) { Chevron() }

        KdsDivider()
        GroupLabel("云端诊断与数据同步")
        CloudSyncSection(settings = s, vm = vm)

        KdsDivider()
        GroupLabel("软件版本与更新")

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "当前版本 v" + BuildConfig.VERSION_NAME,
                    color = c.textPrimary,
                    fontSize = 15.sp
                )
                Spacer(Modifier.height(3.dp))
                Text(
                    text = if (update.checking) {
                        "正在向 GitHub 查询最新版本…"
                    } else {
                        "从 GitHub Releases 获取更新，下载后可直接覆盖安装"
                    },
                    color = c.textSecondary,
                    fontSize = 12.sp
                )
            }
            Button(
                onClick = { vm.checkUpdateManually() },
                enabled = !update.checking,
                colors = ButtonDefaults.buttonColors(containerColor = c.accent)
            ) {
                if (update.checking) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(16.dp),
                        strokeWidth = 2.dp,
                        color = c.surface
                    )
                } else {
                    Text(text = "检查更新", fontSize = 14.sp, fontWeight = FontWeight.Bold)
                }
            }
        }

        InfoRow(
            label = "订单库",
            value = "进行中 " + state.activeCount + " / 历史 " + state.historyCount
        )

        KdsDivider()
        GroupLabel("设备维护")
        PowerMenuMaintenanceCard()

        Spacer(Modifier.height(24.dp))
    }
}

/**
 * P1-1 设备维护卡片：免 Root 重启菜单（无障碍服务）。
 *
 * 仅通过无障碍服务调用 GLOBAL_ACTION_POWER_DIALOG 弹出系统电源菜单，由用户手动点「重新启动」；
 * 不读取屏幕内容、不自动点击。无障碍授权状态在 ON_RESUME 时刷新（从系统设置页返回即更新）。
 * 后续 P1-2 设置页 1/2 级重构时整体迁入二级页。
 */
@Composable
private fun PowerMenuMaintenanceCard() {
    val c = KdsTheme.colors
    val context = LocalContext.current
    var enabledInSettings by remember {
        mutableStateOf(PowerMenuAccessibilityService.isServiceEnabledInSettings(context))
    }
    var bound by remember { mutableStateOf(PowerMenuAccessibilityService.isBound()) }

    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                enabledInSettings = PowerMenuAccessibilityService.isServiceEnabledInSettings(context)
                bound = PowerMenuAccessibilityService.isBound()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val ready = enabledInSettings && bound
    val statusColor = if (ready) c.success else c.warning
    val statusTitle = when {
        ready -> "已开启 · 服务运行中"
        enabledInSettings -> "已授权 · 服务尚未就绪，请重新开关一次"
        else -> "未开启 · 需在系统无障碍设置中启用「KitchenKDS 重启菜单」"
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 12.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = "重启 / 关机菜单（免 Root）",
                color = c.textPrimary,
                fontSize = 15.sp,
                modifier = Modifier.weight(1f)
            )
            Box(
                modifier = Modifier
                    .size(8.dp)
                    .clip(CircleShape)
                    .background(statusColor)
            )
            Spacer(Modifier.size(6.dp))
            Text(
                text = if (ready) "已开启" else if (enabledInSettings) "未就绪" else "未开启",
                color = statusColor,
                fontSize = 12.sp
            )
        }
        Spacer(Modifier.height(4.dp))
        Text(text = statusTitle, color = c.textSecondary, fontSize = 12.sp)
        Spacer(Modifier.height(4.dp))
        Text(
            text = "仅通过无障碍服务弹出系统电源菜单，由你手动点「重新启动」；不读取屏幕内容，不自动点击。",
            color = c.textSecondary,
            fontSize = 12.sp
        )
        Spacer(Modifier.height(10.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Button(
                onClick = {
                    val shown = PowerMenuAccessibilityService.showPowerDialog()
                    if (shown) {
                        Toast.makeText(context, R.string.power_menu_toast_shown, Toast.LENGTH_SHORT).show()
                    } else {
                        Toast.makeText(context, R.string.power_menu_toast_not_ready, Toast.LENGTH_LONG).show()
                        PowerMenuAccessibilityService.openAccessibilitySettings(context)
                    }
                },
                colors = ButtonDefaults.buttonColors(containerColor = c.accent)
            ) {
                Text(text = "打开重启/关机菜单", fontSize = 14.sp, fontWeight = FontWeight.Bold)
            }
            Spacer(Modifier.size(10.dp))
            OutlinedButton(
                onClick = { PowerMenuAccessibilityService.openAccessibilitySettings(context) },
                colors = ButtonDefaults.outlinedButtonColors(contentColor = c.accent)
            ) {
                Text(text = "前往无障碍设置", fontSize = 14.sp)
            }
        }
    }
}

private fun pad(v: Int): String = if (v < 10) "0" + v else v.toString()

@Composable
private fun Chevron() {
    Icon(
        imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
        contentDescription = null,
        tint = KdsTheme.colors.textSecondary
    )
}

@Composable
private fun GroupLabel(text: String) {
    Text(
        text = text,
        color = KdsTheme.colors.accent,
        fontSize = 12.sp,
        fontWeight = FontWeight.Bold,
        letterSpacing = 1.5.sp,
        modifier = Modifier.padding(start = 16.dp, top = 14.dp, bottom = 4.dp)
    )
}

@Composable
private fun SettingRow(
    title: String,
    subtitle: String,
    onClick: () -> Unit,
    trailing: @Composable () -> Unit = {}
) {
    val c = KdsTheme.colors
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onClick() }
            .padding(horizontal = 16.dp, vertical = 13.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(text = title, color = c.textPrimary, fontSize = 15.sp)
            Spacer(Modifier.height(3.dp))
            Text(text = subtitle, color = c.textSecondary, fontSize = 12.sp)
        }
        trailing()
    }
}

@Composable
private fun InfoRow(label: String, value: String) {
    val c = KdsTheme.colors
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(text = label, color = c.textPrimary, fontSize = 15.sp, modifier = Modifier.weight(1f))
        Text(text = value, color = c.textSecondary, fontSize = 13.sp)
    }
}

private fun statusText(serial: SerialState): String = when (serial) {
    is SerialState.Connected -> "已连接 · " + serial.deviceName
    SerialState.Disconnected -> "未连接"
    SerialState.PermissionPending -> "等待 USB 授权"
    SerialState.PermissionDenied -> "USB 授权被拒绝"
    SerialState.NoDevice -> "未检测到串口设备"
    is SerialState.Error -> "故障 · " + serial.message
}
