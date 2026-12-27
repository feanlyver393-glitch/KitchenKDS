package com.kitchenkds.ui.viewmodel

import androidx.compose.runtime.Immutable
import com.kitchenkds.core.state.SerialState
import com.kitchenkds.domain.model.Order
import com.kitchenkds.domain.model.OrderIntakeMode
import com.kitchenkds.domain.model.UiSettings

/** 页面栈（手写导航，不引 navigation-compose） */
enum class Screen {
    Main,
    History,
    Settings,
    Connection,
    SizeSettings,
    ThemeSettings,
    Export,
    SoundSettings,
    DataReset,
    ScheduleReset,

    // P1-2 设置页 1/2 级重构新增的 3 个二级页（追加在末尾，不改既有项的语义）
    SettingsIntake,
    SettingsData,
    SettingsAbout
}

@Immutable
data class KdsUiState(
    val serial: SerialState = SerialState.Disconnected,
    val activeOrders: List<Order> = emptyList(),
    val historyOrders: List<Order> = emptyList(),
    val nowMillis: Long = System.currentTimeMillis(),
    val selectionMode: Boolean = false,
    val selectedIds: Set<String> = emptySet(),
    val screen: Screen = Screen.Main,
    val settings: UiSettings = UiSettings(),
    /** P1-2：TCP 9100 是否正在监听（来自 TcpServerState.isListening），用于纯 TCP / 双模式下的连接圆点判定 */
    val tcpListening: Boolean = false
) {
    /**
     * 连接状态（主界面 / 设置页顶部圆点：绿=通，橙=未通）。
     *   USB_ONLY：串口已连接才算通（保持原逻辑）
     *   TCP_ONLY：TCP 正在监听即算通（不再因未插串口误报橙点）
     *   DUAL    ：串口已连接 或 TCP 正在监听，任一即可
     */
    val isConnected: Boolean
        get() = when (settings.intakeMode) {
            OrderIntakeMode.USB_ONLY -> serial is SerialState.Connected
            OrderIntakeMode.TCP_ONLY -> tcpListening
            OrderIntakeMode.DUAL -> serial is SerialState.Connected || tcpListening
        }
    val activeCount: Int get() = activeOrders.size
    val historyCount: Int get() = historyOrders.size
    val allSelected: Boolean
        get() = historyOrders.isNotEmpty() && selectedIds.size == historyOrders.size
}
