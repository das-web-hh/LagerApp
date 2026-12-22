package ru.storage.app

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.os.Handler
import android.os.Looper
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlin.math.PI
import kotlin.math.roundToInt
import kotlin.math.sin

/** Один тон звука: частота (Гц), длительность и пауза после него (мс). */
class SoundNote(val hz: Int, val ms: Int, val gapMs: Int = 0)

/** Звук скана. notes пуст — прежний системный сигнал. square — «резкий» прямоугольный сигнал: слышен лучше в шуме. */
class SoundPreset(val id: Int, val name: String, val desc: String, val notes: List<SoundNote>, val square: Boolean = false)

data class SoundCfg(val on: Boolean = true, val id: Int = 0, val volume: Int = 100)

/** Звуки скана: 10 своих (высокие, средние, низкие, двойные, тройной, восходящий, нисходящий, резкий) + прежний системный. */
object ScanSounds {
    val presets = listOf(
        SoundPreset(0, "Стандартный", "Прежний гудок телефона", emptyList()),
        SoundPreset(1, "Высокий", "Короткий звонкий писк", listOf(SoundNote(2700, 90))),
        SoundPreset(2, "Средний", "Ровный писк средней высоты", listOf(SoundNote(1800, 110))),
        SoundPreset(3, "Низкий", "Глухой короткий гудок", listOf(SoundNote(900, 130))),
        SoundPreset(4, "Двойной высокий", "Два быстрых высоких писка", listOf(SoundNote(2700, 70, 60), SoundNote(2700, 70))),
        SoundPreset(5, "Двойной средний", "Два средних писка", listOf(SoundNote(1800, 80, 60), SoundNote(1800, 80))),
        SoundPreset(6, "Двойной низкий", "Два низких гудка", listOf(SoundNote(1000, 90, 70), SoundNote(1000, 90))),
        SoundPreset(7, "Восходящий", "Два тона вверх: ниже → выше", listOf(SoundNote(1400, 80), SoundNote(2200, 100))),
        SoundPreset(8, "Нисходящий", "Два тона вниз: выше → ниже", listOf(SoundNote(2200, 80), SoundNote(1400, 100))),
        SoundPreset(9, "Тройной", "Три очень быстрых высоких писка", listOf(SoundNote(2400, 45, 40), SoundNote(2400, 45, 40), SoundNote(2400, 45))),
        SoundPreset(10, "Резкий громкий", "Пронзительный сигнал, слышен в шумном складе", listOf(SoundNote(3200, 160)), square = true)
    )

    /** Звук «ошибка / не найдено» для своих звуков: низкий двойной, чтобы не спутать с успехом. */
    private val error = SoundPreset(-1, "Ошибка", "", listOf(SoundNote(420, 120, 60), SoundNote(300, 190)), square = true)

    /** Сигнал «Регистра»: три высоких и низкие тоны по очереди, не похож на звуки скана. */
    private val registerSound = SoundPreset(-2, "Регистр", "", listOf(
        SoundNote(3000, 150, 40), SoundNote(1500, 150, 40), SoundNote(3000, 150, 40), SoundNote(1500, 250)
    ), square = true)

    /** Играет и при выключенном звуке скана: это напоминание, его ставят специально. */
    fun register() {
        try { play(registerSound, cfg().volume) } catch (e: Throwable) { ScanFeedback.systemBeep(false) }
    }

    private const val SR = 44100
    private var app: Context? = null
    @Volatile private var cached: SoundCfg? = null
    private val pcmCache = HashMap<Int, ShortArray>()
    private val main = Handler(Looper.getMainLooper())

    fun init(ctx: Context) { app = ctx.applicationContext }

    private fun sp(ctx: Context) = ctx.applicationContext.getSharedPreferences("scan_sound", Context.MODE_PRIVATE)

    fun cfg(): SoundCfg {
        cached?.let { return it }
        val c = app ?: return SoundCfg()
        val s = sp(c)
        return SoundCfg(s.getBoolean("on", true), s.getInt("id", 0), s.getInt("vol", 100)).also { cached = it }
    }

    fun save(ctx: Context, c: SoundCfg) {
        cached = c
        sp(ctx).edit().putBoolean("on", c.on).putInt("id", c.id).putInt("vol", c.volume).apply()
    }

