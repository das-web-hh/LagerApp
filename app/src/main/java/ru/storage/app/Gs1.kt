package ru.storage.app

/**
 * 2D-коды GS1 (DataMatrix / QR / GS1-128): внутри строки лежат GTIN товара и партия, срок и т.п.
 * Пример: 01 04031868021698 10 081201 → товар 4031868021698.
 */
object Gs1 {
    private val bracket = Regex("^\\((?:01|02)\\)(\\d{14})")
    private val link = Regex("^https?://[^ ]*/01/(\\d{14})(?:[/?#].*)?$", RegexOption.IGNORE_CASE)

    /** Штрихкод товара из GS1-кода или null, если это не GS1. Неверная контрольная цифра — тоже null. */
    fun gtin(raw: String): String? {
        var c = raw.trim { it <= ' ' }
        // служебная приставка сканера: ]d2 (DataMatrix), ]C1 (GS1-128), ]Q3 (QR)
        if (c.length > 3 && c[0] == ']') c = c.substring(3).trim { it <= ' ' }
        val g = bracket.find(c)?.groupValues?.get(1)
            ?: link.find(c)?.groupValues?.get(1)
            ?: c.takeIf { it.length >= 16 && (it.startsWith("01") || it.startsWith("02")) }
                ?.substring(2, 16)?.takeIf { s -> s.all { it in '0'..'9' } }
            ?: return null
        if (!ScanKinds.checkOk(g)) return null
        // GTIN-14 с нулём впереди — это обычный EAN-13
        return if (g.startsWith("0")) g.substring(1) else g
    }
}
