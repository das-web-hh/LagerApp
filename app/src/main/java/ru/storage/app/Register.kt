package ru.storage.app

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.FirebaseFirestoreException
import com.google.firebase.firestore.MetadataChanges
import com.google.firebase.firestore.QuerySnapshot
import com.google.firebase.firestore.ListenerRegistration
import com.google.firebase.firestore.SetOptions
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/** Строка «Регистра»: товар (productId пуст — код, которого нет в базе) и все его штрих-коды. */
data class RegEntry(val productId: String, val name: String, val article: String, val codes: List<String>)

/**
 * «Регистр» — напоминатель: товары, которые числятся в базе, а по факту их меньше.
 * Пока регистр активирован, каждый скан в приложении (камера, внешний сканер, палета) сверяется со списком.
 * Совпало — особый сигнал и подсказка с названием; не совпало — тишина.
 * Список и «включён / выключен» общие для всех пользователей (коллекция register в базе); на телефоне лежит копия.
 */
object Register {
    /** Открыто окно «Регистр»: сканы добавляются в список, сигнал не нужен. */
    @Volatile var editing = false

    private val main = Handler(Looper.getMainLooper())

    /** Растёт, когда список или «включён» пришли из базы: открытое окно перечитывает их. */
    var version by mutableIntStateOf(0)
        private set
    /** Непусто — общий список сейчас не работает, виден только список этого телефона. */
    var syncError by mutableStateOf("")
        private set

    private const val STATE = "_state"
    private var reg: ListenerRegistration? = null
    private fun col() = FirebaseFirestore.getInstance().collection("register")

    private fun docId(e: RegEntry) = e.productId.ifEmpty { "code_" + e.codes.firstOrNull().orEmpty() }.replace('/', '_')

    private fun data(e: RegEntry): HashMap<String, Any> = hashMapOf(
        "productId" to e.productId, "name" to e.name, "article" to e.article,
        // коды объединяются: двое могли добавить разные коды одного товара
        "codes" to if (e.codes.isEmpty()) emptyList<String>() else FieldValue.arrayUnion(*e.codes.toTypedArray()),
        "by" to Session.displayName, "addedAt" to System.currentTimeMillis()
    )

    /** Добавить или дополнить строку у всех. */
    fun share(e: RegEntry) { col().document(docId(e)).set(data(e), SetOptions.merge()) }

    /** Убрать строку у всех. */
    fun unshare(e: RegEntry) { col().document(docId(e)).delete() }

    /** Пока человек в приложении, общий список приходит из базы сам. */
    fun listen(ctx: Context) {
        unlisten()
        val app = ctx.applicationContext
        syncError = ""
        reg = col().addSnapshotListener(MetadataChanges.INCLUDE) { snap, err ->
            if (err != null) {
                syncError = if (err.code == FirebaseFirestoreException.Code.PERMISSION_DENIED)
                    "Общий список не работает: администратор должен опубликовать новые правила Firebase."
                else "Общий список пока недоступен."
                reg = null
                return@addSnapshotListener
            }
            if (snap != null) apply(app, snap)
        }
    }

    fun unlisten() {
        reg?.remove()
        reg = null
    }

    private fun apply(app: Context, snap: QuerySnapshot) {
        val shared = sp(app).getBoolean("shared", false)
        val cached = snap.metadata.isFromCache
        // пустой или неполный ответ из памяти телефона не должен стирать список
        if (cached && (!shared || snap.isEmpty)) return
        val state = snap.documents.firstOrNull { it.id == STATE }
        val docs = snap.documents.filter { it.id != STATE }
        if (!shared) {
            // первый раз: то, что уже было на этом телефоне, отправляем всем
            sp(app).edit().putBoolean("shared", true).apply()
            val known = docs.map { it.id }.toSet()
            val mine = load(app).filter { docId(it) !in known }
            mine.forEach { share(it) }
            if (state == null && isActive(app) && mine.isNotEmpty()) setActive(app, true)
            if (mine.isNotEmpty()) return   // придёт следующий снимок уже с ними
        }
        val items = docs.sortedByDescending { it.getLong("addedAt") ?: 0L }.map { d ->
            RegEntry(
                d.getString("productId").orEmpty(), d.getString("name").orEmpty(), d.getString("article").orEmpty(),
                (d.get("codes") as? List<*>)?.filterIsInstance<String>().orEmpty()
            )
        }
        var changed = false
        if (items != load(app)) { save(app, items); changed = true }
        val on = state?.getBoolean("active") ?: false
        if (on != isActive(app)) { sp(app).edit().putBoolean("active", on).apply(); changed = true }
        if (changed) version++
    }
    private var lastCode = ""
    private var lastAt = 0L
    private var soundAt = 0L

    private fun sp(ctx: Context) = ctx.applicationContext.getSharedPreferences("register", Context.MODE_PRIVATE)

