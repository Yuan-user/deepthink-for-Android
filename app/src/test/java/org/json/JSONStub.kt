/*
 * Android 真机上 org.json 是系统类库；JVM 单元测试里没有它，
 * 这里提供一个够用的小实现（只覆盖 Core.kt 用到的 API），
 * 让持久化测试也能在命令行里跑。
 */
package org.json

class JSONException(message: String) : RuntimeException(message)

private object JsonNull {
    override fun toString() = "null"
}

class JSONObject {
    private val map = LinkedHashMap<String, Any?>()
    private var raw: String? = null

    constructor()
    /** 记录是否是「解析得到的」——空对象也有可能是合法的会话文件。 */
    private var parsed = true

    constructor(source: String) {
        parsed = false
        map.putAll(parseInto(source))
        parsed = true
    }

    private fun parseInto(source: String): Map<String, Any?> {
        val value = JsonParser(source).parseValue()
        if (value !is JsonObjectMap) throw JSONException("Not an object")
        return value.toJsonFields()
    }

    private fun ensureParsed() {
        // map 本身就是解析结果，不需要再解析
    }

    fun keys(): MutableIterator<String> = map.keys.toMutableList().iterator()

    fun has(key: String): Boolean {
        ensureParsed()
        return map.containsKey(key)
    }

    fun isNull(key: String): Boolean {
        ensureParsed()
        return map[key] == null
    }

    fun put(key: String, value: Any?): JSONObject {
        ensureParsed()
        map[key] = value
        return this
    }

    fun put(key: String, value: Boolean): JSONObject = putGeneric(key, value)
    fun put(key: String, value: Int): JSONObject = putGeneric(key, value)
    fun put(key: String, value: Long): JSONObject = putGeneric(key, value)
    fun put(key: String, value: Double): JSONObject = putGeneric(key, value)
    fun put(key: String, value: JSONObject): JSONObject = putGeneric(key, value)
    fun put(key: String, value: JSONArray): JSONObject = putGeneric(key, value)

    private fun putGeneric(key: String, value: Any?): JSONObject {
        ensureParsed()
        map[key] = value
        return this
    }

    fun putOpt(key: String, value: Any?): JSONObject = put(key, value)

    fun optString(key: String, fallback: String = ""): String {
        ensureParsed()
        val v = map[key] ?: return fallback
        return if (v == JSONObject.NULL) fallback else v.toString()
    }

    fun getString(key: String): String = optString(key)

    fun optDouble(key: String, fallback: Double = Double.NaN): Double {
        ensureParsed()
        val v = map[key] ?: return fallback
        return when (v) {
            is Number -> v.toDouble()
            is String -> v.toDoubleOrNull() ?: fallback
            else -> fallback
        }
    }

    fun getDouble(key: String): Double = optDouble(key, Double.NaN)

    fun optDouble(key: String): Double = optDouble(key, Double.NaN)

    fun optLong(key: String, fallback: Long = 0L): Long {
        ensureParsed()
        return when (val v = map[key]) {
            is Number -> v.toLong()
            is String -> v.toLongOrNull() ?: fallback
            else -> fallback
        }
    }

    fun getLong(key: String): Long = optLong(key)

    fun optInt(key: String, fallback: Int = 0): Int {
        ensureParsed()
        return when (val v = map[key]) {
            is Number -> v.toInt()
            is String -> v.toIntOrNull() ?: fallback
            else -> fallback
        }
    }

    fun getInt(key: String): Int = optInt(key)

    fun optJSONObject(key: String): JSONObject? {
        ensureParsed()
        return when (val v = map[key]) {
            is JSONObject -> v
            is JsonObjectMap -> JSONObject().fromFields(v.toJsonFields())
            is Map<*, *> -> JSONObject().fromFields(v as Map<String, Any?>)
            else -> null
        }
    }

    internal fun fromFields(fields: Map<String, Any?>): JSONObject {
        map.putAll(fields)
        return this
    }

