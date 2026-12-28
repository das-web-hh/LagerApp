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
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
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

/** «Сканировать товары»: список хранится на телефоне, пока его не отправят администратору. */
object ScanListStore {
    val lines = mutableStateListOf<ScanLine>()
    /** сообщение, если названия с сайта Coglas получить не удалось ("" — всё в порядке) */
    var siteError by mutableStateOf("")
    var sending by mutableStateOf(false)
    /** итог отправки для окна на экране: заголовок и текст */
    var result by mutableStateOf<Pair<String, String>?>(null)
    private var loadedFor: String? = null
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    private fun file(ctx: Context) = File(ctx.applicationContext.filesDir, "scanlist_" + Session.login.replace(Regex("[^A-Za-z0-9]"), "_") + ".json")

    fun unknownName(code: String) = "Неизвестный товар $code"

    fun load(ctx: Context) {
        if (loadedFor == Session.login) return
        loadedFor = Session.login
        lines.clear()
        try {
            val a = JSONArray(file(ctx).readText())
            for (i in 0 until a.length()) {
                val o = a.getJSONObject(i)
                lines.add(ScanLine(o.getString("c"), o.optString("n"), o.optInt("q", 1), o.optString("e"), o.optString("ph"), o.optString("p"))
                    .also { it.fromSite = o.optBoolean("s") })
            }
        } catch (e: Exception) {
        }
    }

    fun save(ctx: Context) {
        try {
            val a = JSONArray()
            lines.forEach {
                a.put(JSONObject().put("c", it.code).put("n", it.name).put("q", it.qty).put("e", it.expiry).put("ph", it.photo).put("p", it.productId).put("s", it.fromSite))
            }
            file(ctx).writeText(a.toString())
        } catch (e: Exception) {
        }
    }

    /** Один скан = 1 штука. Отсканированный последним всегда сверху. */
    fun scan(ctx: Context, raw: String) {
        if (sending) return
        val code = (Gs1.gtin(raw) ?: raw).trim()
        if (code.isEmpty()) return
        val app = ctx.applicationContext
        val old = lines.firstOrNull { sameBarcode(it.code, code) }
        if (old != null) {
            old.qty++
            lines.remove(old)
            lines.add(0, old)
        } else {
            val p = ProductDb.get(app).findByBarcode(code)
            val line = ScanLine(code, p?.name ?: unknownName(code), 1, productId = p?.id ?: "")
            lines.add(0, line)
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
    private fun json(me: AppUser): JSONObject {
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
    fun send(ctx: Context) {
        val me = Session.user ?: return
        if (sending || lines.isEmpty()) return
        sending = true
        val app = ctx.applicationContext
        var sentTo = ""
        scope.launch {
            val err = try {
                Media.uploadPending(app, ProductDb.get(app))
                val o = json(me)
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
            sending = false
            val count = "Позиций: ${lines.size}, штук: ${lines.sumOf { it.qty }}"
            if (err == null) {
                lines.clear()
                save(app)
            }
            result = if (err != null) "Не отправлено" to "$err\n\nСписок остался на месте."
                else if (me.isAdmin) "Готово" to "Вы администратор: список открыт в «Приёме по имени».\n$count"
                else "Отправлено" to "Получатель: $sentTo\n$count\n\nСписок виден в чате."
        }
    }
}

@Composable
fun ScanListScreen(onBack: () -> Unit) {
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

    BackHandler(onBack = onBack)
    LaunchedEffect(Unit) {
        store.load(ctx)
        // список сайта читается заранее, чтобы первый скан не ждал; заодно обновляются названия сохранённых строк
        store.siteNames(ctx, store.lines.toList())
    }
    // внешний сканер: пока окно открыто, все коды идут сюда
    DisposableEffect(Unit) {
        val h: (String) -> Unit = { c -> store.scan(ctx, c) }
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
            store.scan(ctx, t)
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
            Text("Позиций: ${store.lines.size}", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
            Text("${store.lines.sumOf { it.qty }} шт.", fontSize = 40.sp, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
        }
        if (store.siteError.isNotBlank()) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(store.siteError, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                TextButton(onClick = { scope.launch { store.siteNames(ctx, store.lines.toList()) } }) { Text("Повторить") }
            }
        }
        val words = query.trim().lowercase()
        val shown = if (words.isEmpty()) store.lines.toList()
        else store.lines.filter { it.name.lowercase().contains(words) || it.code.contains(words) }
        LazyColumn(Modifier.weight(1f).fillMaxWidth()) {
            items(shown, key = { it.code }) { l ->
                ScanLineRow(
                    l,
                    last = l === store.lines.firstOrNull(),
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
            enabled = store.lines.isNotEmpty() && !store.sending,
            modifier = Modifier.fillMaxWidth().height(56.dp)
        ) { Text(if (store.sending) "Отправка…" else "Отправить", style = MaterialTheme.typography.titleMedium) }
    }

    store.result?.let { (head, text) ->
        AlertDialog(
            onDismissRequest = { store.result = null },
            title = { Text(head) },
            text = { Text(text) },
            confirmButton = { Button(onClick = { store.result = null }) { Text("OK") } }
        )
    }
    if (camera) {
        Dialog(onDismissRequest = { camera = false }, properties = DialogProperties(usePlatformDefaultWidth = false, dismissOnClickOutside = false)) {
            Surface(Modifier.fillMaxSize()) {
                ScannerScreen(
                    prefs = remember { Prefs(ctx) },
                    continuous = true,
                    status = store.lines.firstOrNull()?.let { "${it.name} · ${it.qty}" } ?: "",
                    onResult = { store.scan(ctx, it) },
                    onClose = { camera = false },
                    bottomContent = {
                        store.lines.firstOrNull()?.let {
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
                    store.lines.remove(l)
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
            text = { Text("Позиций: ${store.lines.size}, штук: ${store.lines.sumOf { it.qty }}") },
            confirmButton = { Button(onClick = { confirmSend = false; store.send(ctx) }) { Text("Отправить") } },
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
