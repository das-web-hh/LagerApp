package ru.storage.app

import android.content.Context
import android.util.Base64
import android.widget.Toast
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.UUID
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

/**
 * Передача партии «Приём по имени» коллеге через чат. Партия (список и посчитанное) сжимается и идёт
 * обычными сообщениями чата, поэтому правила Firestore менять не нужно. Сам файл накладной не передаётся.
 */
object Handoff {
    private val PART = Regex("#H:([0-9a-f-]+):(\\d+)/(\\d+):([A-Za-z0-9+/=]+)")
    private const val TAKEN = "✅ Принял задачу #"

    fun match(text: String): MatchResult? = PART.find(text)

    fun isTaken(id: String): Boolean = Live.msgs.any { it.text == TAKEN + id }

    /** null — отправлено (партия убрана у отправителя), иначе причина отказа. */
    suspend fun send(ctx: Context, me: AppUser, peer: AppUser, job: AutoJob): String? {
        if (job.running || job.saving || job.saved || job.items.isEmpty()) return "Дождитесь конца распознавания"
        val o = JSONObject(job.draftJson())
        val extra = withContext(Dispatchers.IO) {
            val db = ProductDb.get(ctx)
            val dn = job.file.driveName.ifBlank { Media.importFile(ctx, File(job.file.path), db, "IN").orEmpty() }
            if (dn.isNotBlank()) Media.uploadPending(ctx, db)
            dn to job.docHash()
        }
        o.put("dn", extra.first).put("h", extra.second).put("hf", me.login).remove("path")
        val title = job.sender.takeIf { it.isNotBlank() && it != "none" } ?: job.file.name
        sendPacked(me, peer, o.toString(), title, job.items.size)?.let { return it }
        job.sent = true
        BatchSync.mark(job, "sent", "${me.name} передал: ${peer.name}")
        AutoReceiveHolder.remove(job) // чтобы одну поставку не сохранили дважды
        return null
    }

    /** Партия (JSON) сообщениями чата; получатель видит карточку с кнопкой «Принять». null — отправлено. */
    fun sendPacked(me: AppUser, peer: AppUser, json: String, title: String, count: Int): String? {
        val chunks = pack(json).chunked(1700)
        if (chunks.size > 20) return "Партия слишком большая для передачи"
        val id = UUID.randomUUID().toString()
        chunks.forEachIndexed { i, c ->
            val head = "📦 Задача «Приём по имени»: ${title.take(60)} · позиций $count"
            if (!Chat.send(me, peer, "$head\n#H:$id:${i + 1}/${chunks.size}:$c")) return "Чат не принял сообщение"
        }
        return null
    }

    fun pack(text: String): String {
        val bytes = ByteArrayOutputStream()
        GZIPOutputStream(bytes).use { it.write(text.toByteArray()) }
        return Base64.encodeToString(bytes.toByteArray(), Base64.NO_WRAP)
    }

    fun unpack(data: String): String =
        GZIPInputStream(ByteArrayInputStream(Base64.decode(data, Base64.NO_WRAP))).use { String(it.readBytes()) }

    /** Открыть партию из снимка на этом телефоне. */
    fun open(ctx: Context, o: JSONObject): AutoJob {
        val app = ctx.applicationContext
        val bid = o.optString("bid")
        AutoReceiveHolder.jobs.firstOrNull { it.bid == bid }?.let { return it }
        val name = o.getString("name").replace('/', '_')
        val id = bid.ifEmpty { UUID.randomUUID().toString() }
        val file = File(app.filesDir, "handoff/$id/$name")
        file.parentFile?.mkdirs()
        file.writeText(o.optString("h")) // вместо накладной: она уже на Диске у отправителя
        val job = AutoJob(app, IncomingFile(name, file.path, o.optString("dn")), true)
        job.applyDraft(o)
        job.draftId = id
        AutoReceiveHolder.jobs.add(job)
        job.flushDraft()
        return job
    }

