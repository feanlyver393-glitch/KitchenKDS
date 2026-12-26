package com.kitchenkds.net

import com.kitchenkds.core.log.RingLog
import com.kitchenkds.domain.model.OrderIntakeMode

/**
 * 接单传输方式的启停编排（纯逻辑，可单测）。
 *
 * 把所有「USB 串口 / TCP 服务」的启停判断集中在一处：
 *   USB_ONLY → 只启动串口，绝不绑定 9100（不占用端口）
 *   TCP_ONLY → 只启动 TCP，串口停掉
 *   DUAL     → 两者都启动
 * 模式或端口变化时才做启停，避免重复重启。
 */
class IntakeController(
    private val startUsb: () -> Unit,
    private val stopUsb: () -> Unit,
    private val startTcp: (Int) -> Unit,
    private val stopTcp: () -> Unit,
    private val onApplied: (OrderIntakeMode, Int) -> Unit = { _, _ -> }
) {
    private var currentMode: OrderIntakeMode? = null
    private var currentPort: Int = -1

    @Synchronized
    fun apply(mode: OrderIntakeMode, port: Int) {
        val safePort = port.coerceIn(1024, 65535)
        if (currentMode == mode && currentPort == safePort) return
        val prev = currentMode
        val prevUsb = prev?.usesUsb == true
        val prevTcp = prev?.usesTcp == true

        if (mode.usesTcp) {
            if (!prevTcp || currentPort != safePort) {
                stopTcp()
                startTcp(safePort)
            }
        } else if (prevTcp) {
            stopTcp()
        }

        if (mode.usesUsb) {
            if (!prevUsb) startUsb()
        } else if (prevUsb) {
            stopUsb()
        }

        currentMode = mode
        currentPort = safePort
        RingLog.d("Intake", "mode=" + mode + " tcp=" + (mode.usesTcp) + " port=" + safePort)
        onApplied(mode, safePort)
    }

    /** 进程退出 / onCleared：全部停掉 */
    @Synchronized
    fun stopAll() {
        stopTcp()
        stopUsb()
        currentMode = null
        currentPort = -1
    }

    @Synchronized
    fun currentMode(): OrderIntakeMode? = currentMode
}
