package com.kitchenkds.data.prefs

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.kitchenkds.core.log.RingLog
import com.kitchenkds.domain.model.AlertSounds
import com.kitchenkds.domain.model.OrderIntakeMode
import com.kitchenkds.domain.model.ThemeMode
import com.kitchenkds.domain.model.UiSettings
import java.io.IOException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.map

/** DataStore 实例必须挂在 Context 顶层，全局唯一 */
private val Context.kdsDataStore: DataStore<Preferences> by preferencesDataStore(name = "kds_prefs")

/**
 * 全局偏好仓库。
 *
 * V3：尺寸三项 + 主题
 * V4：音效开关/音色/次数/间隔 + 定时重置开关/时间
 */
class AppPreferences(private val context: Context) {

    private companion object {
        const val TAG = "Prefs"

        val KEY_CARD_WIDTH = floatPreferencesKey("ui_card_width")
        val KEY_ITEM_SPACING = floatPreferencesKey("ui_item_spacing")
        val KEY_FONT_SCALE = floatPreferencesKey("ui_font_scale")
        val KEY_THEME_MODE = stringPreferencesKey("ui_theme_mode")
        // V4.3 卡片高度占比 / 蓝条高度 / 蓝条字号
        val KEY_CARD_HEIGHT_RATIO = floatPreferencesKey("ui_card_height_ratio")
        val KEY_HEADER_HEIGHT = floatPreferencesKey("ui_header_height")
        val KEY_HEADER_SCALE = floatPreferencesKey("ui_header_scale")

        val KEY_SOUND_ENABLED = booleanPreferencesKey("sound_enabled")
        /** V5：内置音效 "0".."4" 或 "CUSTOM" */
        val KEY_SOUND_MODE = stringPreferencesKey("sound_mode")
        /** V5：自定义音效原始文件名（仅展示） */
        val KEY_CUSTOM_SOUND_NAME = stringPreferencesKey("custom_sound_name")
        /** V5：true = 闹钟通道（静音也响） */
        val KEY_SOUND_ALARM_CHANNEL = booleanPreferencesKey("sound_alarm_channel")
        /** V4 遗留：只用于老配置的迁移读取 */
        val KEY_SOUND_ID = intPreferencesKey("sound_id")
        val KEY_SOUND_TIMES = intPreferencesKey("sound_times")
        val KEY_SOUND_INTERVAL = intPreferencesKey("sound_interval_sec")

        // V5.4 云端诊断与数据同步
        val KEY_LOG_UPLOAD_ENABLED = booleanPreferencesKey("log_upload_enabled")
        val KEY_LOG_UPLOAD_REPO = stringPreferencesKey("log_upload_repo")
        val KEY_LOG_UPLOAD_TOKEN = stringPreferencesKey("log_upload_token")
        val KEY_LOG_UPLOAD_LAST_DATE = stringPreferencesKey("log_upload_last_date")

        // V5.8 接单连接方式
        val KEY_INTAKE_MODE = stringPreferencesKey("intake_mode")
        val KEY_TCP_PORT = intPreferencesKey("tcp_port")

        val KEY_AUTO_RESET_ENABLED = booleanPreferencesKey("auto_reset_enabled")
        val KEY_AUTO_RESET_HOUR = intPreferencesKey("auto_reset_hour")
        val KEY_AUTO_RESET_MINUTE = intPreferencesKey("auto_reset_minute")
    }

