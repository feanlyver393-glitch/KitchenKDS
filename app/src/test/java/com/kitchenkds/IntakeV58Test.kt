package com.kitchenkds

import com.kitchenkds.data.parser.FrameSplitter
import com.kitchenkds.data.parser.GarbledFrameFilter
import com.kitchenkds.data.parser.RawFrame
import com.kitchenkds.data.pipeline.OrderPipeline
import com.kitchenkds.domain.dict.MenuDictionary
import com.kitchenkds.domain.model.OrderIntakeMode
import com.kitchenkds.domain.model.OrderKind
import com.kitchenkds.domain.order.ReprintDeduplicator
import com.kitchenkds.domain.usecase.AssembleOrderUseCase
import com.kitchenkds.net.IntakeController
import com.kitchenkds.net.TcpPrintServer
import java.net.ServerSocket
import java.net.Socket
import java.nio.charset.Charset
import java.util.Collections
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * V5.8 接单与串口脏数据 4 个必测场景。
 */
class IntakeV58Test {

    private val eucKr: Charset = try {
        Charset.forName("x-windows-949")
    } catch (t: Throwable) {
        Charset.forName("EUC-KR")
    }

    @Before
    fun setUp() {
        MenuDictionary.build()
    }

    // ── ① TCP 短连接发 EUC-KR 字节流后 EOF 立即出单 ──
    @Test
    fun tcpShortConnectionFlushesOnEof() {
        val frames = Collections.synchronizedList(ArrayList<RawFrame>())
        val pipeline = OrderPipeline()
        val server = TcpPrintServer(
            onBytes = { bytes ->
                synchronized(pipeline) {
                    pipeline.onData(bytes, System.currentTimeMillis()) { frames.add(it) }
                }
            },
            onClientEof = {
                synchronized(pipeline) {
                    pipeline.onEof(System.currentTimeMillis()) { frames.add(it) }
                }
            },
            log = { _, _, _ -> }
        )
        val port = 20000 + (System.nanoTime() % 20000).toInt()
        server.start(port)
        try {
            waitUntil(3000) { server.currentState().isListening }
            // 不含结尾换行：EOF 时必须靠 onEof 立即切出残留行
            val text = "[] 8\n마파두부 1 추가"
            Socket("127.0.0.1", port).use { sock ->
                sock.getOutputStream().write(text.toByteArray(eucKr))
                sock.getOutputStream().flush()
            }
            waitUntil(3000) { frames.isNotEmpty() }
            assertTrue("EOF 后应立即切出帧", frames.isNotEmpty())

            val order = AssembleOrderUseCase().invoke(frames[0], 1)
            assertNotNull(order)
            assertEquals("8", order!!.tableNo)
            assertEquals(1, order.allItems.size)
            assertEquals("마파두부", order.allItems[0].koreanName)
            assertEquals(1, order.allItems[0].quantity)
            assertTrue(server.currentState().totalBytes > 0L)
        } finally {
            server.stop()
        }
    }

    // ── ② 12-25 乱码样本被拦截不入库 ──
    @Test
    fun garbledSampleIsDropped() {
        val sample = "~|<|\uF8F7@ I껧 H  €@ \uF8F7! 鷗"
        val frame = RawFrame(OrderKind.UNKNOWN, listOf(sample), 1000L)
        val order = AssembleOrderUseCase().invoke(frame, 1)
        assertNotNull(order)
        // 桌号提取不到 → "?"，所有条目都是 MISS（译文等于韩文原名）
        assertEquals("?", order!!.tableNo)
        assertTrue(order.allItems.isNotEmpty())
        assertTrue(order.allItems.all { it.chineseName == it.koreanName })
        assertTrue(
            "乱码 UNKNOWN 帧必须被拦截",
            GarbledFrameFilter.shouldDrop(frame.kind, order.tableNo, order.allItems, frame.text())
        )
        // 正常订单不能被误杀
        val normal = RawFrame(OrderKind.UNKNOWN, listOf("[] 8", "마파두부 1 추가"), 1000L)
        val normalOrder = AssembleOrderUseCase().invoke(normal, 2)!!
        assertFalse(
            GarbledFrameFilter.shouldDrop(normal.kind, normalOrder.tableNo, normalOrder.allItems, normal.text())
        )
    }

