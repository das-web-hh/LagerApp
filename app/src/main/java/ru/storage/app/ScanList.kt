package ru.storage.app

import android.content.Context
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import kotlin.math.roundToInt

/** Строка списка сканера: один штрих-код — одна строка, каждый скан добавляет 1 штуку. */
class ScanLine(val code: String, name: String, qty: Int, expiry: String = "", photo: String = "", productId: String = "") {
    var name by mutableStateOf(name)
    var qty by mutableIntStateOf(qty)
    var expiry by mutableStateOf(expiry)
    var photo by mutableStateOf(photo)
    var productId by mutableStateOf(productId)
    var fromSite = false
}

/** Один список сканирования в окне «Сканирование товаров». */
class ScanDoc(val id: String, val created: Long) {
    val lines = mutableStateListOf<ScanLine>()
    val title: String get() = "Список " + SimpleDateFormat("dd.MM HH:mm", Locale.GERMANY).format(Date(created))
}

/** «Сканирование товаров»: списки хранятся на телефоне, пока их не отправят администратору. */
object ScanListStore {
    /** новые сверху */
    val lists = mutableStateListOf<ScanDoc>()
    /** сообщение, если названия с сайта Coglas получить не удалось ("" — всё в порядке) */
    var siteError by mutableStateOf("")
    /** id списка, который сейчас отправляется ("" — ничего) */
    var sendingId by mutableStateOf("")
    /** итог отправки для окна на экране: заголовок и текст */
    var result by mutableStateOf<Pair<String, String>?>(null)
    private var loadedFor: String? = null
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    private fun file(ctx: Context) = File(ctx.applicationContext.filesDir, "scanlist_" + Session.login.replace(Regex("[^A-Za-z0-9]"), "_") + ".json")

    fun unknownName(code: String) = "Неизвестный товар $code"

    private fun line(o: JSONObject) =
        ScanLine(o.getString("c"), o.optString("n"), o.optInt("q", 1), o.optString("e"), o.optString("ph"), o.optString("p"))
            .also { it.fromSite = o.optBoolean("s") }

    fun load(ctx: Context) {
        if (loadedFor == Session.login) return
        loadedFor = Session.login
        lists.clear()
        try {
            val a = JSONArray(file(ctx).readText())
            if (a.length() > 0 && a.getJSONObject(0).has("c")) {
                // прежний формат: один список из строк — переносится целиком, чтобы ничего не пропало
                val d = ScanDoc(UUID.randomUUID().toString(), file(ctx).lastModified())
                for (i in 0 until a.length()) d.lines.add(line(a.getJSONObject(i)))
                lists.add(d)
            } else for (i in 0 until a.length()) {
                val o = a.getJSONObject(i)
                val d = ScanDoc(o.getString("id"), o.optLong("t"))
                val l = o.getJSONArray("l")
                for (k in 0 until l.length()) d.lines.add(line(l.getJSONObject(k)))
                lists.add(d)
            }
        } catch (e: Exception) {
        }
    }

    fun save(ctx: Context) {
        try {
            val a = JSONArray()
            lists.forEach { d ->
                val l = JSONArray()
                d.lines.forEach {
                    l.put(JSONObject().put("c", it.code).put("n", it.name).put("q", it.qty).put("e", it.expiry).put("ph", it.photo).put("p", it.productId).put("s", it.fromSite))
                }
                a.put(JSONObject().put("id", d.id).put("t", d.created).put("l", l))
            }
            file(ctx).writeText(a.toString())
        } catch (e: Exception) {
        }
    }

    /** «Добавить»: новый пустой список сверху. */
    fun add(ctx: Context): ScanDoc {
        load(ctx)
        val d = ScanDoc(UUID.randomUUID().toString(), System.currentTimeMillis())
        lists.add(0, d)
        save(ctx)
        return d
    }

    fun remove(ctx: Context, d: ScanDoc) {
        val photos = d.lines.map { it.photo }.filter { it.isNotBlank() }
        if (photos.isNotEmpty()) Media.discard(ctx, ProductDb.get(ctx), photos)
        lists.remove(d)
        save(ctx)
    }

