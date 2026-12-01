package modem

/**
 * Minimal UTF-8 codec in pure common Kotlin. JVM and Android could get this
 * from `java.lang` / `Charsets.UTF_8`, but the web target cannot, and the
 * decoder must produce identical text on every platform — so the protocol
 * carries its own codec, like it carries its own clock.
 *
 * Malformed input decodes as U+FFFD (replacement char), matching the JVM's
 * `String(bytes, UTF_8)` behavior.
 */
object Utf8 {

    fun encode(text: String): ByteArray {
        val out = ArrayList<Int>(text.length)
        var i = 0
        while (i < text.length) {
            val c = text[i].code
            val cp = if (c in 0xD800..0xDBFF && i + 1 < text.length && text[i + 1].code in 0xDC00..0xDFFF) {
                val d = text[++i].code
                0x10000 + ((c - 0xD800) shl 10) + (d - 0xDC00)
            } else {
                c
            }
            i++
            when {
                cp < 0x80 -> out.add(cp)
                cp < 0x800 -> {
                    out.add(0xC0 or (cp shr 6))
                    out.add(0x80 or (cp and 0x3F))
                }
                cp < 0x10000 -> {
                    out.add(0xE0 or (cp shr 12))
                    out.add(0x80 or (cp shr 6 and 0x3F))
                    out.add(0x80 or (cp and 0x3F))
                }
                else -> {
                    out.add(0xF0 or (cp shr 18))
                    out.add(0x80 or (cp shr 12 and 0x3F))
                    out.add(0x80 or (cp shr 6 and 0x3F))
                    out.add(0x80 or (cp and 0x3F))
                }
            }
        }
        val bytes = ByteArray(out.size)
        for (j in bytes.indices) bytes[j] = out[j].toByte()
        return bytes
    }

    fun decode(bytes: ByteArray): String {
        val sb = StringBuilder(bytes.size)
        var i = 0
        while (i < bytes.size) {
            val b0 = bytes[i].toInt() and 0xFF
            val len = when {
                b0 < 0x80 -> 1
                b0 and 0xE0 == 0xC0 -> 2
                b0 and 0xF0 == 0xE0 -> 3
                b0 and 0xF8 == 0xF0 -> 4
                else -> 0 // stray continuation byte
            }
            var cp = when (len) {
                1 -> b0
                in 2..4 -> {
                    val cp0 = b0 and (0x7F shr len)
                    var ok = i + len <= bytes.size
                    var value = cp0
                    for (j in 1 until len) {
                        val cont = bytes[i + j].toInt() and 0xFF
                        if (cont and 0xC0 != 0x80) {
                            ok = false
                            break
                        }
                        value = (value shl 6) or (cont and 0x3F)
                    }
                    if (ok) value else 0xFFFD
                }
                else -> 0xFFFD
            }
            i += if (len == 0) 1 else len
            if (cp !in 0..0x10FFFF) cp = 0xFFFD
            when {
                cp < 0x10000 -> sb.append(cp.toChar())
                else -> {
                    val v = cp - 0x10000
                    sb.append(((v shr 10) + 0xD800).toChar())
                    sb.append(((v and 0x3FF) + 0xDC00).toChar())
                }
            }
        }
        return sb.toString()
    }
}