    // ── ③ 12-26 粘包样本：过滤表头 + 拆帧 + 去重，不生成 "주문 구분 ×2" ──
    @Test
    fun stickyPacketIsSplitAndDeduplicated() {
        val pipeline = OrderPipeline()
        val frames = ArrayList<RawFrame>()
        val text = listOf(
            "문 서]",
            "[] 8",
            "마파두부 1 추가",
            "주문  구분",
            "[] 8",
            "마파두부 1 추가",
            "주문  구분",
            "[] 8",
            "마파두부 1 추가"
        ).joinToString("\n") + "\n"
        pipeline.onData(text.toByteArray(eucKr), System.currentTimeMillis()) { frames.add(it) }
        // 最后一段靠 EOF 切出
        pipeline.onEof(System.currentTimeMillis()) { frames.add(it) }

        assertEquals("应拆成 3 段独立小票", 3, frames.size)
        val assemble = AssembleOrderUseCase()
        val orders = frames.map { assemble.invoke(it, 1)!! }

        for (order in orders) {
            assertEquals("8", order.tableNo)
            assertEquals(1, order.allItems.size)
            val item = order.allItems[0]
            assertEquals("마파두부", item.koreanName)
            // 三次 "마파두부 1 추가" 不能粘成 ×3
            assertEquals(1, item.quantity)
            assertFalse(
                "表头 주문 구분 不能作为菜品入库",
                item.koreanName.replace(" ", "").contains("주문구분")
            )
        }
        // 后续相同段被标成 REPRINT，交给 Ingest 幂等去重
        assertEquals(OrderKind.REPRINT, orders[1].kind)
        assertEquals(OrderKind.REPRINT, orders[2].kind)
        assertFalse(orders[1].kind == OrderKind.REPRINT && orders[1].tableNo != "8")

        // 用与 Ingest 相同的去重规则验证：第 2、3 段会被丢弃
        val firstCandidate = ReprintDeduplicator.Candidate(
            orderId = "o1",
            receivedAtMillis = orders[0].receivedAtMillis,
            items = orders[0].allItems
        )
        for (i in 1..2) {
            assertNotNull(
                "第 ${i + 1} 段应被识别为重复重打",
                ReprintDeduplicator.findDuplicate(
                    orders[i],
                    listOf(firstCandidate),
                    orders[i].receivedAtMillis + i
                )
            )
        }
    }

    // ── ④ USB_ONLY 模式下不占用 9100 端口 ──
    @Test
    fun usbOnlyModeDoesNotBindTcpPort() {
        val calls = ArrayList<String>()
        val controller = IntakeController(
            startUsb = { calls.add("usb.start") },
            stopUsb = { calls.add("usb.stop") },
            startTcp = { port -> calls.add("tcp.start:$port") },
            stopTcp = { calls.add("tcp.stop") }
        )
        controller.apply(OrderIntakeMode.USB_ONLY, 9100)
        assertEquals(listOf("usb.start"), calls)
        assertTrue("USB_ONLY 绝不能启动 TCP 监听", calls.none { it.startsWith("tcp.start") })

        // 9100 端口此时应仍然可被绑定（未被本进程占用）
        var free = true
        try {
            ServerSocket(9100).use { }
        } catch (t: Throwable) {
            free = false
        }
        assertTrue("USB_ONLY 模式下 9100 端口不应被占用", free)

        // 切到 TCP_ONLY：停串口、启 TCP
        calls.clear()
        controller.apply(OrderIntakeMode.TCP_ONLY, 9100)
        assertTrue(calls.contains("tcp.start:9100"))
        assertTrue(calls.contains("usb.stop"))

        // 切到 DUAL：串口也启动，TCP 不重复启动（同端口）
        calls.clear()
        controller.apply(OrderIntakeMode.DUAL, 9100)
        assertEquals(listOf("usb.start"), calls)
    }

    private fun waitUntil(timeoutMs: Long, condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (condition()) return
            Thread.sleep(20)
        }
    }
}
