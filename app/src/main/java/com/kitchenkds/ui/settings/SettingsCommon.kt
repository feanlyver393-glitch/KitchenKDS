package com.kitchenkds.ui.settings

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kitchenkds.core.state.SerialState
import com.kitchenkds.domain.model.OrderIntakeMode
import com.kitchenkds.ui.common.BackTopBar
import com.kitchenkds.ui.common.KdsDivider
import com.kitchenkds.ui.theme.KdsTheme
import com.kitchenkds.ui.viewmodel.KdsUiState

/** 设置类页面内容区最大宽度：横屏大屏（DeX / 平板）下居中限宽，避免一行拉得太长 */
internal val SETTINGS_CONTENT_MAX_WIDTH = 720.dp

/**
 * P1-2 设置类页面统一骨架：
 *   顶栏（居中限宽 720dp）+ 分隔线 + 可滚动内容区（居中限宽 720dp）
 */
@Composable
internal fun SettingsScaffold(
    title: String,
    onBack: () -> Unit,
    content: @Composable ColumnScope.() -> Unit
) {
    Column(modifier = Modifier.fillMaxSize()) {
        Box(
            modifier = Modifier.fillMaxWidth(),
            contentAlignment = Alignment.TopCenter
        ) {
            Column(
                modifier = Modifier
                    .widthIn(max = SETTINGS_CONTENT_MAX_WIDTH)
                    .fillMaxWidth()
            ) {
                BackTopBar(title = title, onBack = onBack)
            }
        }
        KdsDivider()
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f),
            contentAlignment = Alignment.TopCenter
        ) {
            Column(
                modifier = Modifier
                    .widthIn(max = SETTINGS_CONTENT_MAX_WIDTH)
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                content = content
            )
        }
    }
}

@Composable
internal fun SettingsGroupLabel(text: String) {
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
internal fun SettingsChevron() {
    Icon(
        imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
        contentDescription = null,
        tint = KdsTheme.colors.textSecondary
    )
}

@Composable
internal fun SettingsEntryRow(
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
internal fun SettingsInfoRow(label: String, value: String) {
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

/**
 * 连接状态文字：按接单模式综合串口与 TCP 状态。
 * 与 KdsUiState.isConnected（圆点判定）口径一致。
 */
internal fun connectionStatusText(state: KdsUiState): String {
    val serial = state.serial
    val serialText = when (serial) {
        is SerialState.Connected -> "已连接 · " + serial.deviceName
        SerialState.Disconnected -> "未连接"
        SerialState.PermissionPending -> "等待 USB 授权"
        SerialState.PermissionDenied -> "USB 授权被拒绝"
        SerialState.NoDevice -> "未检测到串口设备"
        is SerialState.Error -> "故障 · " + serial.message
    }
    val tcpText = if (state.tcpListening) {
        "TCP 监听中 · 端口 " + state.settings.tcpPort
    } else {
        "TCP 未监听"
    }
    return when (state.settings.intakeMode) {
        OrderIntakeMode.USB_ONLY -> serialText
        OrderIntakeMode.TCP_ONLY -> tcpText
        OrderIntakeMode.DUAL -> "串口：" + serialText + " · " + tcpText
    }
}

/** 两位补零（时间显示用） */
internal fun pad2(v: Int): String = if (v < 10) "0" + v else v.toString()
