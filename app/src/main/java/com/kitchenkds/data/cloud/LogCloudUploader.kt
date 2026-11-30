package com.kitchenkds.data.cloud

import android.content.Context
import android.util.Base64
import com.kitchenkds.BuildConfig
import com.kitchenkds.core.log.RingLog
import com.kitchenkds.data.export.ExportUtil
import com.kitchenkds.domain.model.Order
import com.kitchenkds.domain.model.UiSettings
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import org.json.JSONObject

/**
 * 诊断日志与收单数据云端同步（V5.4）。
 *
 * 为什么要这个：现场机器在店里，出问题时只能靠人工"长按导日志 → 微信发文件"，
 * 一旦机器被搬走 / 人不在店里就完全拿不到现场数据。这里把日志与当日订单直接推到
 * 一个私有 GitHub 仓库，调试时让 AI 或人直接读固定路径即可。
 *
 * 只用 HttpURLConnection + org.json + android.util.Base64，不引任何重型网络库。
 *
 * 上传路径（双份，兼顾"固定读取"与"历史归档"）：
 *   latest/latest_log.txt          每次都覆盖 —— AI 调试固定读这个
 *   latest/latest_orders.csv       同上
 *   latest/latest_orders.txt       同上
 *   archive/yyyy-MM-dd/log_HHmmss.txt
 *   archive/yyyy-MM-dd/orders_HHmmss.csv
 */
class LogCloudUploader(private val context: Context) {

    private companion object {
        const val TAG = "CloudSync"
        const val API = "https://api.github.com/repos/"
        const val USER_AGENT = "KitchenKDS"
        const val BRANCH = "main"
    }

    /** 解析后的上传目标 */
    data class Config(val repo: String, val token: String)

    /** 上传状态（协程 Flow 发射，UI 直接渲染） */
    sealed class State {
        object Preparing : State()
        data class Uploading(val step: String, val index: Int, val total: Int) : State()
        data class Success(val message: String) : State()
        data class Failure(val message: String) : State()
    }

    private data class Payload(val path: String, val content: String)

