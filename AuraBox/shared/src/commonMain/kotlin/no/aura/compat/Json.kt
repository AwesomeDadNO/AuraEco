package no.aura.compat

/**
 * The part of org.json (Android's built-in JSON) that the TV app's integrations use, in common Kotlin so the same code
 * runs on Android, desktop and iPad. Semantics follow org.json: `opt*` never throws and returns a default, `get*` throws
 * [JSONException], `put(key, null)` removes the key, numbers parse as Int, Long or Double.
 */
class JSONException(message: String) : RuntimeException(message)

class JSONObject() {
    private val map = LinkedHashMap<String, Any?>()

    constructor(text: String) : this() {
        val v = JSONTokener(text).nextValue()
        if (v !is JSONObject) throw JSONException("Expected a JSON object")
        map.putAll(v.map)
    }

    constructor(source: Map<*, *>) : this() {
        source.forEach { (k, v) -> if (k != null && v != null) map[k.toString()] = wrap(v) }
    }

    fun length() = map.size
    fun has(key: String) = map.containsKey(key)
    fun isNull(key: String) = map[key].let { it == null || it === NULL }
    fun keys(): Iterator<String> = map.keys.toList().iterator()
    fun keySet(): Set<String> = map.keys.toSet()
    fun names(): JSONArray? = if (map.isEmpty()) null else JSONArray(map.keys.toList())
    fun remove(key: String): Any? = map.remove(key)

    fun put(key: String, value: Any?): JSONObject {
        if (value == null) map.remove(key) else map[key] = wrap(value)
        return this
    }
    fun put(key: String, value: Boolean) = put(key, value as Any?)
    fun put(key: String, value: Int) = put(key, value as Any?)
    fun put(key: String, value: Long) = put(key, value as Any?)
    fun put(key: String, value: Double) = put(key, value as Any?)

    fun opt(key: String): Any? = map[key]
    fun get(key: String): Any = map[key] ?: throw JSONException("No value for $key")

    fun optString(key: String): String = optString(key, "")
    fun optString(key: String, fallback: String): String = when (val v = map[key]) {
        null, NULL -> fallback
        else -> stringOf(v)
    }
    fun getString(key: String): String = when (val v = map[key]) {
        null, NULL -> throw JSONException("No value for $key")
        else -> stringOf(v)
    }

    fun optInt(key: String): Int = optInt(key, 0)
    fun optInt(key: String, fallback: Int): Int = numberOf(map[key])?.let { if (it is Double) it.toInt() else it.toLong().toInt() } ?: fallback
    fun getInt(key: String): Int = numberOf(get(key))?.toInt() ?: throw JSONException("$key is not a number")
    fun optLong(key: String): Long = optLong(key, 0L)
    fun optLong(key: String, fallback: Long): Long = numberOf(map[key])?.let { if (it is Double) it.toLong() else it.toLong() } ?: fallback
    fun getLong(key: String): Long = numberOf(get(key))?.toLong() ?: throw JSONException("$key is not a number")
    fun optDouble(key: String): Double = optDouble(key, Double.NaN)
    fun optDouble(key: String, fallback: Double): Double = numberOf(map[key])?.toDouble() ?: fallback
    fun getDouble(key: String): Double = numberOf(get(key))?.toDouble() ?: throw JSONException("$key is not a number")

    fun optBoolean(key: String): Boolean = optBoolean(key, false)
    fun optBoolean(key: String, fallback: Boolean): Boolean = booleanOf(map[key]) ?: fallback
    fun getBoolean(key: String): Boolean = booleanOf(get(key)) ?: throw JSONException("$key is not a boolean")

    fun optJSONObject(key: String): JSONObject? = map[key] as? JSONObject
    fun getJSONObject(key: String): JSONObject = map[key] as? JSONObject ?: throw JSONException("$key is not a JSON object")
    fun optJSONArray(key: String): JSONArray? = map[key] as? JSONArray
    fun getJSONArray(key: String): JSONArray = map[key] as? JSONArray ?: throw JSONException("$key is not a JSON array")

    internal fun entries() = map.entries
    override fun toString(): String = StringBuilder().also { JsonWrite.value(it, this) }.toString()
    override fun equals(other: Any?) = other is JSONObject && other.map == map
    override fun hashCode() = map.hashCode()

    companion object {
        /** org.json's explicit null. */
        val NULL: Any = object : Any() {
            override fun toString() = "null"
            override fun equals(other: Any?) = other == null || other === this
            override fun hashCode() = 0
        }
        fun quote(text: String): String = StringBuilder().also { JsonWrite.string(it, text) }.toString()
    }
}

class JSONArray() {
    private val list = ArrayList<Any?>()

    constructor(text: String) : this() {
        val v = JSONTokener(text).nextValue()
        if (v !is JSONArray) throw JSONException("Expected a JSON array")
        list.addAll(v.list)
    }

