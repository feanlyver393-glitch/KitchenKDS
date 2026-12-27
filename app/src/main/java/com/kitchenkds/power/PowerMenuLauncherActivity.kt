package com.kitchenkds.power

import android.app.Activity
import android.os.Bundle
import android.widget.Toast
import com.kitchenkds.R
import com.kitchenkds.core.log.RingLog

/**
 * P1-1 DeX 桌面独立图标「重启菜单」入口（透明、无标题栏、不驻留）。
 *
 * 点击后：无障碍服务已绑定 → 立即弹出系统电源菜单（重启/关机由用户手动选择）→ 自销毁；
 * 未开启或未绑定 → Toast 提示并跳转系统无障碍设置页 → 自销毁。
 */
class PowerMenuLauncherActivity : Activity() {

    @Suppress("DEPRECATION") // minSdk 24：无过渡动画关闭用 overridePendingTransition（API 34 才弃用）
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null) {
            RingLog.d(TAG, "launcher invoked")
            val shown = PowerMenuAccessibilityService.showPowerDialog()
            if (!shown) {
                val enabled = PowerMenuAccessibilityService.isServiceEnabledInSettings(this)
                RingLog.w(TAG, "power dialog unavailable (enabledInSettings=" + enabled + ")")
                Toast.makeText(
                    applicationContext,
                    R.string.power_menu_toast_not_ready,
                    Toast.LENGTH_LONG
                ).show()
                PowerMenuAccessibilityService.openAccessibilitySettings(this)
            }
        }
        finish()
        overridePendingTransition(0, 0)
    }

    companion object {
        private const val TAG = "PowerMenu"
    }
}
