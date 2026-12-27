package com.abyss.plugin.appbuilder.pipeline

import java.util.Locale

/**
 * 极简严格 JSON（纯 JVM 模块不引第三方依赖）：只实现流水线文件需要的子集，
 * 语法按 RFC 8259 —— 不接受注释、尾随逗号、单引号、NaN；超出 [MAX_DEPTH] /
 * [MAX_TEXT_BYTES] 直接拒绝（用户工程里的文件按不可信输入对待）。
 */
sealed interface JsonValue {
    data object Null : JsonValue
    data class Bool(val value: Boolean) : JsonValue
    data class Num(val raw: String) : JsonValue
    data class Str(val value: String) : JsonValue
    data class Arr(val items: List<JsonValue>) : JsonValue
    data class Obj(val members: LinkedHashMap<String, JsonValue>) : JsonValue
}

object MiniJson {

    const val MAX_DEPTH: Int = 32
    const val MAX_TEXT_BYTES: Int = 256 * 1024

    class JsonException(message: String) : Exception(message)

    fun parse(text: String): JsonValue {
        if (text.toByteArray(Charsets.UTF_8).size > MAX_TEXT_BYTES) {
            throw JsonException("JSON 超过 ${MAX_TEXT_BYTES / 1024} KB 上限")
        }
        val parser = Parser(text)
        val value = parser.value(0)
        parser.skipWhitespace()
        if (!parser.atEnd()) throw JsonException("第 ${parser.line()} 行：JSON 结尾之后还有内容")
        return value
    }

    /** 紧凑写法（一行）。 */
    fun write(value: JsonValue): String = buildString { writeTo(value, this, null, 0) }

    /** 缩进写法（便于人读与导出）。 */
    fun writePretty(value: JsonValue): String = buildString { writeTo(value, this, "  ", 0) }

    private fun writeTo(value: JsonValue, out: StringBuilder, indent: String?, depth: Int) {
        val pad = indent?.let { "\n" + it.repeat(depth) }
        val padInner = indent?.let { "\n" + it.repeat(depth + 1) }
        when (value) {
            JsonValue.Null -> out.append("null")
            is JsonValue.Bool -> out.append(value.value.toString())
            is JsonValue.Num -> out.append(value.raw)
            is JsonValue.Str -> writeString(value.value, out)
            is JsonValue.Arr -> {
                if (value.items.isEmpty()) {
                    out.append("[]")
                    return
                }
                out.append('[')
                value.items.forEachIndexed { index, item ->
                    if (index > 0) out.append(',')
                    padInner?.let { out.append(it) }
                    writeTo(item, out, indent, depth + 1)
                }
                pad?.let { out.append(it) }
                out.append(']')
            }
            is JsonValue.Obj -> {
                if (value.members.isEmpty()) {
                    out.append("{}")
                    return
                }
                out.append('{')
                var index = 0
                for ((key, member) in value.members) {
                    if (index++ > 0) out.append(',')
                    padInner?.let { out.append(it) }
                    writeString(key, out)
                    out.append(':')
                    if (indent != null) out.append(' ')
                    writeTo(member, out, indent, depth + 1)
                }
                pad?.let { out.append(it) }
                out.append('}')
            }
        }
    }

    private fun writeString(text: String, out: StringBuilder) {
        out.append('"')
        for (ch in text) {
            when (ch) {
                '"' -> out.append("\\\"")
                '\\' -> out.append("\\\\")
                '\n' -> out.append("\\n")
                '\r' -> out.append("\\r")
                '\t' -> out.append("\\t")
                '\b' -> out.append("\\b")
                '\u000C' -> out.append("\\f")
                else -> if (ch < ' ') {
                    out.append("\\u").append(String.format(Locale.ROOT, "%04x", ch.code))
                } else {
                    out.append(ch)
                }
            }
        }
        out.append('"')
    }

    private class Parser(private val text: String) {
        private var pos = 0

        fun atEnd(): Boolean = pos >= text.length

        fun line(): Int = text.substring(0, pos.coerceAtMost(text.length)).count { it == '\n' } + 1

        fun skipWhitespace() {
            while (pos < text.length && text[pos].let { it == ' ' || it == '\t' || it == '\n' || it == '\r' }) pos++
        }

        private fun fail(message: String): Nothing = throw JsonException("第 ${line()} 行：$message")

        private fun expect(literal: String) {
            if (pos + literal.length > text.length || text.substring(pos, pos + literal.length) != literal) {
                fail("期望 $literal")
            }
            pos += literal.length
        }

        fun value(depth: Int): JsonValue {
            if (depth > MAX_DEPTH) fail("嵌套层级超过 $MAX_DEPTH")
            skipWhitespace()
            if (atEnd()) fail("内容不完整")
            return when (text[pos]) {
                '{' -> obj(depth)
                '[' -> arr(depth)
                '"' -> JsonValue.Str(string())
                't' -> {
                    expect("true"); JsonValue.Bool(true)
                }
                'f' -> {
                    expect("false"); JsonValue.Bool(false)
                }
                'n' -> {
                    expect("null"); JsonValue.Null
                }
                else -> number()
            }
        }

