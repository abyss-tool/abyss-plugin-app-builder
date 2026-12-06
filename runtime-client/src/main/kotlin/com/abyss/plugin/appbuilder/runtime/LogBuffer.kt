package com.abyss.plugin.appbuilder.runtime

import java.nio.ByteBuffer
import java.nio.CharBuffer
import java.nio.charset.CharsetDecoder
import java.nio.charset.CodingErrorAction
import java.util.ArrayDeque

/**
 * 构建日志环形缓冲（纯 JVM，线程安全）。
 *
 * exec 的输出经输出回调分块到达（ Binder 线程），全量输出不跨进程回传，本缓冲负责：
 *  - 跨块拼接被切断的 UTF-8 多字节序列（不完整的尾字节留到下一块）；
 *  - 按行切分（未结束的半行留到换行到达；阶段结束时 [flush] 落成完整行）；
 *  - 去除终端转义序列；超过容量时丢弃最旧的行并如实计数（不静默丢失）。
 */
class LogBuffer(initialCapacity: Int = DEFAULT_CAPACITY) {

    enum class Stream { STDOUT, STDERR, SYSTEM }

    /** 日志筛选（界面 FilterChip 的数据源）。 */
    enum class Filter(val label: String) {
        ALL("全部"), OUTPUT("标准输出"), ERRORS("错误输出"), SYSTEM("系统事件");

        fun accepts(stream: Stream): Boolean = when (this) {
            ALL -> true
            OUTPUT -> stream == Stream.STDOUT
            ERRORS -> stream == Stream.STDERR
            SYSTEM -> stream == Stream.SYSTEM
        }
    }

    data class Line(
        val seq: Long,
        val epochMs: Long,
        val stage: String,
        val stream: Stream,
        val text: String,
    )

    /** 计数摘要（角标 / 「已丢弃 N 行」提示的数据源）。 */
    data class Summary(
        val total: Int,
        val errors: Int,
        val dropped: Long,
        val droppedErrors: Int,
    )

    /** 每批写入后的回调（参数：本批新增的错误行数）；在锁外调用。 */
    @Volatile
    var listener: ((newErrorLines: Int) -> Unit)? = null

    @Volatile
    var capacity: Int = initialCapacity.coerceIn(MIN_CAPACITY, MAX_CAPACITY)
        private set

    private val lock = Any()
    private val lines = ArrayDeque<Line>()
    private val pendingBytes = HashMap<Stream, ByteArray>()
    private val partialLines = HashMap<Stream, StringBuilder>()
    private val decoders = HashMap<Stream, CharsetDecoder>()
    private var nextSeq = 1L
    private var errorCount = 0
    private var dropped = 0L
    private var droppedErrors = 0

    /** 追加一块输出字节（对应输出回调的 chunk / isError）。 */
    fun onChunk(chunk: ByteArray, isError: Boolean, stage: String, epochMs: Long) {
        val stream = if (isError) Stream.STDERR else Stream.STDOUT
        val errors = synchronized(lock) {
            val text = decode(stream, chunk, endOfInput = false)
            if (text.isEmpty()) 0 else absorb(stream, text, stage, epochMs)
        }
        notifyWritten(errors)
    }

    /** 追加一行构建器自身的说明（阶段开始 / 失败原因 / 授权续期等）。 */
    fun appendSystem(stage: String, text: String, epochMs: Long) {
        val errors = synchronized(lock) { absorb(Stream.SYSTEM, text + "\n", stage, epochMs) }
        notifyWritten(errors)
    }

    /** 阶段结束：把残留的尾字节与半行落成完整行。 */
    fun flush(stage: String, epochMs: Long) {
        val errors = synchronized(lock) {
            var added = 0
            for (stream in listOf(Stream.STDOUT, Stream.STDERR)) {
                val rest = pendingBytes.remove(stream)
                if (rest != null && rest.isNotEmpty()) {
                    added += absorb(stream, decode(stream, rest, endOfInput = true), stage, epochMs)
                }
                val partial = partialLines.remove(stream)
                if (partial != null && partial.isNotEmpty()) added += emitLine(stream, partial.toString(), stage, epochMs)
            }
            added
        }
        notifyWritten(errors)
    }

