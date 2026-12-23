package ru.storage.app

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.unit.dp

/** Контурные иконки кнопок окон «Работа» / «Прочее»: каждая рисует то, что кнопка делает (цвет задаётся tint в Icon). */
object BtnIcons {
    private fun make(name: String, d: String): ImageVector =
        ImageVector.Builder(name, 24.dp, 24.dp, 24f, 24f).apply {
            addPath(
                addPathNodes(d), fill = null, stroke = SolidColor(Color.Black), strokeLineWidth = 1.6f,
                strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round
            )
        }.build()

    val Problem: ImageVector by lazy { make("Problem", "M3 7l5-2.5L13 7v6l-5 2.5L3 13z M3 7l5 2.5L13 7 M8 9.5v6 M16.5 11.5L22 21H11z M16.5 15v3 M16.5 19.6v.01") }
    val Receive: ImageVector by lazy { make("Receive", "M3 8l9-4 9 4v9l-9 4-9-4z M3 8l9 4 9-4 M12 12v9 M15.15 5.4l-9 4 M17.85 6.6l-9 4") }
    val ByInvoice: ImageVector by lazy { make("ByInvoice", "M6 3h8l4 4v14H6z M14 3v4h4 M9 11l1 1 2-2 M9 16l1 1 2-2 M14 11.5h2 M14 16.5h2") }
    val Clock: ImageVector by lazy { make("Clock", "M12 2.5a9.5 9.5 0 100 19 9.5 9.5 0 000-19z M12 6v6l4.2 2.6 M12 3.9v.01 M20.1 12h.01 M12 20.1v.01 M3.9 12h.01") }
    val Pin: ImageVector by lazy { make("Pin", "M12 21s-6-5.6-6-10.5a6 6 0 0112 0C18 15.4 12 21 12 21z M12 8.5a2.2 2.2 0 100 4.4 2.2 2.2 0 000-4.4z") }
    val Bag: ImageVector by lazy { make("Bag", "M5 8h14l-1 12H6z M9 8V7a3 3 0 016 0v1 M9.5 12v.01 M14.5 12v.01") }
    val Doc: ImageVector by lazy { make("Doc", "M6 3h8l4 4v14H6z M14 3v4h4 M9 12h6 M9 15.5h6 M9 8.5h2") }
    val Auto: ImageVector by lazy { make("Auto", "M20 12a8 8 0 01-14 5.3 M4 12a8 8 0 0114-5.3 M18 3v4h-4 M6 21v-4h4 M9.5 10.5l2.5-1.2 2.5 1.2v3l-2.5 1.2-2.5-1.2z") }
    val Shelf: ImageVector by lazy { make("Shelf", "M3 21h18 M4 21V4 M20 21V4 M4 4h16 M4 12h16 M7 12V8h4v4 M13 12V9h4v3 M7 21v-5h5v5 M14 21v-3h3v3") }
    val ReceiveBW: ImageVector by lazy { make("ReceiveBW", "M4 11l8-4 8 4v7l-8 4-8-4z M4 11l8 4 8-4 M12 15v7 M12 1.5v6 M9 5l3 3 3-3") }
    val PhonePin: ImageVector by lazy { make("PhonePin", "M7 2.5h10a1.5 1.5 0 011.5 1.5v16a1.5 1.5 0 01-1.5 1.5H7A1.5 1.5 0 015.5 20V4A1.5 1.5 0 017 2.5z M10.5 19h3 M12 15.5s-3-2.6-3-5a3 3 0 016 0c0 2.4-3 5-3 5z M12 10.5v.01") }
    val Clipboard: ImageVector by lazy { make("Clipboard", "M9 5.5H6.5a1 1 0 00-1 1v13a1 1 0 001 1h11a1 1 0 001-1v-13a1 1 0 00-1-1H15 M9 3.5h6v4H9z M8.5 11.5H10 M8.5 15H10 M12.5 11.5H15.5 M12.5 15H15.5") }
    val Truck: ImageVector by lazy { make("Truck", "M2 6h11v10H2z M13 9h4.5l3.5 3.5V16h-8 M8.3 18a1.8 1.8 0 10-3.6 0 1.8 1.8 0 003.6 0z M18.8 18a1.8 1.8 0 10-3.6 0 1.8 1.8 0 003.6 0z") }
    val Unload: ImageVector by lazy { make("Unload", "M4 11l8-4 8 4v7l-8 4-8-4z M4 11l8 4 8-4 M12 15v7 M12 6V1 M9 4l3-3 3 3") }
    val Layers: ImageVector by lazy { make("Layers", "M12 3l9 4.5-9 4.5-9-4.5z M3 12l9 4.5 9-4.5 M3 16.5L12 21l9-4.5") }
    val CartBox: ImageVector by lazy { make("CartBox", "M2.5 4h3l2 11h10.5l2-8H6.5 M10 19.5a1.2 1.2 0 10-2.4 0 1.2 1.2 0 002.4 0z M18 19.5a1.2 1.2 0 10-2.4 0 1.2 1.2 0 002.4 0z M9.8 8.3h6.4v4.9H9.8z") }
    val PhoneList: ImageVector by lazy { make("PhoneList", "M7 2.5h10a1.5 1.5 0 011.5 1.5v16a1.5 1.5 0 01-1.5 1.5H7A1.5 1.5 0 015.5 20V4A1.5 1.5 0 017 2.5z M10.5 19h3 M8.5 7.5h7 M8.5 11h7 M8.5 14.5h4") }
    val Report: ImageVector by lazy { make("Report", "M6 3h8l4 4v14H6z M14 3v4h4 M9 18v-3 M12 18v-6 M15 18v-4.5") }
    val Template: ImageVector by lazy { make("Template", "M6 3h8l4 4v14H6z M14 3v4h4 M9 11h6v2.5H9z M9 16.5h6 M9 8h2.5") }
    val Grid: ImageVector by lazy { make("Grid", "M4 4h6.5v6.5H4z M13.5 4H20v6.5h-6.5z M4 13.5h6.5V20H4z M13.5 13.5H20V20h-6.5z") }
    val Barcode: ImageVector by lazy { make("Barcode", "M4 5v14 M6.5 5v14 M9.5 5v14 M12 5v14 M15 5v14 M17.5 5v14 M20 5v14") }
    val History: ImageVector by lazy { make("History", "M4 12a8 8 0 108-8 8 8 0 00-5.7 2.4L4 8.5 M4 4v4.5h4.5 M12 8v4l3 2") }
    val Info: ImageVector by lazy { make("Info", "M12 3a9 9 0 100 18 9 9 0 000-18z M12 11v6 M12 7.5v.01") }
    val Journal: ImageVector by lazy { make("Journal", "M6 3h12v18H6z M9 3v18 M12 8h3.5 M12 11.5h3.5") }
    val Docs: ImageVector by lazy { make("Docs", "M8 3h7l4 4v11H8z M15 3v4h4 M5 7v14h11") }
    val Folder: ImageVector by lazy { make("Folder", "M3 6.5A1.5 1.5 0 014.5 5H9l2 2.5h8.5A1.5 1.5 0 0121 9v9.5a1.5 1.5 0 01-1.5 1.5h-15A1.5 1.5 0 013 18.5z") }
    val Bluetooth: ImageVector by lazy { make("Bluetooth", "M7 7.5l10 9-5 4.5V3l5 4.5-10 9") }
    val Qr: ImageVector by lazy { make("Qr", "M4 4h6v6H4z M14 4h6v6h-6z M4 14h6v6H4z M6.5 6.5v1 M16.5 6.5v1 M6.5 16.5v1 M14 14h2v2 M20 14v2 M14 20h2 M18 18h2v2") }
    val Scales: ImageVector by lazy { make("Scales", "M12 3v17 M8 21h8 M5 6.5h14 M5 6.5l-3 7a3 3 0 006 0z M19 6.5l-3 7a3 3 0 006 0z") }
    val Hourglass: ImageVector by lazy { make("Hourglass", "M6 3h12 M6 21h12 M8 3v3c0 3 4 4 4 6s-4 3-4 6v3 M16 3v3c0 3-4 4-4 6s4 3 4 6v3") }
    val Total: ImageVector by lazy { make("Total", "M5 3h14a2 2 0 012 2v14a2 2 0 01-2 2H5a2 2 0 01-2-2V5a2 2 0 012-2z M16 7.5H8.5l4 4.5-4 4.5H16") }
}
