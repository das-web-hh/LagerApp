package ru.storage.app

import android.content.Context
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.TextButton
import androidx.compose.ui.window.DialogProperties
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupProperties
import kotlinx.coroutines.Job
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min

/** Сколько миллисекунд круг-таймер ждёт, прежде чем принять товары палеты сам. */
const val PALLET_WAIT_MS = 20_000L

/** Что было на палете, когда мы её в последний раз приняли: код, время, дата прихода (с сайта), строки «артикул|срок|партия → количество». */
class PalletSnap(val code: String, val t: Long, val arrival: Long?, val lines: Map<String, Double>)

/**
 * Память палет на телефоне: последнее принятое состояние каждой палеты, 10 дней.
 * По ней отличаем «та же палета, на неё что-то добавили» от «палета освободилась и заполнена заново».
 */
object PalletMemory {
    const val KEEP_DAYS = 10
    private val snaps = LinkedHashMap<String, PalletSnap>()
    private var loaded = false

    private fun file(ctx: Context) = File(ctx.applicationContext.filesDir, "pallet_memory.json")

    @Synchronized
    private fun ensure(ctx: Context) {
        if (loaded) return
        loaded = true
        try {
            val f = file(ctx)
            if (f.exists()) {
                val a = JSONArray(f.readText())
                for (i in 0 until a.length()) {
                    val o = a.getJSONObject(i)
                    val lo = o.getJSONObject("l")
                    val m = LinkedHashMap<String, Double>()
                    for (k in lo.keys()) m[k] = lo.optDouble(k)
                    snaps[o.optString("c")] = PalletSnap(o.optString("c"), o.optLong("t"), if (o.isNull("a")) null else o.optLong("a"), m)
                }
            }
        } catch (e: Exception) { }
        purge()
    }

    private fun purge() {
        val min = System.currentTimeMillis() - KEEP_DAYS * 86_400_000L
        snaps.values.removeAll { it.t < min }
    }

    @Synchronized
    fun get(ctx: Context, code: String): PalletSnap? { ensure(ctx); purge(); return snaps[code.trim()] }

    @Synchronized
    fun others(ctx: Context, code: String): List<PalletSnap> { ensure(ctx); return snaps.values.filter { it.code != code.trim() } }

    @Synchronized
    fun put(ctx: Context, s: PalletSnap) {
        ensure(ctx)
        snaps[s.code.trim()] = s
        purge()
        try {
            val arr = JSONArray()
            for (x in snaps.values) {
                val l = JSONObject()
                for ((k, v) in x.lines) l.put(k, v)
                arr.put(JSONObject().put("c", x.code).put("t", x.t).put("a", x.arrival ?: JSONObject.NULL).put("l", l))
            }
            val f = file(ctx)
            val tmp = File(f.parentFile, f.name + ".tmp")
            tmp.writeText(arr.toString())
            if (!tmp.renameTo(f)) { f.writeText(arr.toString()); tmp.delete() }
        } catch (e: Exception) { }
    }
}

/**
 * Решение по палете: что добавить в приём сейчас, каким станет «принятое состояние» палеты и нужен ли круг-таймер.
 * p — вероятность, что это та же палета (для проверки и отладки).
 */
class PalletPlan(val add: List<PalletLine>, val baseline: Map<String, Double>, val ring: Boolean, val p: Double)

/** Палета ждёт 20 секунд: за это время можно отменить; иначе товары добавятся сами. */
class PendingPallet(val info: PalletInfo, val plan: PalletPlan, val startedAt: Long) {
    var job: Job? = null
}

/** Догадка: та же палета (на неё добавили) или заполнена заново. Несколько независимых признаков складываются в одну оценку. */
object PalletGuess {
    private const val DAY = 86_400_000L
    private const val HALF_HOUR = 30 * 60_000L

    fun plan(info: PalletInfo, snap: PalletSnap?, others: List<PalletSnap>, now: Long): PalletPlan {
        val cur = LinkedHashMap<String, Double>()
        for (l in info.lines) cur[l.key] = (cur[l.key] ?: 0.0) + l.qty
        // палеты в памяти нет — всё новое
        if (snap == null) return PalletPlan(info.lines, cur, false, 0.0)

        // что прибавилось по сравнению с принятым состоянием
        fun delta(): List<PalletLine> {
            val out = ArrayList<PalletLine>()
            for (l in info.lines) {
                val diff = l.qty - (snap.lines[l.key] ?: 0.0)
                if (diff > 1e-6) out.add(l.copy(qty = diff))
            }
            return out
        }
        // «принято» никогда не уменьшается: убрали товар и вернули — второй раз не считаем
        val merged = LinkedHashMap<String, Double>()
        for ((k, v) in snap.lines) merged[k] = v
        for ((k, v) in cur) merged[k] = max(merged[k] ?: 0.0, v)

        // в тот же день: только новое, без вопросов
        if (ScanLog.dayKey(snap.t) == ScanLog.dayKey(now)) return PalletPlan(delta(), merged, false, 1.0)

        val overlap = snap.lines.keys.count { it in cur }
        // ни одного общего товара — это уже другая загрузка палеты, принимаем всё
        if (overlap == 0) return PalletPlan(info.lines, cur, false, 0.0)

        val p = sameProb(cur, info.arrival, snap, others, now)
        if (p >= 0.5) {
            val d = delta()
            if (d.isNotEmpty()) return PalletPlan(d, merged, true, p)
            // нового нет: если почти уверены, что это та же палета, — ничего; иначе предлагаем принять всё
            if (p >= 0.85) return PalletPlan(emptyList(), merged, false, p)
            return PalletPlan(info.lines, cur, true, p)
        }
        return PalletPlan(info.lines, cur, true, p)
    }

