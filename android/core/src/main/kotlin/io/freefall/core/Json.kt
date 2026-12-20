package io.freefall.core

class JsonException(message: String) : Exception(message)

/**
 * A small dependency-free JSON codec. Values are plain Kotlin: Map<String, Any?> (insertion
 * ordered), List<Any?>, String, Long, Double, Boolean and null. Keeps `core` pure JVM so the
 * same code is tested in the sandbox, in CI and on the phone.
 */
object Json {
    fun parse(text: String): Any? {
        val p = Parser(text)
        p.skip()
        val v = p.value(0)
        p.skip()
        if (p.i != text.length) throw JsonException("trailing data at ${p.i}")
        return v
    }

    fun stringify(v: Any?): String = StringBuilder().also { write(it, v) }.toString()

    private fun write(out: StringBuilder, v: Any?) {
        when (v) {
            null -> out.append("null")
            is Boolean -> out.append(if (v) "true" else "false")
            is Int, is Long, is Short, is Byte -> out.append(v.toString())
            is Float, is Double -> {
                val d = (v as Number).toDouble()
                if (d.isNaN() || d.isInfinite()) throw JsonException("non-finite number")
                out.append(if (d == Math.rint(d) && Math.abs(d) < 1e15) d.toLong().toString() + ".0" else d.toString())
            }
            is String -> str(out, v)
            is Map<*, *> -> {
                out.append('{')
                var first = true
                for ((k, x) in v) {
                    if (!first) out.append(',')
                    first = false
                    str(out, k as String)
                    out.append(':')
                    write(out, x)
                }
                out.append('}')
            }
            is Iterable<*> -> {
                out.append('[')
                var first = true
                for (x in v) {
                    if (!first) out.append(',')
                    first = false
                    write(out, x)
                }
                out.append(']')
            }
            else -> throw JsonException("cannot serialize ${v::class.simpleName}")
        }
    }

    private fun str(out: StringBuilder, s: String) {
        out.append('"')
        for (c in s) {
            when (c) {
                '"' -> out.append("\\\"")
                '\\' -> out.append("\\\\")
                '\n' -> out.append("\\n")
                '\r' -> out.append("\\r")
                '\t' -> out.append("\\t")
                '\b' -> out.append("\\b")
                '\u000c' -> out.append("\\f")
                else -> if (c < ' ') out.append("\\u%04x".format(c.code)) else out.append(c)
            }
        }
        out.append('"')
    }

    private class Parser(val s: String) {
        var i = 0
        fun skip() { while (i < s.length && (s[i] == ' ' || s[i] == '\n' || s[i] == '\r' || s[i] == '\t')) i++ }
        fun fail(m: String): Nothing = throw JsonException("$m at $i")

        fun value(depth: Int): Any? {
            if (depth > 64) fail("too deep")
            skip()
            if (i >= s.length) fail("unexpected end")
            return when (val c = s[i]) {
                '{' -> obj(depth)
                '[' -> arr(depth)
                '"' -> string()
                't' -> lit("true", true)
                'f' -> lit("false", false)
                'n' -> lit("null", null)
                else -> if (c == '-' || c in '0'..'9') number() else fail("unexpected '$c'")
            }
        }

        fun lit(word: String, v: Any?): Any? {
            if (!s.startsWith(word, i)) fail("bad literal")
            i += word.length
            return v
        }

        fun obj(depth: Int): Map<String, Any?> {
            i++
            val m = LinkedHashMap<String, Any?>()
            skip()
            if (i < s.length && s[i] == '}') { i++; return m }
            while (true) {
                skip()
                if (i >= s.length || s[i] != '"') fail("expected key")
                val k = string()
                skip()
                if (i >= s.length || s[i] != ':') fail("expected ':'")
                i++
                m[k] = value(depth + 1)
                skip()
                if (i >= s.length) fail("unterminated object")
                if (s[i] == ',') { i++; continue }
                if (s[i] == '}') { i++; return m }
                fail("expected ',' or '}'")
            }
        }

        fun arr(depth: Int): List<Any?> {
            i++
            val l = ArrayList<Any?>()
            skip()
            if (i < s.length && s[i] == ']') { i++; return l }
            while (true) {
                l.add(value(depth + 1))
                skip()
                if (i >= s.length) fail("unterminated array")
                if (s[i] == ',') { i++; continue }
                if (s[i] == ']') { i++; return l }
                fail("expected ',' or ']'")
            }
        }

        fun string(): String {
            i++
            val b = StringBuilder()
            while (true) {
                if (i >= s.length) fail("unterminated string")
                val c = s[i++]
                when {
                    c == '"' -> return b.toString()
                    c == '\\' -> {
                        if (i >= s.length) fail("bad escape")
                        when (val e = s[i++]) {
                            '"', '\\', '/' -> b.append(e)
                            'n' -> b.append('\n'); 'r' -> b.append('\r'); 't' -> b.append('\t')
                            'b' -> b.append('\b'); 'f' -> b.append('\u000c')
                            'u' -> {
                                if (i + 4 > s.length) fail("bad \\u escape")
                                b.append(s.substring(i, i + 4).toIntOrNull(16)?.toChar() ?: fail("bad \\u escape"))
                                i += 4
                            }
                            else -> fail("bad escape")
                        }
                    }
                    c < ' ' -> fail("control character in string")
                    else -> b.append(c)
                }
            }
        }

        fun number(): Any {
            val st = i
            if (s[i] == '-') i++
            while (i < s.length && s[i] in '0'..'9') i++
            var real = false
            if (i < s.length && s[i] == '.') { real = true; i++; while (i < s.length && s[i] in '0'..'9') i++ }
            if (i < s.length && (s[i] == 'e' || s[i] == 'E')) {
                real = true; i++
                if (i < s.length && (s[i] == '+' || s[i] == '-')) i++
                while (i < s.length && s[i] in '0'..'9') i++
            }
            val t = s.substring(st, i)
            if (t == "-" || t.isEmpty()) fail("bad number")
            if (!real) t.toLongOrNull()?.let { return it }
            return t.toDoubleOrNull() ?: fail("bad number")
        }
    }
}

typealias JObj = Map<String, Any?>

fun Any?.obj(): JObj? = (this as? Map<*, *>)?.let { @Suppress("UNCHECKED_CAST") (it as JObj) }
fun Any?.list(): List<Any?>? = this as? List<Any?>
fun JObj.str(k: String): String? = this[k] as? String
fun JObj.long(k: String): Long? = (this[k] as? Number)?.toLong()
fun JObj.int(k: String): Int? = (this[k] as? Number)?.toInt()
fun JObj.dbl(k: String): Double? = (this[k] as? Number)?.toDouble()
fun JObj.bool(k: String): Boolean? = this[k] as? Boolean