    private val dayFmt = SimpleDateFormat("yyyy-MM-dd", Locale.US)
    private val clockFmt = SimpleDateFormat("HHmmss", Locale.US)
    private val stampFmt = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US)

    /**
     * 配置优先级：设置页保存值 -> BuildConfig（local.properties 预置值）。
     * 两边都空时 repo 为空串，调用方据此提示用户去填。
     */
    fun resolveConfig(settings: UiSettings): Config {
        val repo = settings.logUploadRepo.trim().ifEmpty { BuildConfig.DEFAULT_LOG_REPO.trim() }
        val token = settings.logUploadToken.trim().ifEmpty { BuildConfig.DEFAULT_LOG_TOKEN.trim() }
        return Config(repo, token)
    }

    /** 是否已经具备可用的上传配置 */
    fun isConfigured(settings: UiSettings): Boolean {
        val cfg = resolveConfig(settings)
        return cfg.repo.isNotBlank() && cfg.token.isNotBlank()
    }

    /**
     * 执行一次完整上传。
     * @param orders 订单快照（调用方传入全部订单，这里按"当日 / 最近 24 小时"筛选）
     */
    fun upload(settings: UiSettings, orders: List<Order>): Flow<State> = flow {
        val cfg = resolveConfig(settings)
        if (cfg.repo.isBlank() || !cfg.repo.contains("/")) {
            emit(State.Failure("未配置仓库：请填写 owner/repo（例如 your-name/KitchenKDS-logs）"))
            return@flow
        }
        if (cfg.token.isBlank()) {
            emit(State.Failure("未配置 Token：请在高级配置里填写 GitHub Token"))
            return@flow
        }

        emit(State.Preparing)
        val now = System.currentTimeMillis()
        val day = dayFmt.format(Date(now))
        val clock = clockFmt.format(Date(now))
        val recent = pickRecentOrders(orders, now)

        val logText = buildLogText(now)
        val csvText = ExportUtil.buildOrderCsv(recent)
        val txtText = ExportUtil.buildOrderTxt(recent)

        val payloads = listOf(
            Payload("latest/latest_log.txt", logText),
            Payload("latest/latest_orders.csv", csvText),
            Payload("latest/latest_orders.txt", txtText),
            Payload("archive/" + day + "/log_" + clock + ".txt", logText),
            Payload("archive/" + day + "/orders_" + clock + ".csv", csvText)
        )

        var index = 0
        for (payload in payloads) {
            emit(State.Uploading(payload.path, index, payloads.size))
            try {
                putFile(cfg, payload.path, payload.content)
            } catch (t: Throwable) {
                if (t is kotlinx.coroutines.CancellationException) throw t
                RingLog.e(TAG, "upload failed at " + payload.path + ": " + t.message)
                emit(State.Failure(describe(t, payload.path)))
                return@flow
            }
            index++
        }
        emit(State.Uploading("完成", payloads.size, payloads.size))
        RingLog.d(TAG, "upload ok files=" + payloads.size + " repo=" + cfg.repo)
        emit(State.Success("已上传 " + payloads.size + " 个文件到 " + cfg.repo))
    }.flowOn(Dispatchers.IO)

    // ───────────────── 数据打包 ─────────────────

    /** 当日 00:00 起的订单；当天还没有单则退回最近 24 小时，保证有数据可看 */
    private fun pickRecentOrders(orders: List<Order>, now: Long): List<Order> {
        val startOfDay = Calendar.getInstance().apply {
            timeInMillis = now
            set(Calendar.HOUR_OF_DAY, 0)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis
        val today = orders.filter { it.receivedAtMillis >= startOfDay }
        if (today.isNotEmpty()) return today
        val since = now - 24L * 60L * 60L * 1000L
        return orders.filter { it.receivedAtMillis >= since }
    }

    private fun buildLogText(now: Long): String {
        val sb = StringBuilder(8192)
        sb.append("========== KitchenKDS 诊断日志 ==========").append("\n")
        sb.append("版本: ").append(BuildConfig.VERSION_NAME).append(" (").append(BuildConfig.VERSION_CODE).append(")").append("\n")
        sb.append("上传时间: ").append(stampFmt.format(Date(now))).append("\n")
        sb.append("设备: ").append(android.os.Build.MANUFACTURER).append(" ").append(android.os.Build.MODEL)
            .append(" / Android ").append(android.os.Build.VERSION.RELEASE)
            .append(" / SDK ").append(android.os.Build.VERSION.SDK_INT).append("\n")
        sb.append("==========================================").append("\n")
        val dump = RingLog.dump()
        sb.append(if (dump.isBlank()) "(本次运行还没有日志)" else dump)
        sb.append("\n")
        return sb.toString()
    }

    // ───────────────── GitHub Contents API ─────────────────

    private fun contentsUrl(cfg: Config, path: String): String {
        val encodedPath = path.split("/").joinToString("/") { segment ->
            URLEncoder.encode(segment, "UTF-8").replace("+", "%20")
        }
        return API + cfg.repo.trim() + "/contents/" + encodedPath
    }

    /** 覆盖更新前必须先拿到已有文件的 sha，否则 PUT 会 422 */
    private fun fetchSha(cfg: Config, path: String): String? {
        val conn = open(cfg, "GET", contentsUrl(cfg, path) + "?ref=" + BRANCH)
        try {
            val code = conn.responseCode
            if (code == HttpURLConnection.HTTP_NOT_FOUND) return null
            if (code != HttpURLConnection.HTTP_OK) {
                throw IOException("查询 " + path + " 失败 HTTP " + code + " " + readError(conn))
            }
            val body = conn.inputStream.bufferedReader().use { it.readText() }
            val sha = JSONObject(body).optString("sha", "")
            return sha.ifBlank { null }
        } finally {
            conn.disconnect()
        }
    }

    private fun putFile(cfg: Config, path: String, content: String) {
        val sha = fetchSha(cfg, path)
        val bytes = content.toByteArray(Charsets.UTF_8)
        val json = JSONObject()
        json.put("message", "KitchenKDS diagnostics " + path)
        json.put("content", Base64.encodeToString(bytes, Base64.NO_WRAP))
        json.put("branch", BRANCH)
        if (sha != null) json.put("sha", sha)

        val conn = open(cfg, "PUT", contentsUrl(cfg, path))
        try {
            conn.doOutput = true
            conn.setRequestProperty("Content-Type", "application/json; charset=utf-8")
            conn.outputStream.use { out -> out.write(json.toString().toByteArray(Charsets.UTF_8)) }
            val code = conn.responseCode
            if (code !in 200..299) {
                throw IOException("上传 " + path + " 失败 HTTP " + code + " " + readError(conn))
            }
        } finally {
            conn.disconnect()
        }
    }

    private fun open(cfg: Config, method: String, url: String): HttpURLConnection {
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.requestMethod = method
        conn.connectTimeout = 15_000
        conn.readTimeout = 30_000
        conn.instanceFollowRedirects = true
        conn.setRequestProperty("Authorization", "Bearer " + cfg.token.trim())
        conn.setRequestProperty("Accept", "application/vnd.github+json")
        conn.setRequestProperty("User-Agent", USER_AGENT)
        return conn
    }

    private fun readError(conn: HttpURLConnection): String {
        val text = try {
            conn.errorStream?.bufferedReader()?.use { it.readText() }.orEmpty()
        } catch (t: Throwable) {
            ""
        }
        if (text.isBlank()) return ""
        return try {
            JSONObject(text).optString("message", text.take(200))
        } catch (t: Throwable) {
            text.take(200)
        }
    }

    /** 把异常翻译成后厨/运维能看懂的话 */
    private fun describe(t: Throwable, path: String): String {
        val msg = t.message ?: "未知错误"
        return when {
            msg.contains("HTTP 401") -> "Token 无效或已过期（401）：请重新填写 GitHub Token"
            msg.contains("HTTP 403") -> "没有写入权限或触发限额（403）：确认 Token 有 contents:write"
            msg.contains("HTTP 404") -> "仓库不存在或 Token 无权访问（404）：检查 owner/repo 与私有库权限"
            msg.contains("HTTP 409") -> "仓库为空，先在 GitHub 上建一个 README 提交（409）"
            else -> "上传 " + path + " 失败：" + msg
        }
    }
}