    /** Один скан = 1 штука. Отсканированный последним всегда сверху. */
    fun scan(ctx: Context, d: ScanDoc, raw: String) {
        if (sendingId == d.id || d !in lists) return
        val code = (Gs1.gtin(raw) ?: raw).trim()
        if (code.isEmpty()) return
        val app = ctx.applicationContext
        val old = d.lines.firstOrNull { sameBarcode(it.code, code) }
        if (old != null) {
            old.qty++
            d.lines.remove(old)
            d.lines.add(0, old)
        } else {
            val p = ProductDb.get(app).findByBarcode(code)
            val line = ScanLine(code, p?.name ?: unknownName(code), 1, productId = p?.id ?: "")
            d.lines.add(0, line)
            scope.launch { siteNames(app, listOf(line)) }
        }
        ScanFeedback.beep(true)
        Haptics.pulse(app, Haptics.TAP)
        save(app)
    }

    /** Название берётся с сайта Coglas (Система → Артикул); если там кода нет, остаётся название из каталога. */
    suspend fun siteNames(ctx: Context, what: List<ScanLine>) {
        val index = try {
            withContext(Dispatchers.IO) { CoglasData.articleIndex() }
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            siteError = e.message ?: "Сайт Coglas недоступен"
            return
        }
        siteError = ""
        what.forEach { l ->
            val hit = index.firstOrNull { it.gtin.isNotBlank() && sameBarcode(it.gtin, l.code) }
            if (hit != null && hit.name.isNotBlank()) { l.name = hit.name; l.fromSite = true }
        }
        save(ctx)
    }

    /** Список в формате партии «Приём по имени»: количество сканов — это факт, план появится после сканирования накладной. */
    private fun json(me: AppUser, lines: List<ScanLine>): JSONObject {
        val id = UUID.randomUUID().toString()
        val items = JSONArray()
        lines.asReversed().forEach {
            items.put(
                JSONObject().put("n", it.name).put("q", "").put("x", false).put("p", it.productId).put("f", it.qty.toString())
                    .put("e", it.expiry).put("b", it.code).put("ph", it.photo).put("sn", it.fromSite)
            )
        }
        val stamp = SimpleDateFormat("dd.MM HH-mm", Locale.GERMANY).format(Date())
        return JSONObject().put("v", 1).put("id", id).put("bid", id).put("name", "Список сканера $stamp.txt")
            .put("h", "scanlist-$id").put("dn", "").put("nameMode", true).put("step", 0).put("sl", true)
            .put("sender", "Сканер: ${me.name}").put("order", "none").put("hf", me.login)
            .put("cb", me.login).put("cbn", me.name).put("pagesOk", JSONArray().put(true)).put("items", items)
    }

    /** «Отправить»: сотрудник шлёт список администратору в чат; у самого администратора он сразу открывается в «Приёме по имени». */
    fun send(ctx: Context, d: ScanDoc) {
        val me = Session.user ?: return
        val lines = d.lines
        if (sendingId.isNotEmpty() || lines.isEmpty()) return
        sendingId = d.id
        val app = ctx.applicationContext
        var sentTo = ""
        scope.launch {
            val err = try {
                Media.uploadPending(app, ProductDb.get(app))
                val o = json(me, lines)
                if (me.isAdmin) {
                    val job = Handoff.open(app, o)
                    job.handFrom = ""
                    Incoming.openPath = job.file.path
                    null
                } else {
                    val login = try { Users.adminLogin() } catch (e: Exception) { null }
                    val admin = Live.users.firstOrNull { it.login == login } ?: Live.users.firstOrNull { it.isAdmin }
                    if (admin == null) "Администратор не найден. Проверьте интернет"
                    else { sentTo = admin.name; Handoff.sendPacked(me, admin, o.toString(), "Список сканера", lines.size) }
                }
            } catch (e: Exception) {
                "Не отправлено: ${e.message ?: e.javaClass.simpleName}"
            }
            sendingId = ""
            val count = "Позиций: ${lines.size}, штук: ${lines.sumOf { it.qty }}"
            if (err == null) {
                // отправленный список уходит из окна (фото остаются — они уже у администратора)
                lists.remove(d)
                save(app)
            }
            result = if (err != null) "Не отправлено" to "$err\n\nСписок остался на месте."
                else if (me.isAdmin) "Готово" to "Вы администратор: список открыт в «Приёме по имени».\n$count"
                else "Отправлено" to "Получатель: $sentTo\n$count\n\nСписок виден в чате."
        }
    }
}

