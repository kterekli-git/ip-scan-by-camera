package com.example.ipscanner

/**
 * Bir OCR satırından IPv4 adresi çıkarır. Port ve tcp:// kısımları yok sayılır.
 * OCR iki satırı birleştirirse ("IP:443 tcp://IP:443") "tcp" öncesindeki kısım kullanılır.
 */
object IpExtractor {

    private val regex = Regex("""(?<![\d.])(\d{1,3})\.(\d{1,3})\.(\d{1,3})\.(\d{1,3})(?![\d.])""")
    private val dotSpaces = Regex("""\s*\.\s*""")

    fun extract(raw: String): String? {
        val lower = raw.lowercase()

        // "tcp", "//" veya ":/" görülen yerden sonrasını at
        var cut = lower.length
        for (marker in listOf("tcp", "//", ":/")) {
            val i = lower.indexOf(marker)
            if (i in 0 until cut) cut = i
        }
        if (cut == 0) return null
        val head = raw.substring(0, cut)

        val sb = StringBuilder(head.length)
        for (ch in head) {
            sb.append(
                when (ch) {
                    'O', 'o', 'D', 'Q' -> '0'
                    'l', 'I', '|', '!' -> '1'
                    ',' -> '.'
                    else -> ch
                }
            )
        }
        val normalized = sb.toString().replace(dotSpaces, ".")

        val m = regex.find(normalized) ?: return null
        val parts = m.groupValues.drop(1)
        for (p in parts) {
            val v = p.toIntOrNull() ?: return null
            if (v > 255) return null
            if (p.length > 1 && p.startsWith("0")) return null
        }
        return parts.joinToString(".")
    }
}
