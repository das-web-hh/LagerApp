package ru.storage.app

/** Номер возврата на этикетке DHL: AB и 8 цифр, например «(Y)AB26145184-PZ26266289/A» → AB26145184. */
object ReturnRef {
    private val RX = Regex("AB\\s?(\\d{8})(?!\\d)", RegexOption.IGNORE_CASE)
    fun find(text: String?): String? = text?.let { t -> RX.find(t)?.let { "AB" + it.groupValues[1] } }
}
