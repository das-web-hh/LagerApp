package ru.storage.app

import android.content.Context
import android.os.Bundle
import android.speech.tts.TextToSpeech
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import org.json.JSONObject
import java.util.Locale

/** Голосовой помощник сборки Coglas. События приходят из assets/coglas/pickvoice.js. */
object PickVoice {
    private var app: Context? = null
    private var tts: TextToSpeech? = null
    private var ready = false
    private var queued: List<Pair<String, String>>? = null
    private var lead = 0L      // тишина перед фразой: ждём гудок сайта
    private var prev = ""      // order|pos|step последнего озвученного экрана

    private fun sp(c: Context) = c.applicationContext.getSharedPreferences("pick_voice", Context.MODE_PRIVATE)
    fun enabled(c: Context) = sp(c).getBoolean("on", false)
    fun lang(c: Context) = sp(c).getString("lang", "de") ?: "de"
    fun rate(c: Context) = sp(c).getFloat("rate", 1f)
    fun pause(c: Context) = sp(c).getInt("pause", 0)
    fun muteSite(c: Context) = sp(c).getBoolean("mute", false)
    fun muted(): Boolean = app?.let { muteSite(it) } ?: false
    fun errorDelay(c: Context) = sp(c).getInt("errDelay", 1500)
    fun put(c: Context, block: android.content.SharedPreferences.Editor.() -> Unit) = sp(c).edit().apply(block).apply()

    fun init(c: Context) {
        app = c.applicationContext
        if (tts != null || !enabled(c)) return
        tts = TextToSpeech(c.applicationContext) { status ->
            if (status == TextToSpeech.SUCCESS) {
                ready = true
                queued?.let { speak(it) }
                queued = null
            }
        }
    }

    fun stop() { queued = null; try { tts?.stop() } catch (e: Exception) { } }

    fun event(json: String) {
        val c = app ?: return
        val o = try { JSONObject(json) } catch (e: Exception) { return }
        val step = o.optString("step")
        val error = o.optString("ev") == "error"
        if (!enabled(c)) return
        init(c)
        val l = lang(c)
        fun t(de: String, ru: String, en: String) = l to when (l) { "ru" -> ru; "en" -> en; else -> de }
        val pos = o.optString("order") + "|" + o.optInt("pos")
        val oldPos = prev.substringBeforeLast('|', "")
        val oldStep = prev.substringAfterLast('|')
        val key = "$pos|$step"
        if (!error && key == prev) return   // тот же шаг (изменился только счётчик)
        prev = if (step == "done") "" else key
        val a = o.optJSONArray("addr")
        val address = if (a == null) null else {
            val kind = if (a.optString(0) == "R") t("Regal", "Регал", "Rack") else t("Fach", "Полка", "Shelf")
            l to "${kind.second} ${a.optInt(1)}, ${a.optInt(2)}, ${a.optInt(3)}, ${a.optInt(4)}."
        }
        // названия товаров всегда читаются немецким голосом
        val name = "de" to o.optString("name")
        val out = ArrayList<Pair<String, String>>()
        if (error) out.add(t("Fehler.", "Ошибка.", "Error."))
        if (oldStep == "qty" && !error) out.add(t("Akzeptiert.", "Принято.", "Accepted."))
        when (step) {
            "loc" -> {
                if (!error && oldPos.isNotEmpty() && oldPos != pos && oldPos.substringBefore('|') == o.optString("order"))
                    out.add(t("Nächster Artikel.", "Следующий товар.", "Next item."))
                address?.let { out.add(it) }
            }
            "art" -> out.add(name)
            "qty" -> if (error) out.add(name) else {
                val n = o.optInt("qty")
                out.add(t("$n Stück.", "Штук: $n.", "Quantity: $n."))
            }
            "box" -> {
                val digits = o.optString("box").toList().joinToString(", ")
                out.add(t("Transportbox scannen: $digits.", "Отсканируйте транспортный бокс: $digits.", "Scan transport box: $digits."))
            }
            "done" -> out.add(t("Auftrag abgeschlossen.", "Заказ закончен.", "Order completed."))
        }
        lead = if (error && !muteSite(c)) errorDelay(c).toLong() else 0L
        if (ready) speak(out) else queued = out
    }

    private fun speak(parts: List<Pair<String, String>>) {
        val c = app ?: return
        val t = tts ?: return
        try {
            t.stop()
            t.setSpeechRate(rate(c))
            val gap = pause(c).toLong()
            var id = 0
            if (lead > 0) t.playSilentUtterance(lead, TextToSpeech.QUEUE_ADD, "lead")
            for ((l, text) in parts) {
                if (text.isBlank()) continue
                t.language = when (l) { "ru" -> Locale("ru", "RU"); "en" -> Locale.US; else -> Locale.GERMANY }
                // с паузой читаем по словам, без паузы — фразой целиком
                for (w in if (gap > 0) text.split(' ') else listOf(text)) {
                    t.speak(w, TextToSpeech.QUEUE_ADD, Bundle(), "pick${id++}")
                    if (gap > 0) t.playSilentUtterance(gap, TextToSpeech.QUEUE_ADD, "gap${id++}")
                }
            }
        } catch (e: Exception) {
        }
    }
}

@Composable
fun PickVoiceSettings() {
    val ctx = LocalContext.current
    var on by remember { mutableStateOf(PickVoice.enabled(ctx)) }
    var lang by remember { mutableStateOf(PickVoice.lang(ctx)) }
    var rate by remember { mutableStateOf(PickVoice.rate(ctx)) }
    var pause by remember { mutableStateOf(PickVoice.pause(ctx).toFloat()) }
    var mute by remember { mutableStateOf(PickVoice.muteSite(ctx)) }
    var errDelay by remember { mutableStateOf(PickVoice.errorDelay(ctx).toFloat()) }
    Text("Голос при сборке", style = MaterialTheme.typography.titleMedium)
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text("Называть адрес, товар и количество", Modifier.weight(1f))
        Switch(checked = on, onCheckedChange = {
            on = it
            PickVoice.put(ctx) { putBoolean("on", it) }
            if (it) PickVoice.init(ctx) else PickVoice.stop()
        })
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text("Глушить гудок сайта", Modifier.weight(1f))
        Switch(checked = mute, onCheckedChange = { mute = it; PickVoice.put(ctx) { putBoolean("mute", it) } })
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        for ((code, title) in listOf("de" to "Deutsch", "ru" to "Русский", "en" to "English")) {
            RadioButton(selected = lang == code, onClick = { lang = code; PickVoice.put(ctx) { putString("lang", code) } })
            Text(title)
        }
    }
    Text("Скорость речи: ${"%.1f".format(rate)}")
    Slider(value = rate, valueRange = 0.5f..2f, onValueChange = { rate = it; PickVoice.put(ctx) { putFloat("rate", it) } })
    Text("Пауза между словами: ${pause.toInt()} мс")
    Slider(value = pause, valueRange = 0f..600f, onValueChange = { pause = it; PickVoice.put(ctx) { putInt("pause", it.toInt()) } })
    Text("Ждать после гудка ошибки: ${"%.1f".format(errDelay / 1000)} с")
    Slider(value = errDelay, valueRange = 0f..4000f, onValueChange = { errDelay = it; PickVoice.put(ctx) { putInt("errDelay", it.toInt()) } })
}