    val settings: Flow<UiSettings> = context.kdsDataStore.data
        .catch { e ->
            RingLog.e(TAG, "read fail: " + e.message)
            if (e is IOException) emit(emptyPreferences()) else throw e
        }
        .map { p ->
            UiSettings(
                cardWidth = p[KEY_CARD_WIDTH] ?: 260f,
                itemSpacing = p[KEY_ITEM_SPACING] ?: 4f,
                fontScale = p[KEY_FONT_SCALE] ?: 1.0f,
                cardHeightRatio = p[KEY_CARD_HEIGHT_RATIO] ?: 0.85f,
                headerHeight = p[KEY_HEADER_HEIGHT] ?: 44f,
                headerScale = p[KEY_HEADER_SCALE] ?: 1.0f,
                themeMode = ThemeMode.fromName(p[KEY_THEME_MODE]),
                soundEnabled = p[KEY_SOUND_ENABLED] ?: true,
                // 老版本只有 sound_id(0..2)，没有 sound_mode：缺省时用它迁移
                soundMode = p[KEY_SOUND_MODE]
                    ?: ((p[KEY_SOUND_ID] ?: 0).coerceIn(0, 4).toString()),
                customSoundName = p[KEY_CUSTOM_SOUND_NAME] ?: "",
                soundUseAlarmChannel = p[KEY_SOUND_ALARM_CHANNEL] ?: true,
                soundTimes = p[KEY_SOUND_TIMES] ?: 2,
                soundIntervalSec = p[KEY_SOUND_INTERVAL] ?: 1,
                logUploadEnabled = p[KEY_LOG_UPLOAD_ENABLED] ?: false,
                logUploadRepo = p[KEY_LOG_UPLOAD_REPO] ?: "",
                logUploadToken = p[KEY_LOG_UPLOAD_TOKEN] ?: "",
                logUploadLastDate = p[KEY_LOG_UPLOAD_LAST_DATE] ?: "",
                intakeMode = OrderIntakeMode.fromName(p[KEY_INTAKE_MODE]),
                tcpPort = (p[KEY_TCP_PORT] ?: UiSettings.TCP_PORT_DEFAULT)
                    .coerceIn(UiSettings.TCP_PORT_MIN, UiSettings.TCP_PORT_MAX),
                autoResetEnabled = p[KEY_AUTO_RESET_ENABLED] ?: false,
                autoResetHour = p[KEY_AUTO_RESET_HOUR] ?: 4,
                autoResetMinute = p[KEY_AUTO_RESET_MINUTE] ?: 0
            ).sanitized()
        }

    suspend fun setCardWidth(value: Float) = edit {
        it[KEY_CARD_WIDTH] = value.coerceIn(UiSettings.CARD_WIDTH_MIN, UiSettings.CARD_WIDTH_MAX)
    }

    suspend fun setItemSpacing(value: Float) = edit {
        it[KEY_ITEM_SPACING] = value.coerceIn(UiSettings.ITEM_SPACING_MIN, UiSettings.ITEM_SPACING_MAX)
    }

    suspend fun setFontScale(value: Float) = edit {
        it[KEY_FONT_SCALE] = value.coerceIn(UiSettings.FONT_SCALE_MIN, UiSettings.FONT_SCALE_MAX)
    }

    /** 卡片最大高度占屏比 0.30 ~ 1.00 */
    suspend fun setCardHeightRatio(value: Float) = edit {
        it[KEY_CARD_HEIGHT_RATIO] = value.coerceIn(
            UiSettings.CARD_HEIGHT_RATIO_MIN,
            UiSettings.CARD_HEIGHT_RATIO_MAX
        )
    }

    /** 蓝条最小高度 32 ~ 180dp */
    suspend fun setHeaderHeight(value: Float) = edit {
        it[KEY_HEADER_HEIGHT] = value.coerceIn(
            UiSettings.HEADER_HEIGHT_MIN,
            UiSettings.HEADER_HEIGHT_MAX
        )
    }

    /** 蓝条字号附加倍率 0.5 ~ 3.0 */
    suspend fun setHeaderScale(value: Float) = edit {
        it[KEY_HEADER_SCALE] = value.coerceIn(
            UiSettings.HEADER_SCALE_MIN,
            UiSettings.HEADER_SCALE_MAX
        )
    }

    suspend fun setThemeMode(mode: ThemeMode) = edit {
        it[KEY_THEME_MODE] = mode.name
    }

    suspend fun setSoundEnabled(enabled: Boolean) = edit {
        it[KEY_SOUND_ENABLED] = enabled
    }

