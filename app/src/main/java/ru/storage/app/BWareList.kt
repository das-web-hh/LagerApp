package ru.storage.app

import android.content.Context
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.google.firebase.firestore.FirebaseFirestore
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** Список приёмов B-Ware: на телефоне и копия в Firebase (той же коллекции bware_drafts). */
object BWareList {
    /** JSON каждого приёма, новые сверху. */
    val items = mutableStateListOf<String>()
    private var owner: String? = null
    /** false — облачный список ещё не прочитан (после переустановки): его нельзя перезаписывать */
    private var cloudSafe = false

    private fun key() = Session.login.lowercase().ifBlank { "admin" }.replace('/', '_')
    private fun file(ctx: Context) = File(ctx.filesDir, "bware_list_${key()}.json")
    private fun doc() = FirebaseFirestore.getInstance().collection("bware_drafts").document(key() + "_list")

    private fun idOf(json: String) = JSONObject(json).optString("id")

    private fun addMissing(array: String) {
        val a = JSONArray(array)
        val known = items.map { idOf(it) }.toHashSet()
        for (i in 0 until a.length()) a.getString(i).let { if (idOf(it) !in known) items.add(it) }
    }

    suspend fun load(ctx: Context) {
        if (owner != key()) { owner = key(); items.clear(); cloudSafe = false }
        val f = file(ctx)
        if (f.exists()) {
            try { addMissing(f.readText()); cloudSafe = true } catch (e: Exception) { }
        }
        if (!cloudSafe) {
            try {
                val snap = doc().get().awaitIt()
                snap.getString("json")?.let { addMissing(it) }
                cloudSafe = true
                persist()
            } catch (e: Exception) { }
        }
    }

    private fun persist() {
        val ctx = BWareDraft.app ?: return
        val json = JSONArray(items.toList()).toString()
        try { file(ctx).writeText(json) } catch (e: Exception) { }
        if (cloudSafe) try {
            doc().set(hashMapOf<String, Any>("json" to json, "updatedAt" to System.currentTimeMillis()))
        } catch (e: Exception) { }
    }

    /** Записать открытый приём в его строку списка. */
    fun saveCurrent() {
        val id = BWareHolder.id
        if (id.isBlank() || owner != key()) return
        val json = BWareDraft.snapshot("recv")
        val i = items.indexOfFirst { idOf(it) == id }
        if (i < 0) items.add(0, json) else if (items[i] != json) items[i] = json else return
        persist()
    }

    fun addNew() {
        saveCurrent()
        BWareHolder.clear()
        BWareHolder.id = newBwCode()
        BWareHolder.created = System.currentTimeMillis()
        saveCurrent()
        BWareHolder.editing = true
    }

    fun open(json: String) {
        saveCurrent()
        BWareHolder.clear()
        BWareDraft.apply("recv", json)
        BWareHolder.step = 0
        BWareHolder.editing = true
    }

    fun remove(json: String) {
        val id = idOf(json)
        items.removeAll { idOf(it) == id }
        if (BWareHolder.id == id) BWareHolder.clear()
        persist()
    }
}

/** Первое окно «Приём B-Ware»: кнопка «Добавить» и список приёмов. */
@Composable
fun BWareListScreen(onBack: () -> Unit) {
    val ctx = LocalContext.current.applicationContext
    var ready by remember { mutableStateOf(false) }
    var delete by remember { mutableStateOf<String?>(null) }
    BackHandler { onBack() }
    LaunchedEffect(Unit) {
        BWareDraft.app = ctx
        BWareList.load(ctx)
        // незаконченный приём (в том числе начатый до этого обновления) тоже попадает в список
        BWareDraft.restoreIfEmpty(ctx, "recv")
        val h = BWareHolder
        if (h.id.isBlank() && (h.rows.isNotEmpty() || h.sender.isNotBlank() || h.order.isNotBlank() ||
                h.truck.isNotBlank() || h.trailer.isNotBlank() || h.photos.isNotEmpty())) {
            h.id = newBwCode()
            h.created = System.currentTimeMillis()
        }
        BWareList.saveCurrent()
        ready = true
    }

    Column(Modifier.fillMaxSize().padding(horizontal = 16.dp, vertical = 8.dp)) {
        Text("Приём B-Ware", style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(vertical = 8.dp))
        Button(onClick = { BWareList.addNew() }, enabled = ready, modifier = Modifier.fillMaxWidth().height(52.dp)) {
            Text("+ Добавить")
        }
        LazyColumn(Modifier.weight(1f).padding(top = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            items(BWareList.items.toList()) { json ->
                val j = JSONObject(json)
                Card(Modifier.fillMaxWidth().clickable(enabled = ready) { BWareList.open(json) }) {
                    Row(Modifier.padding(start = 14.dp, top = 8.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(j.optString("sender").ifBlank { "Без отправителя" }, style = MaterialTheme.typography.titleMedium)
                            Text("Заказ: " + j.optString("order").ifBlank { "—" } + " · позиций: " + (j.optJSONArray("rows")?.length() ?: 0))
                            Text(
                                listOf(j.optString("truck"), j.optString("trailer")).filter { it.isNotBlank() }.joinToString(" / ").ifBlank { "—" } +
                                    (if (j.optLong("created") > 0) " · " + fmtTime(j.optLong("created")) else ""),
                                style = MaterialTheme.typography.bodySmall
                            )
                        }
                        TextButton(onClick = { delete = json }) { Text("✕") }
                    }
                }
            }
        }
    }

    delete?.let { json ->
        AlertDialog(
            onDismissRequest = { delete = null },
            title = { Text("Удалить приём?") },
            text = { Text("Строка и список товаров в ней будут удалены.") },
            confirmButton = { Button(onClick = { BWareList.remove(json); delete = null }) { Text("Удалить") } },
            dismissButton = { TextButton(onClick = { delete = null }) { Text("Отмена") } }
        )
    }
}
