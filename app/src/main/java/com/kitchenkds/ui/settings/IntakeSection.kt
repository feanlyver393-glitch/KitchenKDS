package com.kitchenkds.ui.settings

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.RadioButtonDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.kitchenkds.domain.model.OrderIntakeMode
import com.kitchenkds.domain.model.UiSettings
import com.kitchenkds.ui.theme.KdsTheme
import com.kitchenkds.ui.viewmodel.KdsViewModel
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * V5.8 接单连接方式卡片：串口 / 无线 TCP 三选一 + 端口 + 状态展示。
 */
@Composable
fun IntakeSection(
    settings: UiSettings,
    vm: KdsViewModel,
    modifier: Modifier = Modifier
) {
    val c = KdsTheme.colors
    val tcp by vm.tcpState.collectAsStateWithLifecycle()

    var selectedMode by remember { mutableStateOf(settings.intakeMode) }
    var portInput by remember { mutableStateOf(settings.tcpPort.toString()) }
    LaunchedEffect(settings.intakeMode) { selectedMode = settings.intakeMode }
    LaunchedEffect(settings.tcpPort) { portInput = settings.tcpPort.toString() }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp)
    ) {
        for (mode in OrderIntakeMode.entries) {
            val hint = when (mode) {
                OrderIntakeMode.USB_ONLY -> "只监听 USB 串口（升级后默认，不占用 9100 端口）"
                OrderIntakeMode.TCP_ONLY -> "只监听局域网 TCP（不使用 USB 串口）"
                OrderIntakeMode.DUAL -> "串口 + TCP 同时监听（过渡期验证用）"
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { selectedMode = mode }
                    .padding(vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                RadioButton(
                    selected = selectedMode == mode,
                    onClick = { selectedMode = mode },
                    colors = RadioButtonDefaults.colors(
                        selectedColor = c.accent,
                        unselectedColor = c.textSecondary
                    )
                )
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = mode.label,
                        color = c.textPrimary,
                        fontSize = 15.sp,
                        fontWeight = if (selectedMode == mode) FontWeight.Bold else FontWeight.Normal
                    )
                    Text(text = hint, color = c.textSecondary, fontSize = 11.sp)
                }
            }
        }

        Spacer(Modifier.height(6.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(
                value = portInput,
                onValueChange = { v -> portInput = v.filter { it.isDigit() }.take(5) },
                singleLine = true,
                label = { Text(text = "TCP 端口 (1024~65535)") },
                modifier = Modifier.width(180.dp)
            )
            Spacer(Modifier.width(10.dp))
            Button(
                onClick = {
                    val port = portInput.toIntOrNull() ?: settings.tcpPort
                    vm.applyIntakeConfig(selectedMode, port)
                },
                colors = ButtonDefaults.buttonColors(containerColor = c.accent)
            ) {
                Text(text = "应用 / 重启监听", fontSize = 14.sp, fontWeight = FontWeight.Bold)
            }
        }

        Spacer(Modifier.height(8.dp))
        val tcpEnabled = settings.intakeMode.usesTcp
        val statusText = when {
            !tcpEnabled -> "TCP 未开启（当前 " + settings.intakeMode.label + "）"
            tcp.error != null -> "错误：" + tcp.error
            tcp.isListening -> "监听中"
            else -> "未开启"
        }
        val address = if (tcpEnabled) {
            (tcp.localIp ?: "未获取到局域网 IP") + ":" + tcp.port
        } else {
            "—"
        }
        val lastAt = if (tcp.lastReceivedAtMs > 0L) {
            SimpleDateFormat("HH:mm:ss", Locale.US).format(Date(tcp.lastReceivedAtMs))
        } else {
            "—"
        }
        InfoLine("本机接单地址", address)
        InfoLine("监听状态", statusText)
        InfoLine("累计收包字节数", tcp.totalBytes.toString())
        InfoLine("最近 POS 来源 IP", tcp.lastClientIp ?: "—")
        InfoLine("最近收包时间", lastAt)
        Spacer(Modifier.height(6.dp))
    }
}

@Composable
private fun InfoLine(label: String, value: String) {
    val c = KdsTheme.colors
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 3.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(text = label, color = c.textSecondary, fontSize = 13.sp, modifier = Modifier.weight(1f))
        Text(text = value, color = c.textPrimary, fontSize = 13.sp, fontWeight = FontWeight.Medium)
    }
}