    constructor(source: Collection<*>) : this() { source.forEach { list.add(wrap(it)) } }

    fun length() = list.size
    fun put(value: Any?): JSONArray { list.add(wrap(value)); return this }
    fun put(value: Boolean) = put(value as Any?)
    fun put(value: Int) = put(value as Any?)
    fun put(value: Long) = put(value as Any?)
    fun put(value: Double) = put(value as Any?)
    fun put(index: Int, value: Any?): JSONArray {
        while (list.size <= index) list.add(JSONObject.NULL)
        list[index] = wrap(value); return this
    }
    fun remove(index: Int): Any? = if (index in list.indices) list.removeAt(index) else null
    fun opt(index: Int): Any? = list.getOrNull(index)
    fun get(index: Int): Any = list.getOrNull(index) ?: throw JSONException("Index $index out of range")
    fun isNull(index: Int) = opt(index).let { it == null || it === JSONObject.NULL }

    fun optString(index: Int): String = optString(index, "")
    fun optString(index: Int, fallback: String): String = when (val v = opt(index)) { null, JSONObject.NULL -> fallback; else -> stringOf(v) }
    fun getString(index: Int): String = when (val v = opt(index)) { null, JSONObject.NULL -> throw JSONException("No value at $index"); else -> stringOf(v) }
    fun optInt(index: Int, fallback: Int = 0): Int = numberOf(opt(index))?.let { if (it is Double) it.toInt() else it.toLong().toInt() } ?: fallback
    fun getInt(index: Int): Int = numberOf(get(index))?.toInt() ?: throw JSONException("Not a number at $index")
    fun optLong(index: Int, fallback: Long = 0L): Long = numberOf(opt(index))?.toLong() ?: fallback
    fun getLong(index: Int): Long = numberOf(get(index))?.toLong() ?: throw JSONException("Not a number at $index")
    fun optDouble(index: Int, fallback: Double = Double.NaN): Double = numberOf(opt(index))?.toDouble() ?: fallback
    fun optBoolean(index: Int, fallback: Boolean = false): Boolean = booleanOf(opt(index)) ?: fallback
    fun optJSONObject(index: Int): JSONObject? = opt(index) as? JSONObject
    fun getJSONObject(index: Int): JSONObject = opt(index) as? JSONObject ?: throw JSONException("Not a JSON object at $index")
    fun optJSONArray(index: Int): JSONArray? = opt(index) as? JSONArray
    fun getJSONArray(index: Int): JSONArray = opt(index) as? JSONArray ?: throw JSONException("Not a JSON array at $index")

    internal fun items(): List<Any?> = list
    override fun toString(): String = StringBuilder().also { JsonWrite.value(it, this) }.toString()
    override fun equals(other: Any?) = other is JSONArray && other.list == list
    override fun hashCode() = list.hashCode()
}

/** Parses JSON text. [nextValue] returns a JSONObject, JSONArray, String, Int/Long/Double, Boolean or [JSONObject.NULL]. */
class JSONTokener(private val text: String) {
    private var pos = 0
    private var depth = 0

    fun nextValue(): Any {
        val v = value()
        skipWhitespace()
        if (pos != text.length) throw JSONException("Unexpected text after JSON at $pos")
        return v
    }

    private fun value(): Any {
        skipWhitespace()
        if (pos >= text.length) throw JSONException("Unexpected end of JSON")
        return when (val c = text[pos]) {
            '{' -> obj()
            '[' -> arr()
            '"' -> string()
            't' -> literal("true", true)
            'f' -> literal("false", false)
            'n' -> literal("null", JSONObject.NULL)
            else -> if (c == '-' || c.isDigit()) number() else throw JSONException("Unexpected character '$c' at $pos")
        }
    }

    private fun obj(): JSONObject {
        if (++depth > 512) throw JSONException("JSON too deep")
        pos++
        val o = JSONObject()
        skipWhitespace()
        if (peek() == '}') { pos++; depth--; return o }
        while (true) {
            skipWhitespace()
            if (peek() != '"') throw JSONException("Expected a key at $pos")
            val key = string()
            skipWhitespace()
            if (peek() != ':') throw JSONException("Expected ':' at $pos")
            pos++
            o.put(key, value())
            skipWhitespace()
            when (peek()) {
                ',' -> pos++
                '}' -> { pos++; depth--; return o }
                else -> throw JSONException("Expected ',' or '}' at $pos")
            }
        }
    }

    private fun arr(): JSONArray {
        if (++depth > 512) throw JSONException("JSON too deep")
        pos++
        val a = JSONArray()
        skipWhitespace()
        if (peek() == ']') { pos++; depth--; return a }
        while (true) {
            a.put(value())
            skipWhitespace()
            when (peek()) {
                ',' -> pos++
                ']' -> { pos++; depth--; return a }
                else -> throw JSONException("Expected ',' or ']' at $pos")
            }
        }
    }

