package com.kitchenkds.ui.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.kitchenkds.BuildConfig
import com.kitchenkds.domain.model.UiSettings
import com.kitchenkds.ui.theme.KdsTheme
import com.kitchenkds.ui.viewmodel.KdsViewModel

/**
 * V5.4 云端诊断与数据同步卡片。
 *
 * 三块内容：
 *   ① 一键上传（带进度，完成后 Toast）
 *   ② 每日闭店自动上传开关（02:00 后首次启动 / 切后台静默同步，每天一次）
 *   ③ 高级配置折叠项：仓库名 + Token（默认取 local.properties 预置值，Token 掩码显示）
 */
@Composable
fun CloudSyncSection(
    settings: UiSettings,
    vm: KdsViewModel,
    modifier: Modifier = Modifier
) {
    val c = KdsTheme.colors
    val sync by vm.cloudSync.collectAsStateWithLifecycle()

    var showAdvanced by remember { mutableStateOf(false) }
    var tokenVisible by remember { mutableStateOf(false) }
    var repoInput by remember { mutableStateOf(settings.logUploadRepo) }
    var tokenInput by remember { mutableStateOf(settings.logUploadToken) }

    // 设置页保存后（或首次加载）同步到输入框
    LaunchedEffect(settings.logUploadRepo) { repoInput = settings.logUploadRepo }
    LaunchedEffect(settings.logUploadToken) { tokenInput = settings.logUploadToken }

    val builtInRepo = BuildConfig.DEFAULT_LOG_REPO
    val effectiveRepo = repoInput.trim().ifEmpty { builtInRepo }
    val hasToken = tokenInput.trim().isNotEmpty() || BuildConfig.DEFAULT_LOG_TOKEN.trim().isNotEmpty()
    val ready = effectiveRepo.isNotBlank() && hasToken

    Column(modifier = modifier.fillMaxWidth()) {
        // ── ① 一键上传 ──
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(text = "立即上传日志与订单", color = c.textPrimary, fontSize = 15.sp)
                Spacer(Modifier.height(3.dp))
                Text(
                    text = when {
                        sync.running -> if (sync.step.isBlank()) "上传中…" else sync.step
                        sync.lastMessage.isNotBlank() -> sync.lastMessage
                        ready -> "打包今日订单（CSV/TXT）与运行日志，推送到 " + effectiveRepo
                        else -> "尚未配置仓库 / Token，展开下方「高级配置」填写"
                    },
                    color = if (!sync.running && sync.lastMessage.isNotBlank() && !sync.lastSuccess) {
                        c.danger
                    } else {
                        c.textSecondary
                    },
                    fontSize = 12.sp
                )
            }
            Button(
                onClick = { vm.uploadDiagnosticsNow() },
                enabled = !sync.running,
                colors = ButtonDefaults.buttonColors(containerColor = c.accent)
            ) {
                if (sync.running) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(16.dp),
                        strokeWidth = 2.dp,
                        color = c.surface
                    )
                } else {
                    Text(text = "上传", fontSize = 14.sp, fontWeight = FontWeight.Bold)
                }
            }
        }

        // ── ② 每日闭店自动上传 ──
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(text = "每日闭店自动上传", color = c.textPrimary, fontSize = 15.sp)
                Spacer(Modifier.height(3.dp))
                Text(
                    text = "凌晨 02:00 后首次启动或切后台时静默同步当日数据，每天一次" +
                        "；上次自动上传：" +
                        (if (settings.logUploadLastDate.isBlank()) "从未" else settings.logUploadLastDate),
                    color = c.textSecondary,
                    fontSize = 12.sp
                )
            }
            Switch(
                checked = settings.logUploadEnabled,
                onCheckedChange = { vm.setLogUploadEnabled(it) },
                colors = SwitchDefaults.colors(checkedTrackColor = c.accent)
            )
        }

        // ── ③ 高级配置（折叠） ──
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable { showAdvanced = !showAdvanced }
                .padding(horizontal = 16.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = (if (showAdvanced) "▾ " else "▸ ") + "高级配置（仓库名 / Token）",
                color = c.accent,
                fontSize = 13.sp,
                fontWeight = FontWeight.Bold
            )
        }

        if (showAdvanced) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(c.surfaceHigh)
                    .padding(12.dp)
            ) {
                OutlinedTextField(
                    value = repoInput,
                    onValueChange = { repoInput = it },
                    singleLine = true,
                    label = { Text(text = "仓库 owner/repo") },
                    placeholder = {
                        Text(text = if (builtInRepo.isBlank()) "your-name/KitchenKDS-logs" else builtInRepo)
                    },
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(Modifier.height(10.dp))
                OutlinedTextField(
                    value = tokenInput,
                    onValueChange = { tokenInput = it },
                    singleLine = true,
                    label = { Text(text = "GitHub Token") },
                    placeholder = {
                        Text(
                            text = if (BuildConfig.DEFAULT_LOG_TOKEN.isBlank()) {
                                "ghp_… 或 github_pat_…"
                            } else {
                                "已内置默认 Token，可留空"
                            }
                        )
                    },
                    visualTransformation = if (tokenVisible) {
                        VisualTransformation.None
                    } else {
                        PasswordVisualTransformation()
                    },
                    modifier = Modifier.fillMaxWidth()
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    TextButton(onClick = { tokenVisible = !tokenVisible }) {
                        Text(
                            text = if (tokenVisible) "隐藏 Token" else "显示 Token",
                            color = c.textSecondary,
                            fontSize = 12.sp
                        )
                    }
                    Spacer(Modifier.weight(1f))
                    Button(
                        onClick = { vm.saveLogUploadConfig(repoInput, tokenInput) },
                        colors = ButtonDefaults.buttonColors(containerColor = c.accent)
                    ) {
                        Text(text = "保存配置", fontSize = 13.sp, fontWeight = FontWeight.Bold)
                    }
                }
                Text(
                    text = "Token 需要对该仓库有 contents:write 权限；仓库建议设为私有。" +
                        "留空则使用编译时 local.properties 的预置值" +
                        (if (builtInRepo.isBlank()) "（当前未预置）" else "（预置：" + builtInRepo + "）") +
                        "。保存后立即生效。",
                    color = c.textSecondary,
                    fontSize = 11.sp,
                    lineHeight = 16.sp
                )
            }
            Spacer(Modifier.height(8.dp))
        }

        Text(
            text = "上传内容：latest/latest_log.txt、latest/latest_orders.csv、latest/latest_orders.txt，" +
                "并归档到 archive/yyyy-MM-dd/。文件名与顶部备注都带版本号与上传时间。",
            color = c.textSecondary,
            fontSize = 11.sp,
            lineHeight = 16.sp,
            modifier = Modifier.padding(horizontal = 16.dp)
        )
    }
}
