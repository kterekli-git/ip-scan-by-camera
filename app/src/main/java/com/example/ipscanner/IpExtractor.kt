package com.example.ipscanner

/**
 * Bir OCR satırından IPv4 adresi çıkarır. Port ve tcp:// satırları yok sayılır.
 */
object IpExtractor {

    private val regex = Regex("""(?<![\d.])(\d{1,3})\.(\d{1,3})\.(\d{1,3})\.(\d{1,3})(?![\d.])""")
    private val dotSpaces = Regex("""\s*\.\s*""")

    fun extract(raw: String): String? {
        val lower = raw.lowercase()
        // "tcp://..." kopya satırlarını atla
        if (lower.contains("tcp") || lower.contains("//")) return null

        val sb = StringBuilder(raw.length)
        for (ch in raw) {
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