    fun isActive(ctx: Context): Boolean = sp(ctx).getBoolean("active", false)

    /** Включить или выключить поиск у всех пользователей. */
    fun setActive(ctx: Context, on: Boolean) {
        sp(ctx).edit().putBoolean("active", on).apply()
        col().document(STATE).set(hashMapOf("active" to on, "by" to Session.displayName))
    }

    fun load(ctx: Context): List<RegEntry> = try {
        val a = JSONArray(sp(ctx).getString("items", "[]") ?: "[]")
        List(a.length()) { i ->
            val o = a.getJSONObject(i)
            val c = o.getJSONArray("codes")
            RegEntry(o.optString("id"), o.optString("name"), o.optString("article"), List(c.length()) { c.getString(it) })
        }
    } catch (e: Exception) {
        emptyList()
    }

    fun save(ctx: Context, items: List<RegEntry>) {
        val a = JSONArray()
        items.forEach {
            a.put(JSONObject().put("id", it.productId).put("name", it.name).put("article", it.article).put("codes", JSONArray(it.codes)))
        }
        sp(ctx).edit().putString("items", a.toString()).apply()
    }

    /** Строка списка для товара из базы: берём штрих-коды всех его названий (группы). */
    fun entryOf(db: ProductDb, p: Product): RegEntry {
        val codes = (listOf(p) + ProductGroups.membersOf(db, p)).map { it.barcode.trim() }.filter { it.isNotEmpty() }.distinct()
        return RegEntry(p.id, p.name, p.shownArticle, codes)
    }

    /** Любой скан в приложении. Можно вызывать из любого потока. */
    fun check(ctx: Context, raw: String) {
        val code = raw.trim()
        if (code.isEmpty() || editing || !isActive(ctx)) return
        val app = ctx.applicationContext
        val items = load(app)
        if (items.isEmpty()) return
        val hit = items.firstOrNull { e -> e.codes.any { sameBarcode(it, code) } }
        if (hit != null) { alert(app, code, hit.name); return }
        // этого кода в списке нет, но в базе он может принадлежать товару из списка (код добавили позже)
        Thread {
            try {
                val db = ProductDb.get(app)
                val p = db.findByBarcode(code) ?: return@Thread
                val ids = ProductGroups.membersOf(db, p).map { it.id } + p.id
                val e = items.firstOrNull { it.productId.isNotEmpty() && it.productId in ids }
                if (e != null) alert(app, code, e.name)
            } catch (e: Exception) {
            }
        }.start()
    }

    private fun alert(app: Context, code: String, name: String) {
        main.post {
            val now = System.currentTimeMillis()
            // один и тот же скан проходит через несколько мест приложения — сигнал один
            if (code == lastCode && now - lastAt < 2000) return@post
            lastCode = code
            lastAt = now
            // небольшая пауза, чтобы не слиться с обычным гудком скана
            if (now - soundAt > 1200) {
                soundAt = now
                main.postDelayed({ ScanSounds.register() }, 450)
            }
            try { Toast.makeText(app, "РЕГИСТР: $name", Toast.LENGTH_LONG).show() } catch (e: Exception) { }
        }
    }
}

