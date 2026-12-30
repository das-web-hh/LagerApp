package ru.storage.app

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/**
 * Какие коды принимает внешний (Bluetooth) сканер. Сканер «печатает» только текст кода и не сообщает, QR это или штрих-код,
 * поэтому тип определяется по самому коду: цифры нужной длины. QR-коды сайтов, DataMatrix, Code 128 с буквами и т.п. отбрасываются
 * до того, как попасть в поиск или в окно приёма. Камера телефона настраивается отдельно (Настройки → Сканер).
 */
object ScanKinds {
    /** 0 — только EAN-13; 1 — EAN-13, EAN-8 и UPC-A; 2 — любые коды. */
    var mode by mutableIntStateOf(0)
    /** Проверять контрольную цифру (отсекает неверно считанные коды). */
    var checksum by mutableStateOf(false)
    /** Фильтр кодов, уходящих на сайт (Настройки → Сканер). false — на сайт уходит любой код, как отсканирован. */
    var siteFilter by mutableStateOf(true)
        private set
    private var loaded = false

    private fun sp(ctx: Context) = ctx.applicationContext.getSharedPreferences("bluetooth", Context.MODE_PRIVATE)

    fun load(ctx: Context) {
        if (loaded) return
        loaded = true
        val s = sp(ctx)
        mode = s.getInt("kindMode", 0).coerceIn(0, 2)
        checksum = s.getBoolean("kindChecksum", false)
        siteFilter = s.getBoolean("siteFilter", true)
    }

    fun save(ctx: Context) {
        sp(ctx).edit().putInt("kindMode", mode).putBoolean("kindChecksum", checksum).apply()
    }

    fun switchSiteFilter(ctx: Context, on: Boolean) {
        load(ctx)
        siteFilter = on
        sp(ctx).edit().putBoolean("siteFilter", on).apply()
    }

    /** Контрольная цифра EAN-13 / EAN-8 / UPC-A: вес 3 и 1 справа налево, начиная с цифры перед контрольной. */
    fun checkOk(code: String): Boolean {
        if (code.length < 2 || !code.all { it in '0'..'9' }) return false
        var sum = 0
        for (i in code.length - 2 downTo 0) {
            val w = if ((code.length - 2 - i) % 2 == 0) 3 else 1
            sum += (code[i] - '0') * w
        }
        return (10 - sum % 10) % 10 == code.last() - '0'
    }

    fun accepts(raw: String): Boolean {
        if (mode >= 2) return true
        val c = raw.trim()
        if (c.isEmpty() || !c.all { it in '0'..'9' }) return false
        val lenOk = if (mode == 0) c.length == 13 else c.length == 13 || c.length == 8 || c.length == 12
        if (!lenOk) return false
        return !checksum || checkOk(c)
    }
}