        private fun obj(depth: Int): JsonValue {
            pos++ // {
            val members = LinkedHashMap<String, JsonValue>()
            skipWhitespace()
            if (!atEnd() && text[pos] == '}') {
                pos++
                return JsonValue.Obj(members)
            }
            while (true) {
                skipWhitespace()
                if (atEnd() || text[pos] != '"') fail("对象的键必须是双引号字符串")
                val key = string()
                skipWhitespace()
                if (atEnd() || text[pos] != ':') fail("键之后应为冒号")
                pos++
                val member = value(depth + 1)
                if (members.containsKey(key)) fail("重复的键 \"$key\"")
                members[key] = member
                skipWhitespace()
                if (atEnd()) fail("对象缺少右花括号")
                when (text[pos]) {
                    ',' -> pos++
                    '}' -> {
                        pos++
                        return JsonValue.Obj(members)
                    }
                    else -> fail("对象成员之间应为逗号")
                }
            }
        }

        private fun arr(depth: Int): JsonValue {
            pos++ // [
            val items = ArrayList<JsonValue>()
            skipWhitespace()
            if (!atEnd() && text[pos] == ']') {
                pos++
                return JsonValue.Arr(items)
            }
            while (true) {
                items += value(depth + 1)
                skipWhitespace()
                if (atEnd()) fail("数组缺少右方括号")
                when (text[pos]) {
                    ',' -> pos++
                    ']' -> {
                        pos++
                        return JsonValue.Arr(items)
                    }
                    else -> fail("数组元素之间应为逗号")
                }
            }
        }

        private fun string(): String {
            pos++ // opening quote
            val out = StringBuilder()
            while (true) {
                if (atEnd()) fail("字符串缺少结束引号")
                val ch = text[pos]
                when {
                    ch == '"' -> {
                        pos++
                        return out.toString()
                    }
                    ch == '\\' -> {
                        pos++
                        if (atEnd()) fail("转义不完整")
                        val esc = text[pos]
                        pos++
                        when (esc) {
                            '"' -> out.append('"')
                            '\\' -> out.append('\\')
                            '/' -> out.append('/')
                            'b' -> out.append('\b')
                            'f' -> out.append('\u000C')
                            'n' -> out.append('\n')
                            'r' -> out.append('\r')
                            't' -> out.append('\t')
                            'u' -> {
                                if (pos + 4 > text.length) fail("\\u 转义不完整")
                                val hex = text.substring(pos, pos + 4)
                                val code = hex.toIntOrNull(16) ?: fail("\\u 转义不是 4 位十六进制")
                                pos += 4
                                out.append(code.toChar())
                            }
                            else -> fail("非法转义 \\$esc")
                        }
                    }
                    ch < ' ' -> fail("字符串里有未转义的控制字符")
                    else -> {
                        out.append(ch)
                        pos++
                    }
                }
            }
        }

        private fun number(): JsonValue {
            val start = pos
            if (!atEnd() && text[pos] == '-') pos++
            if (atEnd() || text[pos] !in '0'..'9') fail("不是合法的 JSON 值")
            while (!atEnd() && text[pos] in '0'..'9') pos++
            if (!atEnd() && text[pos] == '.') {
                pos++
                if (atEnd() || text[pos] !in '0'..'9') fail("小数点后缺少数字")
                while (!atEnd() && text[pos] in '0'..'9') pos++
            }
            if (!atEnd() && (text[pos] == 'e' || text[pos] == 'E')) {
                pos++
                if (!atEnd() && (text[pos] == '+' || text[pos] == '-')) pos++
                if (atEnd() || text[pos] !in '0'..'9') fail("指数部分缺少数字")
                while (!atEnd() && text[pos] in '0'..'9') pos++
            }
            return JsonValue.Num(text.substring(start, pos))
        }
    }
}

/** JSON 取值的便捷读取（类型不符返回空，由调用方决定是否报错）。 */
fun JsonValue?.asString(): String? = (this as? JsonValue.Str)?.value

fun JsonValue?.asBool(): Boolean? = (this as? JsonValue.Bool)?.value

fun JsonValue?.asInt(): Int? {
    val raw = (this as? JsonValue.Num)?.raw ?: return null
    return if (raw.contains('.') || raw.contains('e') || raw.contains('E')) null else raw.toIntOrNull()
}

fun JsonValue?.asStringList(): List<String>? {
    val items = (this as? JsonValue.Arr)?.items ?: return null
    return items.map { (it as? JsonValue.Str)?.value ?: return null }
}

fun JsonValue?.asObject(): LinkedHashMap<String, JsonValue>? = (this as? JsonValue.Obj)?.members
