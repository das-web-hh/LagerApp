package ru.storage.app

import android.graphics.Bitmap
import android.graphics.Color as AColor
import android.view.WindowManager
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel

/** Одна настроечная метка из инструкции сканера: что она делает и что в ней записано (так же, как в напечатанном QR). */
private class SetupCode(val label: String, val payload: String, val hint: String = "")

private class SetupGroup(val title: String, val note: String, val codes: List<SetupCode>)

/**
 * Настройка сканера Terra по инструкции (разделы 03–14 и таблица цифр). Метки прочитаны с фотографий страниц инструкции;
 * коды здесь показываются на экране телефона — сканер читает их с экрана, как с бумаги. Что не удалось прочитать, не добавлено.
 */
private val GROUPS = listOf(
    SetupGroup(
        "Bluetooth: подключение к телефону",
        "Способ 1: отсканируйте «Bluetooth HID» — сканер выключится. Нажмите курок: он перейдёт в режим поиска (индикатор мигает зелёным). " +
            "Затем в Bluetooth телефона выберите «Ble Scan XXXXXX». Способ 2: отсканируйте «Режим сопряжения: включить», затем удерживайте курок 8 секунд.",
        listOf(
            SetupCode("Bluetooth HID", "%%BLE-HID", "Сканер как клавиатура"),
            SetupCode("Режим сопряжения долгим нажатием: включить", "%%^00101", "Long press trigger to enter Bluetooth Pairing Mode On"),
            SetupCode("Режим сопряжения долгим нажатием: выключить", "%%^00100", "Long press trigger to enter Bluetooth Pairing Mode Off"),
            SetupCode("Режим реального времени (по умолчанию)", "%%ALLPT-SET", "Real Time Mode: код уходит сразу")
        )
    ),
    SetupGroup(
        "Режим сканирования",
        "Обычный режим — по курку.",
        listOf(
            SetupCode("По курку (по умолчанию)", "^#SC^2050200", "Manual Trigger Mode"),
            SetupCode("Непрерывное сканирование", "^#SC^2050204", "Continuous Scan Mode"),
            SetupCode("По датчику движения", "^#SC^2050209", "Sensor-activated Mode")
        )
    ),
    SetupGroup(
        "Память сканера",
        "Режим памяти нужен, когда сканер вне зоны связи. Чтобы очистить память, отсканируйте «Очистить всё».",
        listOf(
            SetupCode("Выгрузить все сохранённые коды", "%%ALLMEM-SC", "Upload All Stored Codes"),
            SetupCode("Сколько кодов в памяти", "%%ALLMEM-ZS", "Total Records"),
            SetupCode("Очистить память", "%%ALLMEM-QC", "Clear All Stored Codes")
        )
    ),
    SetupGroup(
        "Раскладка клавиатуры",
        "По умолчанию США. Если на телефоне/планшете другая раскладка, коды могут вводиться с ошибками.",
        listOf(
            SetupCode("США (по умолчанию)", "%%EN", "United States"),
            SetupCode("Германия", "%%GE", "Germany"),
            SetupCode("Франция", "%%FR", "France"),
            SetupCode("Италия", "%%IT", "Italy"),
            SetupCode("Испания", "%%ES", "Spain")
        )
    ),
    SetupGroup(
        "Звук и вибрация",
        "",
        listOf(
            SetupCode("Громкость сигнала: высокая (по умолчанию)", "^#SC^2050800", "Beeper Volume: High"),
            SetupCode("Громкость сигнала: средняя", "^#SC^2050801", "Beeper Volume: Medium"),
            SetupCode("Громкость сигнала: низкая", "^#SC^2050802", "Beeper Volume: Low"),
            SetupCode("Вибрация: включить (по умолчанию)", "%%VibtateON", "Vibration On"),
            SetupCode("Вибрация: выключить", "%%VibtateOFF", "Vibration Off")
        )
    ),
    SetupGroup(
        "Автовыключение",
        "Сначала «Задать таймер», потом нужное время. «Никогда» — сканер сам не выключается.",
        listOf(
            SetupCode("Задать таймер", "%%ALLTIMSET", "Set a timer"),
            SetupCode("30 секунд", "%%ALLTIM01", "30s"),
            SetupCode("60 секунд", "%%ALLTIM02", "60s"),
            SetupCode("120 секунд", "%%ALLTIM03", "120s"),
            SetupCode("300 секунд", "%%ALLTIM04", "300s"),
            SetupCode("600 секунд", "%%ALLTIM05", "600s"),
            SetupCode("Никогда", "%%ALL*TIDIS", "Never"),
            SetupCode("Выключить сканер сейчас", "%%POWEROFF", "Power Off")
        )
    ),
    SetupGroup(
        "Регистр букв",
        "",
        listOf(
            SetupCode("Без преобразования (по умолчанию)", "^#SC^3030AF0", "Conversion Off"),
            SetupCode("Все символы заглавными", "^#SC^3030AF1", "Convert All Characters to Upper Case")
        )
    ),
    SetupGroup(
        "Префикс, суффикс, время",
        "Суффикс: 1) «Добавить суффикс»; 2) 4-значный десятичный код символа по таблице ASCII; 3) цифры (раздел «Цифры») по кодам из таблицы; 4) «Сохранить»; 5) «Передавать префикс и суффикс». " +
            "Префикс делается так же, начиная с «Добавить префикс».",
        listOf(
            SetupCode("Добавить префикс", "^#SC^3F30000010", "Add Prefix"),
            SetupCode("Добавить суффикс", "^#SC^3F30000011", "Add Suffix"),
            SetupCode("Сохранить", "^#SC^303FF60", "Save"),
            SetupCode("Передавать префикс и суффикс", "^#SC^20C100A", "Transmit Prefix and Suffix"),
            SetupCode("Не передавать префикс и суффикс", "^#SC^20C1000", "Don't Transmit Prefix and Suffix"),
            SetupCode("Дата и время перед кодом (для блокнота)", "%%^00010", "Time & Date Prefix for Notepad"),
            SetupCode("Дата и время после кода (для блокнота)", "%%^00011", "Time & Date Suffix for Notepad")
        )
    ),
    SetupGroup(
        "Цифры (таблица программирования)",
        "Для ввода значений: отсканируйте нужные цифры по порядку.",
        (0..9).map { SetupCode("Цифра $it", "^#SC^A$it", "Programming Chart: $it") }
    )
)

