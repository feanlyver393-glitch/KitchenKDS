package com.kitchenkds.ui.settings

import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.kitchenkds.ui.common.ConnectionDot
import com.kitchenkds.ui.common.KdsDivider
import com.kitchenkds.ui.viewmodel.KdsUiState
import com.kitchenkds.ui.viewmodel.KdsViewModel

/**
 * P1-2 二级页：接单与连接。
 *   ① 连接状态详情入口（Connection 页）
 *   ② 接单连接方式（USB_ONLY / TCP_ONLY / DUAL + 端口 + TCP 状态，沿用 IntakeSection）
 */
@Composable
fun SettingsIntakeScreen(
    state: KdsUiState,
    vm: KdsViewModel,
    onBack: () -> Unit,
    onOpenConnection: () -> Unit
) {
    SettingsScaffold(title = "接单与连接", onBack = onBack) {
        SettingsGroupLabel("连接状态")
        SettingsEntryRow(
            title = "串口 / 网络连接详情",
            subtitle = connectionStatusText(state),
            onClick = onOpenConnection
        ) {
            ConnectionDot(connected = state.isConnected, modifier = Modifier.padding(end = 6.dp))
            SettingsChevron()
        }

        KdsDivider()
        SettingsGroupLabel("接单连接方式（串口 / 无线 TCP）")
        IntakeSection(settings = state.settings, vm = vm)

        Spacer(Modifier.height(24.dp))
    }
}