    /** again — восстановить уже принятую (потерянную) задачу из сообщений чата. */
    fun accept(ctx: Context, me: AppUser, peer: AppUser, id: String, again: Boolean = false): String? {
        if (isTaken(id) && !again) return "Задачу уже приняли"
        val parts = Live.msgs.mapNotNull { match(it.text) }.filter { it.groupValues[1] == id }
            .associate { it.groupValues[2].toInt() to it.groupValues[4] }
        val total = Live.msgs.mapNotNull { match(it.text) }.firstOrNull { it.groupValues[1] == id }?.groupValues?.get(3)?.toInt()
        if (total == null || parts.size < total) return "Задача ещё не дошла полностью"
        return try {
            val o = JSONObject(unpack((1..total).joinToString("") { parts.getValue(it) }))
            val job = open(ctx, o)
            BatchSync.mark(job, "counting", if (again) "восстановил из чата: ${me.name}" else "принял: ${me.name}")
            Chat.send(me, peer, TAKEN + id)
            null
        } catch (e: Exception) {
            "Не удалось открыть задачу"
        }
    }

    /** Партия сохранена тем, кому её передали: отправителю приходит, кто доделал. */
    fun finished(job: AutoJob) {
        val me = Session.user ?: return
        BatchSync.mark(job, "saved", "сохранил в базу: ${me.name}")
        val from = Live.users.firstOrNull { it.login == job.handFrom && it.login != me.login } ?: return
        Chat.send(me, from, "🏁 Задачу «Приём по имени» доделал: ${me.name} (${job.file.name.take(80)})")
    }
}

/** Кнопка под партией в «Приёме по имени». */
@Composable
fun HandoffButton(job: AutoJob) {
    val ctx = LocalContext.current
    val me = Session.user ?: return
    val scope = rememberCoroutineScope()
    var pick by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    if (job.saved) return
    OutlinedButton(onClick = { pick = true }, enabled = !busy && !job.running, modifier = Modifier.fillMaxWidth()) {
        Text("Передать сотруднику")
    }
    if (pick) AlertDialog(
        onDismissRequest = { pick = false },
        title = { Text("Кому передать?") },
        text = {
            Column {
                Text("Партия уйдёт из вашего списка.", style = MaterialTheme.typography.bodySmall)
                Live.users.filter { it.login != me.login }.forEach { u ->
                    TextButton(onClick = {
                        pick = false
                        busy = true
                        scope.launch {
                            val err = try { Handoff.send(ctx, me, u, job) } catch (e: Exception) { "Не отправлено" }
                            busy = false
                            Toast.makeText(ctx.applicationContext, err ?: "Отправлено: ${u.name}", Toast.LENGTH_LONG).show()
                        }
                    }) { Text(u.name) }
                }
            }
        },
        confirmButton = { TextButton(onClick = { pick = false }) { Text("Отмена") } }
    )
}

/** Сообщение чата с задачей. */
@Composable
fun HandoffCard(m: ChatMsg, part: MatchResult, me: AppUser, peer: AppUser) {
    val ctx = LocalContext.current
    if (part.groupValues[2] != "1") return
    val id = part.groupValues[1]
    val taken = Handoff.isTaken(id)
    Surface(shape = RoundedCornerShape(18.dp), color = MaterialTheme.colorScheme.surfaceVariant) {
        Column(Modifier.widthIn(max = 290.dp).padding(12.dp)) {
            Text(m.text.substringBefore('\n'))
            Button(
                onClick = {
                    val err = Handoff.accept(ctx, me, peer, id, again = taken)
                    Toast.makeText(ctx.applicationContext, err ?: "Задача в «Приём по имени»", Toast.LENGTH_LONG).show()
                },
                enabled = !taken || m.from == me.login || me.isAdmin
            ) { Text(if (taken && (m.from == me.login || me.isAdmin)) "Восстановить" else if (taken) "Принято" else if (m.from == me.login) "Вернуть себе" else "Принять") }
        }
    }
}
