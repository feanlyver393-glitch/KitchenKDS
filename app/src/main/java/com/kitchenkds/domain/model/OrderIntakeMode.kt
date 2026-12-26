package com.kitchenkds.domain.model

/**
 * V5.8 接单连接方式。
 *   USB_ONLY = 仅 USB 串口（升级后默认，保持原有行为）
 *   TCP_ONLY = 仅无线网络 TCP（9100 端口）
 *   DUAL     = 双模式：串口 + TCP 同时监听（过渡期验证用）
 * 两种输入最终都进同一条串行管线（OrderPipeline），不会并发写帧缓冲区。
 */
enum class OrderIntakeMode(val label: String) {
    USB_ONLY("仅 USB 串口"),
    TCP_ONLY("仅无线网络 (TCP)"),
    DUAL("双模式 (串口+网络)");

    val usesUsb: Boolean get() = this != TCP_ONLY
    val usesTcp: Boolean get() = this != USB_ONLY

    companion object {
        fun fromName(raw: String?): OrderIntakeMode =
            entries.firstOrNull { it.name == raw } ?: USB_ONLY
    }
}
