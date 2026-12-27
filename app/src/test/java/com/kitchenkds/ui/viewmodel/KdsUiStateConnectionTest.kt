package com.kitchenkds.ui.viewmodel

import com.kitchenkds.core.state.SerialState
import com.kitchenkds.domain.model.OrderIntakeMode
import com.kitchenkds.domain.model.UiSettings
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * P1-2：顶部连接圆点判定（KdsUiState.isConnected）纯逻辑单测。
 *   USB_ONLY：只看串口是否已连接（保持原逻辑）
 *   TCP_ONLY：只看 TCP 是否正在监听（不再因未插串口误报橙点）
 *   DUAL    ：串口已连接 或 TCP 监听中，任一即可
 */
class KdsUiStateConnectionTest {

    private val connectedSerial = SerialState.Connected("FTDI", 9600)

    private fun state(
        mode: OrderIntakeMode,
        serial: SerialState = SerialState.Disconnected,
        tcpListening: Boolean = false
    ) = KdsUiState(
        serial = serial,
        settings = UiSettings(intakeMode = mode),
        tcpListening = tcpListening
    )

    @Test
    fun usbOnlyConnectedSerialIsGreen() {
        assertTrue(state(OrderIntakeMode.USB_ONLY, serial = connectedSerial).isConnected)
    }

    @Test
    fun usbOnlyDisconnectedSerialIsOrangeEvenIfTcpListens() {
        assertFalse(state(OrderIntakeMode.USB_ONLY, tcpListening = true).isConnected)
    }

    @Test
    fun tcpOnlyListeningIsGreenWithoutSerial() {
        assertTrue(state(OrderIntakeMode.TCP_ONLY, tcpListening = true).isConnected)
    }

    @Test
    fun tcpOnlyNotListeningIsOrangeEvenIfSerialConnected() {
        assertFalse(state(OrderIntakeMode.TCP_ONLY, serial = connectedSerial).isConnected)
    }

    @Test
    fun dualIsGreenWhenEitherChannelIsUp() {
        assertTrue(state(OrderIntakeMode.DUAL, tcpListening = true).isConnected)
        assertTrue(state(OrderIntakeMode.DUAL, serial = connectedSerial).isConnected)
        assertFalse(state(OrderIntakeMode.DUAL).isConnected)
    }
}