/** Окно «Сканирование товаров»: кнопка «Добавить», ниже списки; нажатие на список открывает сканирование. */
@Composable
fun ScanHubScreen(onBack: () -> Unit) {
    val ctx = LocalContext.current
    val store = ScanListStore
    var openId by rememberSaveable { mutableStateOf("") }
    var deleteDoc by remember { mutableStateOf<ScanDoc?>(null) }
    LaunchedEffect(Session.login) { store.load(ctx) }

    store.result?.let { (head, text) ->
        AlertDialog(
            onDismissRequest = { store.result = null },
            title = { Text(head) },
            text = { Text(text) },
            confirmButton = { Button(onClick = { store.result = null }) { Text("OK") } }
        )
    }
    val open = store.lists.firstOrNull { it.id == openId }
    if (open != null) {
        ScanListScreen(open) { openId = "" }
        return
    }

    BackHandler(onBack = onBack)
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp)) {
        Text("Сканирование товаров", style = MaterialTheme.typography.headlineMedium)
        Spacer(Modifier.height(12.dp))
        Button(
            onClick = { openId = store.add(ctx).id },
            modifier = Modifier.fillMaxWidth().height(64.dp)
        ) { Text("Добавить", style = MaterialTheme.typography.titleLarge) }
        if (store.lists.isNotEmpty()) {
            Spacer(Modifier.height(20.dp))
            Text("Списки: ${store.lists.size}", style = MaterialTheme.typography.titleMedium)
            store.lists.forEach { d ->
                key(d.id) {
                    Card(Modifier.fillMaxWidth().padding(top = 8.dp).clickable { openId = d.id }) {
                        Row(Modifier.padding(start = 12.dp, top = 8.dp, bottom = 8.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(d.title, fontWeight = FontWeight.Medium)
                                Text(
                                    "Позиций: ${d.lines.size} · штук: ${d.lines.sumOf { it.qty }}",
                                    style = MaterialTheme.typography.bodySmall
                                )
                                Text(
                                    if (store.sendingId == d.id) "Отправляется…" else "Не отправлен",
                                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            TextButton(onClick = { deleteDoc = d }, enabled = store.sendingId != d.id) { Text("✕") }
                        }
                    }
                }
            }
        }
    }

    deleteDoc?.let { d ->
        AlertDialog(
            onDismissRequest = { deleteDoc = null },
            title = { Text("Удалить список?") },
            text = { Text("${d.title}. Список не отправлен, отсканированное будет потеряно.") },
            confirmButton = { Button(onClick = { store.remove(ctx, d); deleteDoc = null }) { Text("Удалить") } },
            dismissButton = { TextButton(onClick = { deleteDoc = null }) { Text("Отмена") } }
        )
    }
}

@Composable
private fun ScanListScreen(doc: ScanDoc, onBack: () -> Unit) {
    val ctx = LocalContext.current
    val db = remember { ProductDb.get(ctx) }
    val scope = rememberCoroutineScope()
    var query by remember { mutableStateOf("") }
    var camera by remember { mutableStateOf(false) }
    var qtyFor by remember { mutableStateOf<ScanLine?>(null) }
    var expiryFor by remember { mutableStateOf<ScanLine?>(null) }
    var photoFor by remember { mutableStateOf<ScanLine?>(null) }
    var delFor by remember { mutableStateOf<ScanLine?>(null) }
    var confirmSend by remember { mutableStateOf(false) }
    val store = ScanListStore
    val lines = doc.lines
    val sending = store.sendingId == doc.id

    BackHandler(onBack = onBack)
    LaunchedEffect(doc.id) {
        // список сайта читается заранее, чтобы первый скан не ждал; заодно обновляются названия сохранённых строк
        store.siteNames(ctx, lines.toList())
    }
    // внешний сканер: пока окно открыто, все коды идут сюда
    DisposableEffect(doc.id) {
        val h: (String) -> Unit = { c -> store.scan(ctx, doc, c) }
        BtScan.handler = h
        BtScan.lenient = true
        onDispose { if (BtScan.handler === h) { BtScan.handler = null; BtScan.lenient = false } }
    }
    val takePhoto = rememberPhotoCapture("RC") { n ->
        val l = photoFor
        if (l != null) {
            if (l.photo.isNotBlank()) Media.discard(ctx, db, listOf(l.photo))
            l.photo = n
            store.save(ctx)
            Media.uploadPending(ctx, db)
        }
        photoFor = null
    }

    /** Поле поиска принимает и код (набранный руками или сканером «как клавиатура»). */
    fun submit() {
        val t = query.trim()
        if (t.length in 8..14 && t.all { it in '0'..'9' }) {
            store.scan(ctx, doc, t)
            query = ""
        }
    }

    Column(Modifier.fillMaxSize().padding(horizontal = 12.dp, vertical = 8.dp)) {
        OutlinedTextField(
            value = query,
            onValueChange = { v ->
                if (v.endsWith("\n")) { query = v.trim(); submit() } else query = germanKeys(v)
            },
            placeholder = { Text("Поиск") },
            singleLine = true,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { submit() }),
            trailingIcon = { IconButton(onClick = { camera = true }) { Icon(BtnIcons.Barcode, contentDescription = "Сканировать камерой") } },
            modifier = Modifier.fillMaxWidth()
        )
        Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("Позиций: ${lines.size}", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
            Text("${lines.sumOf { it.qty }} шт.", fontSize = 40.sp, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
        }
        if (store.siteError.isNotBlank()) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(store.siteError, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                TextButton(onClick = { scope.launch { store.siteNames(ctx, lines.toList()) } }) { Text("Повторить") }
            }
        }
        val words = query.trim().lowercase()
        val shown = if (words.isEmpty()) lines.toList()
        else lines.filter { it.name.lowercase().contains(words) || it.code.contains(words) }
        LazyColumn(Modifier.weight(1f).fillMaxWidth()) {
            items(shown, key = { it.code }) { l ->
                ScanLineRow(
                    l,
                    last = l === lines.firstOrNull(),
                    onQty = { qtyFor = l },
                    onExpiry = { expiryFor = l },
                    onPhoto = { photoFor = l; takePhoto() },
                    onDelete = { delFor = l }
                )
                Spacer(Modifier.height(6.dp))
            }
        }
        Button(
            onClick = { confirmSend = true },
            enabled = lines.isNotEmpty() && store.sendingId.isEmpty(),
            modifier = Modifier.fillMaxWidth().height(56.dp)
        ) { Text(if (sending) "Отправка…" else "Отправить", style = MaterialTheme.typography.titleMedium) }
    }

    if (camera) {
        Dialog(onDismissRequest = { camera = false }, properties = DialogProperties(usePlatformDefaultWidth = false, dismissOnClickOutside = false)) {
            Surface(Modifier.fillMaxSize()) {
                ScannerScreen(
                    prefs = remember { Prefs(ctx) },
                    continuous = true,
                    status = lines.firstOrNull()?.let { "${it.name} · ${it.qty}" } ?: "",
                    onResult = { store.scan(ctx, doc, it) },
                    onClose = { camera = false },
                    bottomContent = {
                        lines.firstOrNull()?.let {
                            Text(
                                it.qty.toString(), fontSize = 72.sp, fontWeight = FontWeight.Bold,
                                textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth()
                            )
                        }
                    }
                )
            }
        }
    }
    qtyFor?.let { l ->
        var text by remember(l) { mutableStateOf(l.qty.toString()) }
        AlertDialog(
            onDismissRequest = { qtyFor = null },
            title = { Text("Количество") },
            text = {
                Column {
                    Text(l.name, style = MaterialTheme.typography.bodySmall)
                    OutlinedTextField(
                        value = text, onValueChange = { v -> text = v.filter { it.isDigit() }.take(5) }, singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number)
                    )
                }
            },
            confirmButton = {
                Button(onClick = {
                    text.toIntOrNull()?.takeIf { it > 0 }?.let { l.qty = it; store.save(ctx) }
                    qtyFor = null
                }) { Text("OK") }
            },
            dismissButton = { TextButton(onClick = { qtyFor = null }) { Text("Отмена") } }
        )
    }
    expiryFor?.let { l ->
        ExpiryPickerDialog(initial = l.expiry, onPick = { l.expiry = it; store.save(ctx); expiryFor = null }, onDismiss = { expiryFor = null })
    }
    delFor?.let { l ->
        AlertDialog(
            onDismissRequest = { delFor = null },
            title = { Text("Удалить строку?") },
            text = { Text("${l.name} · ${l.qty}") },
            confirmButton = {
                Button(onClick = {
                    lines.remove(l)
                    if (l.photo.isNotBlank()) Media.discard(ctx, db, listOf(l.photo))
                    store.save(ctx)
                    delFor = null
                }) { Text("Удалить") }
            },
            dismissButton = { TextButton(onClick = { delFor = null }) { Text("Отмена") } }
        )
    }
    if (confirmSend) {
        AlertDialog(
            onDismissRequest = { confirmSend = false },
            title = { Text("Отправить список?") },
            text = { Text("Позиций: ${lines.size}, штук: ${lines.sumOf { it.qty }}") },
            confirmButton = { Button(onClick = { confirmSend = false; store.send(ctx, doc) }) { Text("Отправить") } },
            dismissButton = { TextButton(onClick = { confirmSend = false }) { Text("Отмена") } }
        )
    }
}