    /** V5：切换内置音效 / CUSTOM */
    suspend fun setSoundMode(mode: String) = edit {
        val safe = if (AlertSounds.isValidMode(mode)) mode else AlertSounds.fallback().mode
        it[KEY_SOUND_MODE] = safe
    }

    /** V5：自定义音效展示名 */
    suspend fun setCustomSoundName(name: String) = edit {
        it[KEY_CUSTOM_SOUND_NAME] = name
    }

    /** V5：闹钟通道开关 */
    suspend fun setSoundUseAlarmChannel(useAlarm: Boolean) = edit {
        it[KEY_SOUND_ALARM_CHANNEL] = useAlarm
    }

    suspend fun setSoundTimes(times: Int) = edit {
        it[KEY_SOUND_TIMES] = times.coerceIn(UiSettings.SOUND_TIMES_MIN, UiSettings.SOUND_TIMES_MAX)
    }

    suspend fun setSoundInterval(seconds: Int) = edit {
        it[KEY_SOUND_INTERVAL] =
            seconds.coerceIn(UiSettings.SOUND_INTERVAL_MIN, UiSettings.SOUND_INTERVAL_MAX)
    }

    // ── V5.8 接单连接方式 ──

    suspend fun setIntakeMode(mode: OrderIntakeMode) = edit {
        it[KEY_INTAKE_MODE] = mode.name
    }

    suspend fun setTcpPort(port: Int) = edit {
        it[KEY_TCP_PORT] = port.coerceIn(UiSettings.TCP_PORT_MIN, UiSettings.TCP_PORT_MAX)
    }

    // ── V5.4 云端诊断与数据同步 ──

    suspend fun setLogUploadEnabled(enabled: Boolean) = edit {
        it[KEY_LOG_UPLOAD_ENABLED] = enabled
    }

    /** 保存仓库 / Token（空串表示"使用内置默认值"） */
    suspend fun setLogUploadConfig(repo: String, token: String) = edit {
        it[KEY_LOG_UPLOAD_REPO] = repo.trim()
        it[KEY_LOG_UPLOAD_TOKEN] = token.trim()
    }

    /** 记录自动上传成功日期，避免同一天重复上传 */
    suspend fun setLogUploadLastDate(date: String) = edit {
        it[KEY_LOG_UPLOAD_LAST_DATE] = date.trim()
    }

    suspend fun setAutoReset(enabled: Boolean, hour: Int, minute: Int) = edit {
        it[KEY_AUTO_RESET_ENABLED] = enabled
        it[KEY_AUTO_RESET_HOUR] = hour.coerceIn(0, 23)
        it[KEY_AUTO_RESET_MINUTE] = minute.coerceIn(0, 59)
    }

    suspend fun setAutoResetEnabled(enabled: Boolean) = edit {
        it[KEY_AUTO_RESET_ENABLED] = enabled
    }

    suspend fun setAutoResetTime(hour: Int, minute: Int) = edit {
        it[KEY_AUTO_RESET_HOUR] = hour.coerceIn(0, 23)
        it[KEY_AUTO_RESET_MINUTE] = minute.coerceIn(0, 59)
    }

    suspend fun resetToDefault() = edit {
        it[KEY_CARD_WIDTH] = 260f
        it[KEY_ITEM_SPACING] = 4f
        it[KEY_FONT_SCALE] = 1.0f
        it[KEY_CARD_HEIGHT_RATIO] = 0.85f
        it[KEY_HEADER_HEIGHT] = 44f
        it[KEY_HEADER_SCALE] = 1.0f
        it[KEY_THEME_MODE] = ThemeMode.DARK.name
        it[KEY_SOUND_MODE] = AlertSounds.fallback().mode
        it[KEY_CUSTOM_SOUND_NAME] = ""
        it[KEY_SOUND_ALARM_CHANNEL] = true
    }

    private suspend fun edit(block: (androidx.datastore.preferences.core.MutablePreferences) -> Unit) {
        try {
            context.kdsDataStore.edit { prefs -> block(prefs) }
        } catch (t: Throwable) {
            RingLog.e(TAG, "write fail: " + t.message)
        }
    }
}
