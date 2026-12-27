package com.kitchenkds.power

import android.accessibilityservice.AccessibilityService
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.provider.Settings
import android.view.accessibility.AccessibilityEvent
import com.kitchenkds.core.log.RingLog

/**
 * P1-1 免 Root DeX 重启菜单（无障碍服务）。
 *
 * 唯一职责：调用 performGlobalAction(GLOBAL_ACTION_POWER_DIALOG) 弹出系统电源菜单，
 * 由用户在系统菜单里手动点「重新启动 / 关机」——本服务不做任何自动点击。
 *
 * 不读取屏幕内容（config 中 canRetrieveWindowContent=false），
 * 不申请 WRITE_SECURE_SETTINGS / SYSTEM_ALERT_WINDOW / Root，onAccessibilityEvent / onInterrupt 留空。
 */
class PowerMenuAccessibilityService : AccessibilityService() {

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        RingLog.d(TAG, "service connected")
    }

    /** 不使用任何无障碍事件 */
    override fun onAccessibilityEvent(event: AccessibilityEvent?) = Unit

    /** 不处理中断 */
    override fun onInterrupt() = Unit

    override fun onUnbind(intent: Intent?): Boolean {
        if (instance === this) instance = null
        RingLog.d(TAG, "service unbound")
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        if (instance === this) instance = null
        RingLog.d(TAG, "service destroyed")
        super.onDestroy()
    }

    companion object {
        private const val TAG = "PowerMenu"

        @Volatile
        private var instance: PowerMenuAccessibilityService? = null

        /** 服务当前是否已绑定（系统已开启且进程内实例可用） */
        fun isBound(): Boolean = instance != null

        /**
         * 弹出系统电源菜单（重启 / 关机）。
         * @return true 表示已触发；false 表示服务未开启/未绑定或系统拒绝
         */
        fun showPowerDialog(): Boolean {
            val svc = instance
            if (svc == null) {
                RingLog.w(TAG, "showPowerDialog failed: service not bound")
                return false
            }
            return try {
                val ok = svc.performGlobalAction(GLOBAL_ACTION_POWER_DIALOG)
                if (ok) {
                    RingLog.d(TAG, "power dialog shown")
                } else {
                    RingLog.w(TAG, "showPowerDialog failed: performGlobalAction returned false")
                }
                ok
            } catch (t: Throwable) {
                RingLog.e(TAG, "showPowerDialog error: " + t.message)
                false
            }
        }

        /** 系统「设置 → 无障碍」里是否已开启本服务（不依赖服务当前是否已绑定） */
        fun isServiceEnabledInSettings(context: Context): Boolean {
            return try {
                val expected = ComponentName(context, PowerMenuAccessibilityService::class.java)
                val raw = Settings.Secure.getString(
                    context.contentResolver,
                    Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
                ) ?: return false
                raw.split(':').any { entry ->
                    val cn = ComponentName.unflattenFromString(entry.trim())
                    cn != null && cn == expected
                }
            } catch (t: Throwable) {
                RingLog.w(TAG, "isServiceEnabledInSettings error: " + t.message)
                false
            }
        }

        /** 跳转系统无障碍设置页 */
        fun openAccessibilitySettings(context: Context) {
            try {
                val intent = Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                context.startActivity(intent)
                RingLog.d(TAG, "open accessibility settings")
            } catch (t: Throwable) {
                RingLog.e(TAG, "openAccessibilitySettings error: " + t.message)
            }
        }
    }
}