/** Свайп влево открывает «Срок», «Фото», «Удалить»; тап по строке — количество. */
@Composable
private fun ScanLineRow(l: ScanLine, last: Boolean, onQty: () -> Unit, onExpiry: () -> Unit, onPhoto: () -> Unit, onDelete: () -> Unit) {
    val width = with(LocalDensity.current) { 240.dp.toPx() }
    var offset by remember(l.code) { mutableFloatStateOf(0f) }
    fun act(a: () -> Unit) { offset = 0f; a() }
    val scheme = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(14.dp)
    Box(Modifier.fillMaxWidth().height(IntrinsicSize.Min)) {
        if (offset < 0f) Row(Modifier.align(Alignment.CenterEnd).width(240.dp), horizontalArrangement = Arrangement.SpaceEvenly) {
            TextButton(onClick = { act(onExpiry) }) { Text("Срок") }
            TextButton(onClick = { act(onPhoto) }) { Text("Фото") }
            TextButton(onClick = { act(onDelete) }) { Text("Удалить", color = MaterialTheme.colorScheme.error) }
        }
        Row(
            Modifier.fillMaxWidth()
                .offset { IntOffset(offset.roundToInt(), 0) }
                .heightIn(min = 64.dp)
                .clip(shape)
                .background(if (last) scheme.tertiaryContainer else scheme.surfaceVariant)
                .then(if (last) Modifier.border(2.5.dp, scheme.tertiary, shape) else Modifier)
                .pointerInput(l.code) {
                    detectHorizontalDragGestures(onDragEnd = { offset = if (offset < -width / 3) -width else 0f }) { change, d ->
                        change.consume()
                        offset = (offset + d).coerceIn(-width, 0f)
                    }
                }
                .clickable { if (offset < 0f) offset = 0f else onQty() }
                .padding(start = 12.dp, end = 6.dp, top = 6.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(Modifier.weight(1f)) {
                Text(l.name, fontSize = 15.sp, lineHeight = 18.sp, fontWeight = FontWeight.Medium, maxLines = 2)
                Text(
                    listOfNotNull(l.code, l.expiry.takeIf { it.isNotBlank() }?.let { "срок $it" }, "фото ✓".takeIf { l.photo.isNotBlank() })
                        .joinToString(" · "),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Spacer(Modifier.width(8.dp))
            Box(
                Modifier.defaultMinSize(minWidth = 56.dp).clip(RoundedCornerShape(12.dp)).background(scheme.surface)
                    .padding(horizontal = 10.dp, vertical = 8.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(l.qty.toString(), fontSize = if (last) 28.sp else 22.sp, fontWeight = FontWeight.Bold)
            }
        }
    }
}