    private fun string(): String {
        pos++ // opening quote
        val sb = StringBuilder()
        while (true) {
            if (pos >= text.length) throw JSONException("Unterminated string")
            val c = text[pos++]
            when {
                c == '"' -> return sb.toString()
                c == '\\' -> {
                    if (pos >= text.length) throw JSONException("Unterminated escape")
                    when (val e = text[pos++]) {
                        '"' -> sb.append('"'); '\\' -> sb.append('\\'); '/' -> sb.append('/')
                        'b' -> sb.append('\b'); 'f' -> sb.append('\u000C'); 'n' -> sb.append('\n')
                        'r' -> sb.append('\r'); 't' -> sb.append('\t')
                        'u' -> {
                            if (pos + 4 > text.length) throw JSONException("Bad unicode escape")
                            val code = text.substring(pos, pos + 4).toIntOrNull(16) ?: throw JSONException("Bad unicode escape")
                            sb.append(code.toChar()); pos += 4
                        }
                        else -> throw JSONException("Bad escape '\\$e'")
                    }
                }
                else -> sb.append(c)
            }
        }
    }

    private fun number(): Any {
        val start = pos
        if (peek() == '-') pos++
        while (pos < text.length && (text[pos].isDigit() || text[pos] in ".eE+-")) pos++
        val s = text.substring(start, pos)
        if (s.none { it == '.' || it == 'e' || it == 'E' }) {
            s.toLongOrNull()?.let { return if (it in Int.MIN_VALUE..Int.MAX_VALUE) it.toInt() else it }
        }
        return s.toDoubleOrNull() ?: throw JSONException("Bad number '$s'")
    }

    private fun literal(word: String, v: Any): Any {
        if (!text.startsWith(word, pos)) throw JSONException("Unexpected text at $pos")
        pos += word.length
        return v
    }

    private fun peek(): Char? = text.getOrNull(pos)
    private fun skipWhitespace() { while (pos < text.length && text[pos].isWhitespace()) pos++ }
}

private fun wrap(v: Any?): Any? = when (v) {
    null -> JSONObject.NULL
    is JSONObject, is JSONArray, is String, is Boolean, is Int, is Long, is Double -> v
    is Float -> v.toDouble()
    is Short -> v.toInt()
    is Byte -> v.toInt()
    is Number -> v.toDouble()
    is Map<*, *> -> JSONObject(v)
    is Collection<*> -> JSONArray(v)
    is Array<*> -> JSONArray(v.toList())
    is Char -> v.toString()
    else -> if (v === JSONObject.NULL) v else v.toString()
}

private fun stringOf(v: Any): String = when (v) {
    is String -> v
    is Double -> if (v == kotlin.math.floor(v) && !v.isInfinite() && kotlin.math.abs(v) < 1e15) v.toLong().toString() else v.toString()
    else -> v.toString()
}

private fun numberOf(v: Any?): Number? = when (v) {
    is Int, is Long, is Double -> v as Number
    is Number -> v
    is String -> v.trim().let { s -> s.toLongOrNull() ?: s.toDoubleOrNull() }
    else -> null
}

private fun booleanOf(v: Any?): Boolean? = when (v) {
    is Boolean -> v
    is String -> when (v.lowercase()) { "true" -> true; "false" -> false; else -> null }
    else -> null
}

private object JsonWrite {
    fun value(sb: StringBuilder, v: Any?) {
        when (v) {
            null -> sb.append("null")
            is JSONObject -> {
                sb.append('{')
                var first = true
                for ((k, x) in v.entries()) {
                    if (!first) sb.append(','); first = false
                    string(sb, k); sb.append(':'); value(sb, x)
                }
                sb.append('}')
            }
            is JSONArray -> {
                sb.append('[')
                v.items().forEachIndexed { i, x -> if (i > 0) sb.append(','); value(sb, x) }
                sb.append(']')
            }
            is String -> string(sb, v)
            is Double -> sb.append(if (v.isNaN() || v.isInfinite()) "null" else stringOf(v))
            is Number, is Boolean -> sb.append(v.toString())
            else -> if (v === JSONObject.NULL) sb.append("null") else string(sb, v.toString())
        }
    }

    fun string(sb: StringBuilder, s: String) {
        sb.append('"')
        for (c in s) when {
            c == '"' -> sb.append("\\\"")
            c == '\\' -> sb.append("\\\\")
            c == '\n' -> sb.append("\\n")
            c == '\r' -> sb.append("\\r")
            c == '\t' -> sb.append("\\t")
            c < ' ' || c == ' ' || c == ' ' -> sb.append("\\u").append(c.code.toString(16).padStart(4, '0'))
            else -> sb.append(c)
        }
        sb.append('"')
    }
}