@Composable
fun RegisterScreen(prefs: Prefs, onBack: () -> Unit) {
    val ctx = LocalContext.current
    val db = remember { ProductDb.get(ctx) }
    val scope = rememberCoroutineScope()
    val list = remember { mutableStateListOf<RegEntry>().also { it.addAll(Register.load(ctx)) } }
    var active by remember { mutableStateOf(Register.isActive(ctx)) }
    var query by remember { mutableStateOf("") }
    var results by remember { mutableStateOf<List<Product>>(emptyList()) }
    var scanning by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf("") }

    fun persist() = Register.save(ctx, list.toList())

    // изменения других пользователей видны сразу
    LaunchedEffect(Register.version) {
        list.clear(); list.addAll(Register.load(ctx))
        active = Register.isActive(ctx)
    }
    LaunchedEffect(Unit) { if (Register.syncError.isNotEmpty()) Register.listen(ctx) }

    fun put(e: RegEntry) {
        val i = list.indexOfFirst { old ->
            (e.productId.isNotEmpty() && old.productId == e.productId) ||
                old.codes.any { a -> e.codes.any { sameBarcode(a, it) } }
        }
        if (i >= 0) {
            message = "Уже в списке: ${list[i].name}"
        } else {
            list.add(0, e)
            persist()
            Register.share(e)
            message = if (e.codes.isEmpty()) "У товара нет штрих-кода в базе — отсканируйте сам товар" else "Добавлен: ${e.name}"
        }
        Haptics.pulse(ctx, Haptics.TAP)
    }

    fun addCode(code: String) {
        val c = code.trim()
        if (c.isEmpty()) return
        ScanFeedback.beep(true)
        scope.launch {
            val e = withContext(Dispatchers.IO) {
                val p = db.findByBarcode(c)
                if (p == null) RegEntry("", "Нет в базе · $c", "", listOf(c))
                else Register.entryOf(db, p).let { it.copy(codes = (it.codes + c).distinct()) }
            }
            // товар уже добавлен по названию без кода — дописываем отсканированный код к нему
            val i = list.indexOfFirst { e.productId.isNotEmpty() && it.productId == e.productId }
            if (i >= 0 && list[i].codes.none { sameBarcode(it, c) }) {
                list[i] = list[i].copy(codes = list[i].codes + c)
                persist()
                Register.share(list[i])
                message = "Код добавлен: ${list[i].name}"
            } else put(e)
        }
    }

    // пока окно открыто, коды внешнего сканера добавляются в список
    DisposableEffect(Unit) {
        val h: (String) -> Unit = { addCode(it) }
        Register.editing = true
        BtScan.handler = h
        BtScan.lenient = true
        onDispose {
            Register.editing = false
            if (BtScan.handler === h) { BtScan.handler = null; BtScan.lenient = false }
        }
    }

    LaunchedEffect(query) {
        results = if (query.trim().length < MIN_SEARCH_CHARS) emptyList()
        else withContext(Dispatchers.IO) { db.search(query, 200) }
    }

    if (scanning) {
        ScannerScreen(
            prefs = prefs,
            watchRegister = false,
            onResult = { scanning = false; addCode(it) },
            onClose = { scanning = false }
        )
        return
    }

    BackHandler(onBack = onBack)
    Column(Modifier.fillMaxSize().padding(horizontal = 16.dp, vertical = 8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = onBack) { Text("Назад") }
            Spacer(Modifier.weight(1f))
            Text("Регистр: ${list.size}" + if (active) " · включён" else "", style = MaterialTheme.typography.titleMedium)
        }
        Text(
            Register.syncError.ifEmpty { "Список общий: его видят и ищут все пользователи." },
            style = MaterialTheme.typography.bodySmall,
            color = if (Register.syncError.isEmpty()) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.error
        )
        SearchBar(
            query = query,
            onChange = { query = it; message = "" },
            onScan = { scanning = true },
            placeholder = "Название, артикул или штрих-код"
        )
        if (message.isNotBlank()) {
            Text(message, color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 4.dp))
        }
        Spacer(Modifier.height(6.dp))

        val q = query.trim()
        LazyColumn(Modifier.weight(1f).fillMaxWidth()) {
            if (q.length >= MIN_SEARCH_CHARS) {
                if (results.isEmpty()) item { Text("Ничего не найдено", style = MaterialTheme.typography.bodySmall) }
                items(results, key = { it.id }) { p ->
                    Column(
                        Modifier.fillMaxWidth().clickable {
                            scope.launch {
                                val e = withContext(Dispatchers.IO) { Register.entryOf(db, p) }
                                query = ""
                                put(e)
                            }
                        }.padding(vertical = 9.dp)
                    ) {
                        Text(p.name, fontWeight = FontWeight.Medium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        Text(
                            listOf(
                                p.shownArticle.takeIf { it.isNotBlank() }?.let { "арт. $it" } ?: "",
                                p.barcode.ifBlank { "нет штрих-кода" }
                            ).filter { it.isNotEmpty() }.joinToString(" · "),
                            style = MaterialTheme.typography.bodySmall
                        )
                    }
                    HorizontalDivider()
                }
            } else {
                if (list.isEmpty()) item {
                    Text(
                        "Найдите товар или отсканируйте его — он попадёт в список. Потом нажмите «Активировать».",
                        style = MaterialTheme.typography.bodySmall
                    )
                }
                items(list.toList()) { e ->
                    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(e.name, fontWeight = FontWeight.Medium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            if (e.codes.isEmpty()) {
                                Text("нет штрих-кода — сигнала не будет", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                            } else {
                                Text(e.codes.joinToString(", "), style = MaterialTheme.typography.bodySmall)
                            }
                        }
                        IconButton(onClick = {
                            list.remove(e)
                            persist()
                            Register.unshare(e)
                            if (list.isEmpty()) { active = false; Register.setActive(ctx, false) }
                        }) { Icon(Icons.Default.Close, contentDescription = "Удалить") }
                    }
                    HorizontalDivider()
                }
            }
        }

        Spacer(Modifier.height(8.dp))
        Button(
            onClick = {
                active = !active
                Register.setActive(ctx, active)
                if (active) ScanSounds.register()   // послушать, как будет звучать совпадение
            },
            enabled = active || list.isNotEmpty(),
            colors = if (active) ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error)
            else ButtonDefaults.buttonColors(),
            modifier = Modifier.fillMaxWidth().height(52.dp)
        ) { Text(if (active) "Выключить у всех" else "Активировать у всех", fontSize = 18.sp) }
    }
}
