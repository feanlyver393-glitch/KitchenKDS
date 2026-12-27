package com.kitchenkds.data.parser

import com.kitchenkds.core.log.RingLog
import com.kitchenkds.domain.model.OrderKind

data class RawFrame(
    val kind: OrderKind,
    val lines: List<String>,
    val receivedAtMillis: Long,
    /**
     * 【V5.8.2】是否为"同帧粘包被拆出的重复追加子段"：
     * 仅当单次 flush 实际拆出 >= 2 个子帧时，后续被标成重复追加（REPRINT）的子段才为 true；
     * 普通独立接收的 TCP / USB 单帧恒为 false。
     */
    val fromGluedSplit: Boolean = false
) {
    fun text(): String = lines.joinToString("\n")
}

/**
 * 订单封包器。打印机是连续字节流，没有明确结束符，所以用双保险：
 *   ① 标记切分：遇到 [주문서] / [재주문서] 收掉上一帧，开启新帧
 *   ② 空闲封包：串口静默超过 IDLE_FLUSH_MS 且当前帧有内容 → 强制封包
 *      （单张单子尾部没有下一张时只能靠②）
 *
 * V5.8 新增（防粘包 / 防脏表头）：
 *   ③ 分隔表头 "주문 구분" / "주문구분" 一律作为切片边界，自身不进缓冲；
 *   ④ 帧中段再次出现 "[] 桌号" 行 → 粘包，在桌号行前切成独立小票；
 *   ⑤ 拆出的子段若全部是 "N 추가" 且与同桌上一段菜品完全相同 → 标成 REPRINT，
 *      交给 Ingest 的幂等去重护栏处理（不叠加份数）；
 *   ⑥ flushNow()：TCP 客户端 EOF 时立即切出未满帧。
 */
class FrameSplitter {

    companion object {
        private const val TAG = "Frame"
        const val IDLE_FLUSH_MS = 2500L
        private const val MAX_LINES_PER_FRAME = 300
        private val markerRegex =
            Regex("\\[\\s*(재\\s*주\\s*문\\s*서|주\\s*문\\s*서)\\s*\\]|^\\s*(재\\s*주\\s*문\\s*서|주\\s*문\\s*서)\\s*$")

        /** 【V5.5】Easy POS 移桌帧头： "! [테이블이동]" */
        private val tableMoveHeader = Regex("테\\s*이\\s*블\\s*이\\s*동")

        /** 移桌帧里紧随其后的两行： "-3" / "- 7" */
        private val signedTableLine = Regex("^\\s*-\\s*(\\d{1,3})\\s*$")

        /** 【V5.8】分隔表头（去空格后的紧凑形式） */
        private const val SEPARATOR_COMPACT = "주문구분"

        /** 【V5.8】[] 桌号 行： "[] 8" / "[13]" / "[]: 13" */
        private val deskLineRegex =
            Regex("^\\s*(?:\\[\\s*[A-Za-z]?\\d{1,3}\\s*\\]|\\[\\s*\\]\\s*[:：\\-]?\\s*[A-Za-z]?\\d{1,3})\\s*$")

        /** 行尾追加标记（带空格 "1 추가" 与紧凑 "1추가" 都算） */
        private val appendTail = Regex("추\\s*가\\s*$")
        private val spaceRun = Regex("\\s+")
    }

    private val buffer = ArrayList<String>()
    private var kind = OrderKind.UNKNOWN
    private var lastActivity = System.currentTimeMillis()

    // 【V5.8】上一段小票的菜品签名（用于识别粘包里重复的追加小票）
    private var lastTable: String? = null
    private var lastSignature: List<String> = emptyList()
    private var lastAllAppend: Boolean = false

    // 【V5.8.2】上一次 flush 把粘包拆成多个子帧后，缓冲里残留的"尾巴"也属于同一次粘包拆分
    private var pendingGluedTail: Boolean = false

    val pendingLines: Int get() = buffer.size
    val currentKind: OrderKind get() = kind