    fun getJSONObject(key: String): JSONObject = optJSONObject(key) ?: JSONObject()

    fun optJSONArray(key: String): JSONArray? {
        ensureParsed()
        return when (val v = map[key]) {
            is JSONArray -> v
            is JsonArrayList -> v.toJsonArray()
            is List<*> -> JSONArray().apply { putAll(v) }
            else -> null
        }
    }

    fun getJSONArray(key: String): JSONArray = optJSONArray(key) ?: JSONArray()

    fun optBoolean(key: String, fallback: Boolean = false): Boolean {
        ensureParsed()
        return map[key] as? Boolean ?: fallback
    }

    fun toString(indent: Int): String {
        ensureParsed()
        val sb = StringBuilder()
        writeObject(this, sb, indent, 0)
        return sb.toString()
    }

    override fun toString(): String = toString(0)

    companion object {
        @JvmField
        val NULL: Any = JsonNull

        private fun writeObject(value: JSONObject, sb: StringBuilder, indent: Int, depth: Int) {
            sb.append('{')
            val entries = value.map.entries.toList()
            entries.forEachIndexed { index, (key, item) ->
                if (index > 0) sb.append(',')
                newline(sb, indent, depth + 1)
                writeString(key, sb)
                sb.append(':')
                if (indent > 0) sb.append(' ')
                writeValue(item, sb, indent, depth + 1)
            }
            if (entries.isNotEmpty()) newline(sb, indent, depth)
            sb.append('}')
        }

        @Suppress("UNCHECKED_CAST")
        fun writeValue(value: Any?, sb: StringBuilder, indent: Int, depth: Int) {
            when (value) {
                null, NULL -> sb.append("null")
                is JSONObject -> writeObject(value, sb, indent, depth)
                is JSONArray -> {
                    sb.append('[')
                    val items = value.toList()
                    items.forEachIndexed { index, item ->
                        if (index > 0) sb.append(',')
                        newline(sb, indent, depth + 1)
                        writeValue(item, sb, indent, depth + 1)
                    }
                    if (items.isNotEmpty()) newline(sb, indent, depth)
                    sb.append(']')
                }
                is Boolean -> sb.append(value.toString())
                is Number -> sb.append(value.toString())
                else -> writeString(value.toString(), sb)
            }
        }

        private fun newline(sb: StringBuilder, indent: Int, depth: Int) {
            if (indent <= 0) return
            sb.append('\n')
            repeat(indent * depth) { sb.append(' ') }
        }

        private fun writeString(value: String, sb: StringBuilder) {
            sb.append('"')
            for (ch in value) {
                when (ch) {
                    '"' -> sb.append("\\\"")
                    '\\' -> sb.append("\\\\")
                    '\n' -> sb.append("\\n")
                    '\r' -> sb.append("\\r")
                    '\t' -> sb.append("\\t")
                    else -> if (ch < ' ') sb.append(String.format("\\u%04x", ch.code)) else sb.append(ch)
                }
            }
            sb.append('"')
        }
    }
}

class JSONArray {
    private val list = ArrayList<Any?>()

    fun length(): Int = list.size

    fun put(value: Any?): JSONArray {
        list.add(value)
        return this
    }

    fun put(value: Boolean): JSONArray = putGeneric(value)
    fun put(value: Double): JSONArray = putGeneric(value)
    fun put(value: Long): JSONArray = putGeneric(value)
    fun put(value: JSONObject): JSONArray = putGeneric(value)

    private fun putGeneric(value: Any?): JSONArray {
        list.add(value)
        return this
    }

    fun putAll(values: Collection<Any?>) {
        list.addAll(values)
    }

    fun toList(): List<Any?> = list.toList()

    fun optJSONObject(index: Int): JSONObject? = when (val v = list.getOrNull(index)) {
        is JSONObject -> v
        is JsonObjectMap -> JSONObject().fromFields(v.toJsonFields())
        is Map<*, *> -> JSONObject().fromFields(v as Map<String, Any?>)
        else -> null
    }