    private fun pcm(p: SoundPreset): ShortArray = synchronized(pcmCache) {
        pcmCache.getOrPut(p.id) {
            val total = p.notes.sumOf { (it.ms + it.gapMs) * SR / 1000 }
            val out = ShortArray(total)
            var pos = 0
            for (n in p.notes) {
                val len = n.ms * SR / 1000
                val fade = (SR * 4 / 1000).coerceAtMost(len / 2) // 4 мс плавного входа/выхода — без щелчков
                for (i in 0 until len) {
                    val w = sin(2.0 * PI * n.hz * i / SR)
                    var v = if (p.square) (if (w >= 0) 0.55 else -0.55) else w * 0.9
                    if (i < fade) v *= i.toDouble() / fade
                    if (i >= len - fade) v *= (len - i).toDouble() / fade
                    out[pos + i] = (v * 32767).roundToInt().toShort()
                }
                pos += len + n.gapMs * SR / 1000
            }
            out
        }
    }

    private fun play(p: SoundPreset, volume: Int) {
        val data = pcm(p)
        val bytes = data.size * 2
        val track = AudioTrack.Builder()
            .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build())
            .setAudioFormat(AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT).setSampleRate(SR).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
            .setBufferSizeInBytes(bytes)
            .setTransferMode(AudioTrack.MODE_STATIC)
            .build()
        track.write(data, 0, data.size)
        track.setVolume((volume / 100f).coerceIn(0.05f, 1f))
        track.play()
        // освобождаем после конца звука
        main.postDelayed({ try { track.release() } catch (e: Exception) { } }, (data.size * 1000L / SR) + 150L)
    }

    /** Свой звук для скана. false — не получилось (тогда вызывающий играет системный). */
    fun playFor(c: SoundCfg, ok: Boolean): Boolean {
        val p = if (ok) presets.firstOrNull { it.id == c.id } else error
        if (p == null || p.notes.isEmpty()) return false
        return try { play(p, c.volume); true } catch (e: Throwable) { false }
    }

    fun preview(id: Int, volume: Int, ok: Boolean = true) {
        val c = SoundCfg(true, id, volume)
        if (!playFor(c, ok)) {
            // «Стандартный»: прежний сигнал
            ScanFeedback.systemBeep(ok)
        }
    }
}

@Composable
fun ScanSoundSettings(onBack: () -> Unit) {
    val ctx = LocalContext.current
    BackHandler(onBack = onBack)
    var cfg by remember { mutableStateOf(ScanSounds.cfg()) }
    fun upd(n: SoundCfg) { cfg = n; ScanSounds.save(ctx, n) }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp)) {
        Text("Звук скана", style = MaterialTheme.typography.headlineMedium)
        Spacer(Modifier.height(8.dp))
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Звук при сканировании", style = MaterialTheme.typography.titleMedium)
                Text("Выключатель: без звука", style = MaterialTheme.typography.bodySmall)
            }
            Switch(checked = cfg.on, onCheckedChange = { upd(cfg.copy(on = it)) })
        }
        Spacer(Modifier.height(8.dp))
        Row {
            Text("Громкость звука", style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
            Text("${cfg.volume}%", style = MaterialTheme.typography.bodyMedium)
        }
        Slider(
            value = cfg.volume.toFloat(), valueRange = 10f..100f,
            onValueChange = { upd(cfg.copy(volume = (it / 5).roundToInt() * 5)) },
            onValueChangeFinished = { ScanSounds.preview(cfg.id, cfg.volume) }
        )
        Text("Ещё громче — кнопками громкости телефона (громкость «Медиа»).", style = MaterialTheme.typography.bodySmall)
        Spacer(Modifier.height(8.dp))
        Text("Выберите звук (нажатие — прослушать)", style = MaterialTheme.typography.titleSmall)
        ScanSounds.presets.forEach { p ->
            Row(
                Modifier.fillMaxWidth().clickable { upd(cfg.copy(id = p.id)); ScanSounds.preview(p.id, cfg.volume) }.padding(vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                RadioButton(selected = cfg.id == p.id, onClick = { upd(cfg.copy(id = p.id)); ScanSounds.preview(p.id, cfg.volume) })
                Column(Modifier.weight(1f)) {
                    Text(if (p.id == 0) p.name else "${p.id}. ${p.name}", style = MaterialTheme.typography.titleSmall)
                    Text(p.desc, style = MaterialTheme.typography.bodySmall)
                }
            }
        }
        Spacer(Modifier.height(8.dp))
        OutlinedButton(onClick = { ScanSounds.preview(cfg.id, cfg.volume, ok = false) }, modifier = Modifier.fillMaxWidth()) {
            Text("Прослушать звук ошибки («не найдено»)")
        }
    }
}