    fun reset() {
        buffer.clear()
        kind = OrderKind.UNKNOWN
        lastActivity = System.currentTimeMillis()
        lastTable = null
        lastSignature = emptyList()
        lastAllAppend = false
        pendingGluedTail = false
    }

    fun touch() {
        lastActivity = System.currentTimeMillis()
    }

    /** 喂入若干行，返回本轮被标记切分出来的所有完整帧 */
    fun feedLines(lines: List<String>, nowMillis: Long): List<RawFrame> {
        if (lines.isEmpty()) return emptyList()
        val frames = ArrayList<RawFrame>(2)
        // 与 frames 一一对应：该子帧是否为"重复追加段"（供粘包拆分后打 fromGluedSplit 标记）
        val dupFlags = ArrayList<Boolean>(2)
        for (line in lines) {
            lastActivity = nowMillis

            // ⓪ 【V5.8】"주문 구분" / "주문구분"：粘包分隔表头，切开上一段并丢弃本行
            if (isSeparatorLine(line)) {
                emit(frames, dupFlags)
                continue
            }

            // ① 移桌帧头：优先于普通噪声过滤，否则整帧会被当成"未知小票"
            if (tableMoveHeader.containsMatchIn(line)) {
                emit(frames, dupFlags)
                kind = OrderKind.TABLE_MOVE
                buffer.add(line.trim())
                continue
            }

            // ② 移桌帧里的 "-3" / "-7" 不能进噪声过滤器（"-12" 会被当成纯数字行丢掉）
            if (kind == OrderKind.TABLE_MOVE &&
                buffer.size in 1..2 &&
                signedTableLine.matches(line)
            ) {
                buffer.add(line.trim())
                continue
            }

            if (markerRegex.containsMatchIn(line)) {
                emit(frames, dupFlags)
                kind = detectKind(line)
                continue
            }

            // ③ 【V5.8】帧中段再次出现 [] 桌号 行 → 粘包，切成独立小票
            if (isDeskTableLine(line) && buffer.isNotEmpty()) {
                emit(frames, dupFlags)
            }

            if (NoiseLineFilter.isNoise(line)) continue
            if (buffer.size >= MAX_LINES_PER_FRAME) continue
            buffer.add(line)
        }

        // 【V5.8.2】仅当本次 flush 实际拆出 >= 2 个子帧时，后续"重复追加段"才标记为同帧粘包拆出；
        // 普通独立接收的单帧保持 fromGluedSplit = false。缓冲里残留的尾巴同属这次粘包拆分。
        if (frames.size >= 2) {
            for (i in 1 until frames.size) {
                if (dupFlags.getOrElse(i) { false }) {
                    frames[i] = frames[i].copy(fromGluedSplit = true)
                }
            }
            if (buffer.isNotEmpty()) pendingGluedTail = true
        }
        return frames
    }

    /** 空闲超时检查：由上层在串口静默时调用 */
    fun maybeFlushIdle(nowMillis: Long): RawFrame? {
        if (buffer.isEmpty()) return null
        if (nowMillis - lastActivity < IDLE_FLUSH_MS) return null
        val frames = ArrayList<RawFrame>(1)
        emit(frames, atMillis = lastActivity)
        return frames.firstOrNull()
    }

    /**
     * 【V5.8】立即切出当前未满帧（TCP 客户端 EOF 时调用），不等空闲超时。
     */
    fun flushNow(nowMillis: Long): RawFrame? {
        if (buffer.isEmpty()) return null
        val frames = ArrayList<RawFrame>(1)
        emit(frames, atMillis = nowMillis)
        return frames.firstOrNull()
    }

    private fun isSeparatorLine(line: String): Boolean {
        val compact = spaceRun.replace(line, "").replace(Regex("[\\[\\]()]"), "")
        return compact.contains(SEPARATOR_COMPACT)
    }

    private fun isDeskTableLine(line: String): Boolean {
        val t = line.trim()
        if (t.isEmpty()) return false
        return deskLineRegex.matches(t) || TableNoExtractor.looksLikeTableLine(t)
    }

