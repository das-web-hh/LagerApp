package ru.storage.app

/** Сколько фото на лист (настройка печати). 0 — «Авто»: прежняя вёрстка каждого документа. */
val PHOTO_PER_SHEET = listOf(0, 1, 2, 4, 6, 9)

/** Сетка на листе: колонки × ряды. */
fun photoGrid(per: Int): Pair<Int, Int> = when (per) {
    1 -> 1 to 1
    2 -> 1 to 2
    4 -> 2 to 2
    6 -> 2 to 3
    else -> 3 to 3
}

/** Разрыв листа внутри дополнительных листов документа (after в DocLayout): новая строка общей таблицы. */
const val SHEET_BREAK = "</td></tr><tr class='phrow'><td>"

/**
 * Листы с фото по per штук. cards — (JPEG в base64, подпись или пустая строка).
 * Фото вписывается в ячейку целиком, без обрезки. heading — уже экранированный заголовок листа.
 */
fun photoSheetsHtml(heading: String, cards: List<Pair<String, String>>, per: Int): String {
    val (cols, rows) = photoGrid(per)
    // место под фото на листе A4 с запасом на шапку, подвал и заголовок
    val w = (168 - cols * 4) / cols
    val h = (196 - rows * 4) / rows
    val style = "<style>.gr{width:172mm}.gc{display:inline-block;vertical-align:top;width:${w}mm;height:${h}mm;margin:0 3mm 3mm 0;overflow:hidden;page-break-inside:avoid}" +
        ".gc img{display:block;width:100%;object-fit:contain}.gc .cp{font-size:10px;height:5mm;overflow:hidden;white-space:nowrap}</style>"
    return style + cards.chunked(cols * rows).joinToString(SHEET_BREAK) { sheet ->
        "<div class='gr'><h2>$heading</h2>" + sheet.joinToString("") { (b64, caption) ->
            val cap = if (caption.isBlank()) "" else "<div class='cp'>${DocLayout.esc(caption)}</div>"
            val imgH = if (caption.isBlank()) h else h - 5
            "<div class='gc'><img style='height:${imgH}mm' src='data:image/jpeg;base64,$b64'>$cap</div>"
        } + "</div>"
    }
}