    fun snapshot(filter: Filter = Filter.ALL, stage: String? = null): List<Line> = synchronized(lock) {
        val result = ArrayList<Line>(lines.size)
        for (line in lines) {
            if (filter.accepts(line.stream) && (stage == null || line.stage == stage)) result.add(line)
        }
        result
    }

    /** 出现过的阶段标签（按首次出现排序；日志页阶段筛选的数据源）。 */
    fun stages(): List<String> = synchronized(lock) {
        val seen = LinkedHashSet<String>()
        for (line in lines) seen.add(line.stage)
        ArrayList(seen)
    }

    fun summary(): Summary = synchronized(lock) {
        Summary(lines.size, errorCount, dropped, droppedErrors)
    }

    fun clear() = synchronized(lock) {
        lines.clear()
        pendingBytes.clear()
        partialLines.clear()
        errorCount = 0
        dropped = 0
        droppedErrors = 0
    }

    fun setCapacity(newCapacity: Int) = synchronized(lock) {
        capacity = newCapacity.coerceIn(MIN_CAPACITY, MAX_CAPACITY)
        trim()
    }

    // ── 内部：必须在持有 lock 时调用 ─────────────────────────────────────

    /** 把一段已解码文本并入行缓冲，返回新增的错误行数。 */
    private fun absorb(stream: Stream, text: String, stage: String, epochMs: Long): Int {
        val buffer = partialLines.getOrPut(stream) { StringBuilder() }
        var added = 0
        var start = 0
        while (start < text.length) {
            val newline = text.indexOf('\n', start)
            if (newline < 0) break
            buffer.append(text, start, newline)
            added += emitLine(stream, buffer.toString(), stage, epochMs)
            buffer.setLength(0)
            start = newline + 1
        }
        if (start < text.length) buffer.append(text, start, text.length)
        return added
    }

    /** 落成一行（去转义序列、去首尾空白、跳过空行）；返回 1 表示错误行。 */
    private fun emitLine(stream: Stream, raw: String, stage: String, epochMs: Long): Int {
        val text = ANSI_ESCAPE.replace(raw, "").trim()
        if (text.isEmpty()) return 0
        lines.addLast(Line(nextSeq, epochMs, stage, stream, text))
        nextSeq++
        var addedErrors = 0
        if (stream == Stream.STDERR) {
            errorCount++
            addedErrors = 1
        }
        trim()
        return addedErrors
    }

    private fun trim() {
        while (lines.size > capacity) {
            val removed = lines.pollFirst() ?: return
            dropped++
            if (removed.stream == Stream.STDERR) {
                errorCount--
                droppedErrors++
            }
        }
    }

    /**
     * UTF-8 解码：`endOfInput=false` 时遇到不完整的尾序列不消费（留给下一块）；
     * 非法字节以替换字符呈现，不抛异常（日志不应因编码问题中断构建）。
     */
    private fun decode(stream: Stream, chunk: ByteArray, endOfInput: Boolean): String {
        val head = pendingBytes.remove(stream)
        val data = if (head == null || head.isEmpty()) chunk else head + chunk
        val decoder = decoders.getOrPut(stream) {
            Charsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPLACE)
                .onUnmappableCharacter(CodingErrorAction.REPLACE)
        }
        val input = ByteBuffer.wrap(data)
        val output = CharBuffer.allocate(data.size + 16)
        val out = StringBuilder()
        while (true) {
            output.clear()
            val result = decoder.decode(input, output, endOfInput)
            output.flip()
            out.append(output)
            if (!result.isOverflow) break
        }
        pendingBytes[stream] = if (!endOfInput && input.hasRemaining()) {
            data.copyOfRange(data.size - input.remaining(), data.size)
        } else {
            EMPTY_BYTES
        }
        return out.toString()
    }

    private fun notifyWritten(newErrorLines: Int) {
        listener?.invoke(newErrorLines)
    }

    companion object {
        const val DEFAULT_CAPACITY: Int = 2000
        const val MIN_CAPACITY: Int = 200
        const val MAX_CAPACITY: Int = 8000

        private val EMPTY_BYTES = ByteArray(0)

        /** 终端控制序列（颜色 / 光标），日志页不需要。 */
        private val ANSI_ESCAPE = Regex("\u001B\\[[0-9;?]*[ -/]*[@-~]")
    }
}