    /**
     * 【V5.8】把当前缓冲切成一段小票并返回帧：
     *   - 若本段全是 "N 추가" 且与同桌上一段签名一致 → 标成 REPRINT（交给 Ingest 去重）。
     * 【V5.8.2】dupFlags 与 frames 一一对应记录"是否为重复追加段"；
     *   gluedTail 仅对上一次 flush 留下的粘包尾巴生效（单帧 emit 恒为 false）。
     */
    private fun emit(
        frames: MutableList<RawFrame>,
        dupFlags: MutableList<Boolean>? = null,
        atMillis: Long = System.currentTimeMillis()
    ) {
        if (buffer.isEmpty()) return
        val lines = ArrayList(buffer)
        buffer.clear()
        val frameKind = kind
        kind = OrderKind.UNKNOWN
        // 只有上一次 flush 拆出多个子帧后留下的"尾巴"才继承粘包标记
        val gluedTail = pendingGluedTail
        pendingGluedTail = false

        val table = TableNoExtractor.extract(lines)
        val items = itemLinesOf(lines)
        val allAppend = items.isNotEmpty() && items.all { appendTail.containsMatchIn(it.trim()) }
        val signature = signatureOf(items)

        var finalKind = frameKind
        var duplicateSegment = false
        if (frameKind != OrderKind.TABLE_MOVE &&
            allAppend && signature.isNotEmpty() &&
            lastAllAppend && signature == lastSignature && table == lastTable
        ) {
            finalKind = OrderKind.REPRINT
            duplicateSegment = true
            RingLog.d(TAG, "duplicate segment -> REPRINT table=" + table + " items=" + signature.size)
        }
        lastTable = table
        lastSignature = signature
        lastAllAppend = allAppend

        frames.add(snapshot(finalKind, atMillis, lines, fromGluedSplit = duplicateSegment && gluedTail))
        dupFlags?.add(duplicateSegment)
    }

    private fun itemLinesOf(lines: List<String>): List<String> {
        val out = ArrayList<String>(lines.size)
        for (raw in lines) {
            val t = raw.trim()
            if (t.isEmpty()) continue
            if (tableMoveHeader.containsMatchIn(t)) continue
            if (signedTableLine.matches(t)) continue
            if (isDeskTableLine(t)) continue
            if (NoiseLineFilter.isNoise(t)) continue
            out.add(t)
        }
        return out
    }

    private fun signatureOf(items: List<String>): List<String> =
        items.mapNotNull { line ->
            OrderLineParser.parse(line)?.let { p ->
                spaceRun.replace(p.name, "").uppercase() + "#" + p.quantity
            }
        }.sorted()

    /**
     * 【V4.3】封包出口：把这一帧的原始行逐行打进 RingLog。
     * 【V5.8】帧头日志追加 empty= 标记，方便确认"切出了但没内容"的空帧。
     */
    private fun snapshot(
        frameKind: OrderKind,
        atMillis: Long,
        copy: List<String>,
        fromGluedSplit: Boolean = false
    ): RawFrame {
        val compact = spaceRun.replace(copy.joinToString(""), "")
        val isEmpty = compact.isEmpty() || compact == "주문구분" || compact == "문서]" || compact == "문서"
        RingLog.d(
            TAG,
            "frame flush kind=" + frameKind + " lines=" + copy.size +
                (if (fromGluedSplit) " gluedSplit=true" else "") +
                (if (isEmpty) " empty=true" else "")
        )
        copy.forEachIndexed { index, raw ->
            RingLog.d(TAG, "  #" + (index + 1) + " | " + raw)
        }
        return RawFrame(frameKind, copy, atMillis, fromGluedSplit)
    }

    private fun detectKind(line: String): OrderKind {
        val compact = line.replace(Regex("\\s+"), "")
        return when {
            compact.contains("재주문서") -> OrderKind.REPRINT
            compact.contains("주문서") -> OrderKind.NEW
            else -> OrderKind.UNKNOWN
        }
    }
}
