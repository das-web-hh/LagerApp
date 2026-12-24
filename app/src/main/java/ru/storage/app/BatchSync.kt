package ru.storage.app

import android.content.Context
import android.widget.Toast
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.Query
import com.google.firebase.firestore.SetOptions
import kotlinx.coroutines.*
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Копия каждой партии «Приём по имени» в Firestore (коллекция batches): админ видит, кто что считает,
 * и может восстановить потерянную. Записи не удаляются — это история.
 */
object BatchSync {
    private val col get() = FirebaseFirestore.getInstance().collection("batches")
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val last = HashMap<String, String>()
    private var started = false
    var error by mutableStateOf("")

    fun now(): String = SimpleDateFormat("dd.MM HH:mm", Locale.GERMANY).format(Date())

    /** Вызывается при запуске. Старые незаконченные партии из черновиков тоже уходят в базу. */
    fun start() {
        if (started) return
        started = true
        scope.launch {
            while (true) {
                for (job in AutoReceiveHolder.jobs.toList()) {
                    try {
                        push(job)
                    } catch (e: Exception) {
                        error = e.message ?: "Нет связи с базой"
                    }
                }
                delay(5000)
            }
        }
    }

    private suspend fun push(job: AutoJob) {
        val me = Session.user ?: return
        if (!job.nameMode || job.saved || job.running || job.items.isEmpty()) return
        if (job.createdBy.isEmpty()) {
            job.createdBy = job.handFrom.ifEmpty { me.login }
            job.createdByName = Live.users.firstOrNull { it.login == job.createdBy }?.name ?: me.name
            job.flushDraft()
        }
        val json = job.draftJson()
        val key = me.login + json
        if (last[job.bid] == key) return
        val ref = col.document(job.bid)
        val cur = try { ref.get().awaitIt() } catch (e: Exception) { null }
        // партию уже забрал другой: его данные не затираем (локальную копию не трогаем)
        val holder = cur?.getString("holder")
        if (holder != null && holder != me.login && cur?.getString("status") != "sent") return
        val m = base(job, me, "counting", json)
        if (cur != null && !cur.exists()) m["log"] = FieldValue.arrayUnion("${now()} в работе: ${me.name}")
        write(job.bid, m)
        last[job.bid] = key
    }

    private fun base(job: AutoJob, me: AppUser, status: String, json: String): HashMap<String, Any> = hashMapOf(
        "holder" to me.login, "holderName" to me.name, "status" to status,
        "createdBy" to job.createdBy, "createdByName" to job.createdByName,
        "title" to (job.sender.takeIf { it.isNotBlank() && it != "none" } ?: job.file.name).take(120),
        "total" to job.items.size, "counted" to job.items.count { it.fact.isNotBlank() },
        "data" to Handoff.pack(json), "updatedAt" to System.currentTimeMillis()
    )

    private fun write(id: String, m: Map<String, Any>) {
        col.document(id).set(m, SetOptions.merge()).addOnFailureListener { error = it.message ?: "Не записано" }
    }

    /** Отправлена, сохранена или удалена. */
    fun mark(job: AutoJob, status: String, note: String) {
        val me = Session.user ?: return
        if (!job.nameMode || job.items.isEmpty()) return
        if (job.createdBy.isEmpty()) {
            job.createdBy = job.handFrom.ifEmpty { me.login }
            job.createdByName = me.name
        }
        val m = base(job, me, status, job.draftJson())
        m["log"] = FieldValue.arrayUnion("${now()} $note")
        write(job.bid, m)
        last.remove(job.bid)
    }

    fun listen(cb: (List<Map<String, Any>>) -> Unit) =
        col.orderBy("updatedAt", Query.Direction.DESCENDING).limit(200).addSnapshotListener { s, e ->
            if (e != null) error = e.message ?: "Нет доступа"
            if (s != null) cb(s.documents.map { (it.data ?: emptyMap<String, Any>()) + ("id" to it.id) })
        }

    /** Админ забирает партию себе. */
    fun take(ctx: Context, data: String): String? {
        val me = Session.user ?: return "Нет входа"
        return try {
            val job = Handoff.open(ctx, JSONObject(Handoff.unpack(data)))
            mark(job, "counting", "забрал администратор: ${me.name}")
            null
        } catch (e: Exception) {
            "Не удалось открыть партию"
        }
    }
}

/** Кнопка и список «Все партии» — только для админа. */
@Composable
fun AdminBatches() {
    val ctx = LocalContext.current
    val me = Session.user ?: return
    if (!me.isAdmin) return
    var show by remember { mutableStateOf(false) }
    var list by remember { mutableStateOf(emptyList<Map<String, Any>>()) }
    OutlinedButton(onClick = { show = !show }, modifier = Modifier.fillMaxWidth()) {
        Text(if (show) "Скрыть все партии" else "Все партии сотрудников")
    }
    if (!show) return
    DisposableEffect(Unit) {
        val reg = BatchSync.listen { list = it }
        onDispose { reg.remove() }
    }
    if (BatchSync.error.isNotEmpty()) Text(BatchSync.error, color = MaterialTheme.colorScheme.error)
    if (list.isEmpty()) Text("Пока нет партий")
    list.forEach { d ->
        val status = d["status"] as? String ?: ""
        val word = when (status) { "saved" -> "сохранена"; "sent" -> "передана, не принята"; "removed" -> "удалена"; else -> "считает" }
        Card(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
            Column(Modifier.padding(12.dp)) {
                Text("${d["title"]}", style = MaterialTheme.typography.titleSmall)
                Text("${d["holderName"]}: $word · посчитано ${d["counted"]} из ${d["total"]}")
                Text("Создал: ${d["createdByName"]}", style = MaterialTheme.typography.bodySmall)
                (d["log"] as? List<*>)?.forEach { Text("$it", style = MaterialTheme.typography.bodySmall) }
                if (status != "saved" && AutoReceiveHolder.jobs.none { it.bid == d["id"] }) TextButton(onClick = {
                    val err = BatchSync.take(ctx, d["data"] as? String ?: "")
                    Toast.makeText(ctx.applicationContext, err ?: "Партия у вас в «Приёме по имени»", Toast.LENGTH_LONG).show()
                }) { Text("Забрать себе") }
            }
        }
    }
}