    private fun sigmoid(x: Double) = 1.0 / (1.0 + Math.exp(-x))

    /** Вероятность, что это та же палета. Признаки: совпавшие строки (редкие весят больше), пропавшие, объём прибавки, возраст, дата прихода. */
    fun sameProb(now: Map<String, Double>, arrival: Long?, snap: PalletSnap, others: List<PalletSnap>, tNow: Long): Double {
        val old = snap.lines
        if (old.isEmpty()) return 0.0
        val nOld = old.size
        val n = others.size
        var matched = 0; var more = 0; var less = 0; var missing = 0
        var ev = 0.0
        for ((k, q) in old) {
            val nq = now[k]
            when {
                nq == null -> missing++
                abs(nq - q) < 1e-6 -> {
                    matched++
                    val c = others.count { abs((it.lines[k] ?: -1.0) - q) < 1e-6 }
                    ev += (ln((n + 2.0) / (c + 1.0))).coerceIn(0.4, 2.5)
                }
                nq > q -> { more++; ev += 0.3 }
                else -> less++
            }
        }
        if (matched + more + less == 0) return 0.0
        val days = max(0.0, (tNow - snap.t).toDouble() / DAY)
        var z = 1.0 - 0.25 * max(0.0, days - 1.0) + min(ev, 6.0)
        z -= 4.0 * (missing + less) / nOld
        val oldUnits = old.values.sum()
        val added = now.entries.sumOf { max(0.0, it.value - (old[it.key] ?: 0.0)) }
        if (oldUnits > 0 && added / oldUnits > 1) z -= min(2.5, 0.6 * ln(added / oldUnits))
        val newLines = now.keys.count { it !in old }
        if (newLines.toDouble() / nOld > 1) z -= min(2.0, 0.5 * ln(newLines.toDouble() / nOld))
        val sa = snap.arrival
        if (arrival != null && sa != null) {
            if (arrival > sa + HALF_HOUR) z -= 4.0 else if (abs(arrival - sa) <= HALF_HOUR) z += 1.5
        } else if (arrival != null && arrival > snap.t + HALF_HOUR) z -= 4.0
        return sigmoid(z)
    }
}

/** Та же палета второй раз за день. Нажатие мимо окна ничего не добавляет и не закрывает его. */
@Composable
private fun PalletRepeatDialog(c: ManualCounter, info: PalletInfo, plan: PalletPlan) {
    AlertDialog(
        onDismissRequest = { c.answerRepeat(null) },
        properties = DialogProperties(dismissOnClickOutside = false),
        title = { Text("Палета уже сканирована") },
        text = {
            Text(
                "Палета ${info.code} сегодня уже добавлена. Добавить её содержимое ещё раз? Позиций на палете: ${info.lines.size}." +
                    if (plan.add.isNotEmpty()) " С прошлого раза на ней появилось новое: ${plan.add.size}." else ""
            )
        },
        confirmButton = {
            Column(horizontalAlignment = Alignment.End) {
                Button(onClick = { c.answerRepeat(null) }) { Text("Не добавлять") }
                if (plan.add.isNotEmpty()) TextButton(onClick = { c.answerRepeat(plan) }) { Text("Только новое") }
                TextButton(onClick = { c.answerRepeat(PalletPlan(info.lines, plan.baseline, false, 1.0)) }) { Text("Добавить ещё раз") }
            }
        }
    )
}

/**
 * Круг-таймер над списком: кольцо уходит против часовой стрелки за 20 секунд, в середине круглая кнопка «✕» (отмена).
 * Без текста. Работа с остальными сканами не останавливается; если палет несколько, показывается первая, рядом — число.
 */
@Composable
fun PalletPendingUi(c: ManualCounter) {
    c.repeatPallets.firstOrNull()?.let { (info, plan) -> PalletRepeatDialog(c, info, plan) }
    val p = c.pallets.firstOrNull() ?: return
    var progress by remember(p) { mutableStateOf(1f) }
    LaunchedEffect(p) {
        while (true) {
            val left = PALLET_WAIT_MS - (System.currentTimeMillis() - p.startedAt)
            progress = (left.toFloat() / PALLET_WAIT_MS).coerceIn(0f, 1f)
            if (left <= 0) break
            withFrameNanos { }
        }
    }
    val ring = MaterialTheme.colorScheme.primary
    val track = MaterialTheme.colorScheme.outlineVariant
    Popup(
        alignment = Alignment.TopCenter,
        offset = IntOffset(0, 330),
        properties = PopupProperties(focusable = false)
    ) {
        Box(Modifier.size(76.dp), contentAlignment = Alignment.Center) {
            Surface(shape = CircleShape, color = MaterialTheme.colorScheme.surface, shadowElevation = 8.dp, modifier = Modifier.size(76.dp)) {}
            Canvas(Modifier.size(68.dp)) {
                val w = 5.dp.toPx()
                val inset = w / 2
                val d = Size(size.width - w, size.height - w)
                drawArc(track, 0f, 360f, false, Offset(inset, inset), d, style = Stroke(w))
                // от верха по часовой стрелке остаётся дуга длиной progress: её конец уходит против часовой и приходит к началу
                drawArc(ring, -90f, 360f * progress, false, Offset(inset, inset), d, style = Stroke(w, cap = StrokeCap.Round))
            }
            Surface(
                shape = CircleShape, color = MaterialTheme.colorScheme.errorContainer,
                modifier = Modifier.size(46.dp).clickable { c.cancelPallet(p) }
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Text("✕", color = MaterialTheme.colorScheme.onErrorContainer, fontSize = 22.sp)
                }
            }
            if (c.pallets.size > 1) {
                Text(
                    "+" + (c.pallets.size - 1), fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.align(Alignment.TopEnd)
                )
            }
        }
    }
}
