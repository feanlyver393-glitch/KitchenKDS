package com.kitchenkds.ui.settings

import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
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
import com.kitchenkds.power.PowerMenuAccessibilityService
import com.kitchenkds.ui.common.KdsDivider
import com.kitchenkds.ui.theme.KdsTheme
import com.kitchenkds.ui.viewmodel.KdsUiState
import com.kitchenkds.ui.viewmodel.KdsViewModel

/**
 * P1-2 二级页：关于与维护。
 *   ① 软件版本与更新（当前版本 + 检查更新按钮）
 *   ② 订单库信息（进行中 / 历史条数）
 *   ③ 设备维护：免 Root 重启菜单（P1-1 卡片整体迁入本页）
 */
@Composable
fun SettingsAboutScreen(
    state: KdsUiState,
    vm: KdsViewModel,
    onBack: () -> Unit
) {
    val c = KdsTheme.colors
    // V5.1：在线更新状态（检查中 → 按钮转圈）
    val update by vm.updateState.collectAsStateWithLifecycle()

    SettingsScaffold(title = "关于与维护", onBack = onBack) {
        SettingsGroupLabel("软件版本与更新")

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

        SettingsInfoRow(
            label = "订单库",
            value = "进行中 " + state.activeCount + " / 历史 " + state.historyCount
        )

        KdsDivider()
        SettingsGroupLabel("设备维护")
        PowerMenuMaintenanceCard()

        Spacer(Modifier.height(24.dp))
    }
}

/**
 * P1-1 设备维护卡片：免 Root 重启菜单（无障碍服务）。
 *
 * 仅通过无障碍服务调用 GLOBAL_ACTION_POWER_DIALOG 弹出系统电源菜单，由用户手动点「重新启动」；
 * 不读取屏幕内容、不自动点击。无障碍授权状态在 ON_RESUME 时刷新（从系统设置页返回即更新）。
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