    fun getJSONObject(index: Int): JSONObject = optJSONObject(index) ?: JSONObject()

    fun optString(index: Int, fallback: String = ""): String =
        (list.getOrNull(index) as? String) ?: fallback

    fun getString(index: Int): String = optString(index)

    override fun toString(): String = StringBuilder().also {
        JSONObject.writeValue(this, it, 0, 0)
    }.toString()
}

internal class JsonObjectMap : LinkedHashMap<String, Any?>() {
    fun toJsonFields(): LinkedHashMap<String, Any?> = LinkedHashMap(this)
}

internal class JsonArrayList : ArrayList<Any?>() {
    fun toJsonArray(): JSONArray = JSONArray().apply { putAll(this@JsonArrayList) }
}

/** 极简 JSON 解析器（够解析自己写出来的文件就行）。 */
private class JsonParser(private val text: String) {
    private var pos = 0

    fun parseValue(): Any? {
        skipWs()
        if (pos >= text.length) throw JSONException("Unexpected end")
        return when (val c = text[pos]) {
            '{' -> parseObject()
            '[' -> parseArray()
            '"' -> parseString()
            't' -> expect("true", true)
            'f' -> expect("false", false)
            'n' -> expect("null", JSONObject.NULL)
            else -> if (c == '-' || c.isDigit()) parseNumber() else throw JSONException("Unexpected $c")
        }
    }

    private fun parseObject(): JsonObjectMap {
        val map = JsonObjectMap()
        pos++ // {
        skipWs()
        if (peek() == '}') { pos++; return map }
        while (true) {
            skipWs()
            val key = parseString()
            skipWs()
            if (peek() != ':') throw JSONException("Expected :")
            pos++
            map[key] = parseValue()
            skipWs()
            when (peek()) {
                ',' -> pos++
                '}' -> { pos++; return map }
                else -> throw JSONException("Expected , or }")
            }
        }
    }

    private fun parseArray(): JsonArrayList {
        val list = JsonArrayList()
        pos++ // [
        skipWs()
        if (peek() == ']') { pos++; return list }
        while (true) {
            list.add(parseValue())
            skipWs()
            when (peek()) {
                ',' -> pos++
                ']' -> { pos++; return list }
                else -> throw JSONException("Expected , or ]")
            }
        }
    }

    private fun parseString(): String {
        if (peek() != '"') throw JSONException("Expected string")
        pos++
        val sb = StringBuilder()
        while (true) {
            if (pos >= text.length) throw JSONException("Unterminated string")
            when (val c = text[pos++]) {
                '"' -> return sb.toString()
                '\\' -> {
                    val e = text[pos++]
                    when (e) {
                        '"' -> sb.append('"')
                        '\\' -> sb.append('\\')
                        '/' -> sb.append('/')
                        'b' -> sb.append('\b')
                        'f' -> sb.append('\u000C')
                        'n' -> sb.append('\n')
                        'r' -> sb.append('\r')
                        't' -> sb.append('\t')
                        'u' -> {
                            sb.append(text.substring(pos, pos + 4).toInt(16).toChar())
                            pos += 4
                        }
                        else -> throw JSONException("Bad escape $e")
                    }
                }
                else -> sb.append(c)
            }
        }
    }

    private fun parseNumber(): Number {
        val start = pos
        while (pos < text.length && (text[pos].isDigit() || text[pos] in "-+.eE")) pos++
        val raw = text.substring(start, pos)
        return raw.toDoubleOrNull()?.let { if (raw.contains('.') || raw.contains('e') || raw.contains('E')) it else it.toLong() }
            ?: throw JSONException("Bad number $raw")
    }

    private fun expect(word: String, value: Any?): Any? {
        if (!text.startsWith(word, pos)) throw JSONException("Expected $word")
        pos += word.length
        return value
    }

    private fun peek(): Char? = if (pos < text.length) text[pos] else null

    private fun skipWs() {
        while (pos < text.length && text[pos].isWhitespace()) pos++
    }
}