/** QR-картинка: белый фон, чёрные модули, поле 3 модуля — так сканер читает с экрана надёжнее всего. */
private fun qrBitmap(text: String, size: Int = 720): Bitmap? = try {
    val hints = mapOf(EncodeHintType.MARGIN to 3, EncodeHintType.ERROR_CORRECTION to ErrorCorrectionLevel.M, EncodeHintType.CHARACTER_SET to "UTF-8")
    val m = QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, size, size, hints)
    val px = IntArray(size * size)
    for (y in 0 until size) for (x in 0 until size) px[y * size + x] = if (m.get(x, y)) AColor.BLACK else AColor.WHITE
    Bitmap.createBitmap(px, size, size, Bitmap.Config.ARGB_8888)
} catch (e: Exception) {
    null
}

/** «Прочее → Bluetooth → Настройка сканера Terra»: список разделов инструкции; нажатие открывает крупный код на экране. */
@Composable
fun ScannerSetupScreen(onBack: () -> Unit) {
    var shown by remember { mutableStateOf<Pair<Int, Int>?>(null) } // группа, код
    BackHandler { if (shown != null) shown = null else onBack() }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp)) {
        Row(Modifier.height(48.dp), verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = onBack, contentPadding = PaddingValues(horizontal = 8.dp)) { Text("← Назад") }
        }
        Text("Настройка сканера Terra", style = MaterialTheme.typography.headlineMedium)
        Spacer(Modifier.height(8.dp))
        Text(
            "Нажмите на пункт — на экране появится большой код. Наведите на него сканер и нажмите курок: сканер прозвучит и применит настройку. " +
                "Яркость экрана на это время поднимается на максимум. * в инструкции — настройка по умолчанию.",
            style = MaterialTheme.typography.bodyMedium
        )
        GROUPS.forEachIndexed { gi, g ->
            Spacer(Modifier.height(18.dp))
            Text(g.title, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)
            if (g.note.isNotBlank()) {
                Text(g.note, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(vertical = 4.dp))
            }
            g.codes.forEachIndexed { ci, c ->
                Row(
                    Modifier.fillMaxWidth().padding(top = 6.dp).clip(RoundedCornerShape(14.dp))
                        .background(MaterialTheme.colorScheme.surfaceVariant)
                        .clickable { shown = gi to ci }
                        .padding(horizontal = 14.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(c.label, style = MaterialTheme.typography.bodyLarge)
                        if (c.hint.isNotBlank()) Text(c.hint, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Text("QR ›", color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.Bold)
                }
            }
        }
        Spacer(Modifier.height(20.dp))
        Text(
            "Не вошли: коды «Storage Mode» и настройки типов штрихкодов (приложение 1, страницы 17–28) — их не удалось надёжно прочитать с фотографий.",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(Modifier.height(24.dp))
    }

    shown?.let { (gi, ci) ->
        val g = GROUPS[gi]
        val c = g.codes[ci]
        val ctx = LocalContext.current
        // пока код на экране: максимальная яркость и экран не гаснет
        DisposableEffect(Unit) {
            val w = ctx.pgActivity()?.window
            val old = w?.attributes?.screenBrightness ?: -1f
            w?.attributes = w?.attributes?.also { it.screenBrightness = 1f }
            w?.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            onDispose {
                w?.attributes = w?.attributes?.also { it.screenBrightness = old }
                w?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            }
        }
        val bmp = remember(c.payload) { qrBitmap(c.payload) }
        Dialog(onDismissRequest = { shown = null }, properties = DialogProperties(usePlatformDefaultWidth = false)) {
            Surface(Modifier.fillMaxSize(), color = Color.White) {
                Column(
                    Modifier.fillMaxSize().padding(16.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center
                ) {
                    Text(g.title, color = Color.Gray, style = MaterialTheme.typography.bodyMedium, textAlign = TextAlign.Center)
                    Spacer(Modifier.height(6.dp))
                    Text(c.label, color = Color.Black, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center)
                    Spacer(Modifier.height(16.dp))
                    if (bmp != null) {
                        Image(
                            bmp.asImageBitmap(), contentDescription = c.label,
                            contentScale = ContentScale.Fit, filterQuality = FilterQuality.None,
                            modifier = Modifier.fillMaxWidth().aspectRatio(1f)
                        )
                    } else {
                        Text("Не удалось создать код", color = Color.Red)
                    }
                    Spacer(Modifier.height(8.dp))
                    Text(c.payload, color = Color.Gray, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall)
                    Spacer(Modifier.height(16.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        OutlinedButton(onClick = { if (ci > 0) shown = gi to ci - 1 }, enabled = ci > 0) { Text("‹ Назад") }
                        Text("${ci + 1} / ${g.codes.size}", color = Color.Black)
                        OutlinedButton(onClick = { if (ci < g.codes.size - 1) shown = gi to ci + 1 }, enabled = ci < g.codes.size - 1) { Text("Далее ›") }
                    }
                    Spacer(Modifier.height(8.dp))
                    Button(onClick = { shown = null }) { Text("Закрыть") }
                }
            }
        }
    }
}
