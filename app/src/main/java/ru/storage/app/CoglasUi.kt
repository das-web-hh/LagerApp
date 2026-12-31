package ru.storage.app

import android.Manifest
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.Offset
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.ui.graphics.Color
import androidx.compose.foundation.layout.offset
import androidx.compose.ui.input.pointer.pointerInput
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * Состояние окна Coglas живёт вне экрана: пока человек сканирует камерой или выходит в другое окно,
 * загруженные заказы и результат поиска не пропадают, а запрос в пути доходит до конца.
 */
object CoglasState {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    var tab by mutableIntStateOf(1) // 0 App, 1 Сайт, 2 Настройки (только админ); первый раз открывается сайт — нужно войти
    /** Что открыто внутри вкладки App: "" — меню, "orders" — заказы, "info" — Infoscan. */
    var appPage by mutableStateOf("")
    /** Окно Coglas открыто: боковой свайп вкладок главного экрана на это время выключен (мешал прокрутке сайта). */
    var active by mutableStateOf(false)

    var orders by mutableStateOf<CgOrdersPage?>(null)
    var ordersBusy by mutableStateOf(false)
    var ordersErr by mutableStateOf<CgError?>(null)

    var openOrder by mutableStateOf<CgOrder?>(null)
    var detail by mutableStateOf<CgOrderDetail?>(null)
    var detailBusy by mutableStateOf(false)
    var detailErr by mutableStateOf<CgError?>(null)

    // ---- вкладка App: сканер в строках поиска списка «Накладные» и внутри накладной (состояние живёт вне экрана, чтобы пережить окно сканера)
    var appScanReq by mutableIntStateOf(0)
    val listQ = androidx.compose.runtime.mutableStateMapOf<String, String>()
    val recQ = androidx.compose.runtime.mutableStateMapOf<Long, String>()
    var listRec by mutableStateOf<Triple<String, String, Long>?>(null)   // раздел, название, номер записи
    val recCache = HashMap<Long, CgRecord>()
    fun requestAppScan() { appScanReq++ }

    var query by mutableStateOf("")
    var scanned by mutableStateOf("")
    var scan by mutableStateOf<CgScan?>(null)
    var scanBusy by mutableStateOf(false)
    var scanErr by mutableStateOf<CgError?>(null)

    var tool by mutableStateOf("")

    /** Поиск и фильтр по позициям открытого заказа (0 все, 1 не готовы, 2 готовы). */
    var posQuery by mutableStateOf("")
    var posFilter by mutableIntStateOf(0)

    /** «Прием товаров» открыт из заказа; шаг 0 — счёт, 1 — документ. */
    var receiveOpen by mutableStateOf(false)
    var receiveStep by mutableIntStateOf(0)
    var receiveSearchTick by mutableIntStateOf(0)
    /** растёт при нажатии «Скан» в шапке «Приема товаров» — открывается сканер на 10 минут */
    var receiveScanTick by mutableIntStateOf(0)

    fun loadOrders() {
        if (ordersBusy) return
        ordersBusy = true
        ordersErr = null
        scope.launch {
            try {
                orders = CoglasData.orders()
            } catch (e: CgError) {
                ordersErr = e
            } catch (e: Exception) {
                ordersErr = CgError(e.message ?: "Ошибка")
            } finally {
                ordersBusy = false
            }
        }
    }

    fun open(o: CgOrder) {
        if (openOrder?.id != o.id) { posQuery = ""; posFilter = 0 }
        openOrder = o
        detail = null
        detailErr = null
        detailBusy = true
        scope.launch {
            try {
                val d = CoglasData.order(o.id, o.number)
                if (openOrder?.id == o.id) detail = d
            } catch (e: CgError) {
                if (openOrder?.id == o.id) detailErr = e
            } catch (e: Exception) {
                if (openOrder?.id == o.id) detailErr = CgError(e.message ?: "Ошибка")
            } finally {
                detailBusy = false
            }
        }
    }

    fun closeOrder() {
        receiveOpen = false
        receiveStep = 0
        openOrder = null
        detail = null
        detailErr = null
    }

    fun search(code: String) {
        val c = code.trim()
        if (c.isEmpty() || scanBusy) return
        scanBusy = true
        scanErr = null
        scanned = c
        scan = null
        scope.launch {
            try {
                scan = CoglasData.infoscan(c)
            } catch (e: CgError) {
                scanErr = e
            } catch (e: Exception) {
                scanErr = CgError(e.message ?: "Ошибка")
            } finally {
                scanBusy = false
            }
        }
    }
}

/**
 * mode: "site" — открытие кнопкой COGLAS на вкладке «Работа»: сразу сайт, без нижних кнопок;
 * "app" — окно App (вкладка «Прочее»); "settings" — настройки COGLAS (приложение → Настройки).
 */
@Composable
fun CoglasScreen(prefs: Prefs, mode: String = "site", onBack: () -> Unit) {
    val st = CoglasState
    val ctx = LocalContext.current
    val isAdmin = Session.isAdmin
    val isList = mode == "orders" || mode == "notes"
    val forcedTab = when (mode) { "app", "orders", "notes" -> 0; "settings" -> 2; else -> 1 }
    remember(mode) { st.tab = forcedTab; 0 }
    SideEffect { if (st.tab != forcedTab) st.tab = forcedTab }
    LaunchedEffect(mode) { if (mode == "site") CoglasWeb.runPendingMenu() }
    // ландшафт: больше места под работу — нижние кнопки уходят, шапка приложения сжимается до «Назад» и «Скан»,
    // шапка сайта прокручивается вместе со страницей
    val landscape = androidx.compose.ui.platform.LocalConfiguration.current.orientation ==
        android.content.res.Configuration.ORIENTATION_LANDSCAPE
    LaunchedEffect(landscape) { CoglasWeb.applyLandscape(landscape) }
    // кто просит сканер: "" никто, "info" — Infoscan в App, "site" — сайт (вместо своей камеры)
    var scanFor by remember { mutableStateOf("") }
    // вкладка COGLAS внизу: пока открыт сканер, нижние кнопки приложения скрыты
    SideEffect { if (mode == "site") TabRoot.set(4, scanFor.isEmpty()) }
    // нажали на поле даты на сайте: показываем календарь приложения (initial — дата в поле, label — подпись поля)
    var datePick by remember { mutableStateOf<Pair<String, String>?>(null) }

    val camLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        CoglasWeb.camResult(it)
    }
    // долгое нажатие на кнопку сканера в шапке сайта — то же, что «Скан накладной» в «Приёме товаров»
    val dayDocScan = rememberUpdatedState(rememberDayDocScanner(Session.displayName))
    DisposableEffect(Unit) {
        CoglasWeb.onSiteDocScan = { dayDocScan.value() }
        CoglasWeb.camLauncher = { camLauncher.launch(Manifest.permission.CAMERA) }
        CoglasWeb.onSiteScan = { scanFor = "site" }
        CoglasWeb.bridge.onPickDate = { initial, label -> datePick = initial to label }
        st.active = true
        onDispose {
            st.active = false
            BuchenScan.open = false
            CoglasWeb.landscape = false
            CoglasAuto.close()
            CoglasWeb.onSiteScan = null
            CoglasWeb.onSiteDocScan = null
            CoglasWeb.bridge.onPickDate = null
            CoglasWeb.scanClosed()
            CoglasWeb.camLauncher = null
            CoglasWeb.detach()
        }
    }

    // «Назад» на телефоне: сначала шаг внутри Coglas (заказ → список, страница сайта назад), потом выход из окна
    // тот же шаг назад делает и стрелка в шапке окна
    val stepBack: () -> Unit = {
        when {
            isList -> if (WorkLists.st(mode).detail != null) WorkLists.closeDetail(mode) else onBack()
            st.tab == 0 && st.receiveOpen -> if (st.receiveStep == 1) st.receiveStep = 0 else st.receiveOpen = false
            st.tab == 0 && st.appPage == "orders" && st.openOrder != null -> st.closeOrder()
            st.tab == 0 && st.appPage.isNotEmpty() -> st.appPage = ""
            // на сайте системная «Назад» нажимает кнопку «Назад» самой страницы; нет её — шаг назад по истории, потом выход
            st.tab == 1 -> CoglasWeb.siteBack { clicked -> if (!clicked && !CoglasWeb.goBack()) onBack() }
            st.tab == 2 -> onBack()
            else -> onBack()
        }
    }
    BackHandler(onBack = stepBack)

    ScanSession.resumeAsk?.takeIf { it != ScanSession.reloadRec }?.let { id ->
        val ctx = LocalContext.current
        AlertDialog(
            onDismissRequest = { },
            title = { Text("Продолжить подсчёт?") },
            text = {
                // список отмеченных может быть длинным: прокручивается
                Column(Modifier.heightIn(max = 360.dp).verticalScroll(rememberScrollState())) {
                    Text("Заказ $id сегодня уже считали.\n${ScanSession.savedSummary(id)}")
                }
            },
            confirmButton = { TextButton(onClick = { ScanSession.resume(ctx) }) { Text("Продолжить") } },
            dismissButton = { TextButton(onClick = { ScanSession.startNew(ctx) }) { Text("Новый подсчёт") } }
        )
    }

    datePick?.let { (initial, _) ->
        ExpiryPickerDialog(
            initial = initial,
            onPick = { d -> datePick = null; CoglasWeb.deliverDate(d) },
            onDismiss = { datePick = null }
        )
    }

    LaunchedEffect(st.appScanReq) { if (st.appScanReq > 0) scanFor = "app" }
    // окно «Изменить» (автоматика заказов, этап 5): сканер приложения для штрихкода позиции
    LaunchedEffect(OrderRecv.scanReq) { if (OrderRecv.scanReq > 0) { scanFor = "recv"; OrderRecv.scanReq = 0 } }
    if (scanFor.isNotEmpty()) {
        val target = scanFor
        ScanKinds.load(ctx)
        // список заказов (сайт или окно «Заказы»): сканируем номер возврата AB
        var siteList by remember(target) { mutableStateOf(false) }
        LaunchedEffect(target) {
            if (target == "site") CoglasWeb.runJs("window.__cgOrderList && window.__cgOrderList() ? 'yes' : 'no'") { siteList = it == "yes" }
        }
        val returnRef = siteList || (target == "wl" && mode == "orders" && WorkLists.st(mode).detail == null)
        ScannerScreen(
            prefs = prefs,
            returnRef = returnRef,
            anyCode = returnRef || ((target == "site" || target == "wl") && !ScanKinds.siteFilter),
            onResult = { code ->
                scanFor = ""
                CoglasWeb.scanClosed()
                if (target == "buchen") {
                    BuchenScan.scan(ctx, code, external = false)
                } else if (target == "site") {
                    st.tab = 1
                    CoglasWeb.deliverScan(code)
                    try { OrderRecv.afterSiteScan(ctx, code) } catch (e: Exception) { }
                } else if (target == "recv") {
                    OrderRecv.onEditBarcode(code)
                } else if (target == "wl") {
                    // окна «Заказы» / «Накладные»: с включённой автоматикой код идёт на сайт, иначе вставляется в строку поиска
                    val wd = WorkLists.st(mode).detail
                    if (wd != null && OrderScan.isOn(ctx)) OrderScan.scan(ctx, OrderScan.sess(mode, wd.id, wd.title), code)
                    else WorkLists.setQuery(mode, (if (mode == "orders") ReturnRef.find(code) else null) ?: code)
                } else if (target == "app") {
                    // код попадает в строку поиска того окна App, где нажали значок сканера
                    val lr = st.listRec
                    if (lr != null) st.recQ[lr.third] = code
                    else if (st.appPage.startsWith("menu:")) st.listQ[st.appPage.removePrefix("menu:")] = code
                } else {
                    st.tab = 0
                    st.appPage = "info"
                    st.query = code
                    st.search(code)
                }
            },
            onClose = { scanFor = ""; CoglasWeb.scanClosed() }
        )
        return
    }

    // Внешний (Bluetooth) сканер работает один в один как оранжевая кнопка сканера в шапке: тот же путь кода —
    // на вкладке «Сайт» (заказы, накладные, приходы, палеты…) и в окнах «Заказы» / «Накладные» приложения
    val extOn = isList || st.tab == 1
    DisposableEffect(extOn, mode) {
        if (!extOn) return@DisposableEffect onDispose { }
        val h: (String) -> Unit = { code ->
            if (BuchenScan.open && st.tab == 1) {
                BuchenScan.scan(ctx, code, external = true)
            } else if (scanFor.isEmpty()) {
                if (isList) {
                    val wd = WorkLists.st(mode).detail
                    if (wd != null && OrderScan.isOn(ctx)) OrderScan.scan(ctx, OrderScan.sess(mode, wd.id, wd.title), code)
                    else WorkLists.setQuery(mode, (if (mode == "orders") ReturnRef.find(code) else null) ?: code)
                } else {
                    CoglasWeb.deliverExternal(code)
                    try { OrderRecv.afterSiteScan(ctx, code) } catch (e: Exception) { }
                }
            }
        }
        BtScan.siteHandler = h
        BtScan.handler = h
        BtScan.lenient = true
        onDispose { if (BtScan.handler === h) { BtScan.handler = null; BtScan.lenient = false } }
    }

    // «App» и «Настройки» видит только админ; у рабочего одно окно — «Сайт» (плюс кнопки «Язык» и «Info» на нижней панели)
    val tab = forcedTab
    // экран не гаснет, пока сайт грузится и переводится (иначе при переводе телефон «засыпает»)
    KeepScreenOn(resetKey = CoglasWeb.progress / 20 + CoglasWeb.trBusy + CoglasScan.done)
    // после возврата в приложение будим WebView, чтобы сайт не оставался пустым
    val lifecycleOwner = LocalContext.current.findFragmentActivity()
    DisposableEffect(lifecycleOwner) {
        if (lifecycleOwner == null) return@DisposableEffect onDispose { }
        val obs = androidx.lifecycle.LifecycleEventObserver { _, e ->
            if (e == androidx.lifecycle.Lifecycle.Event.ON_RESUME) CoglasWeb.wake()
        }
        lifecycleOwner.lifecycle.addObserver(obs)
        onDispose { lifecycleOwner.lifecycle.removeObserver(obs) }
    }
    // нижние кнопки: на сайте по умолчанию скрыты. Свайп снизу вверх медленно поднимает их, и они стоят на месте,
    // пока минуту нет ни одного касания экрана или кнопок; потом так же медленно уходят вниз.
    var navShown by remember { mutableStateOf(false) }
    // при первом открытии окна кнопки один раз сами выезжают снизу и уезжают обратно (подсказка, что они есть)
    var navHint by remember { mutableStateOf(true) }
    // время последнего касания (простой массив: запись не вызывает перекомпоновку)
    val touch = remember { longArrayOf(System.currentTimeMillis()) }
    var langDlg by remember { mutableStateOf(false) }
    var helpOpen by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        kotlinx.coroutines.delay(700)
        if (navHint) navShown = true
        kotlinx.coroutines.delay(3500)
        if (navHint) {
            navShown = false
            navHint = false
        }
    }
    LaunchedEffect(navShown, navHint) {
        if (navShown && !navHint) {
            touch[0] = System.currentTimeMillis()
            while (navShown) {
                kotlinx.coroutines.delay(1000)
                if (System.currentTimeMillis() - touch[0] >= 60000L) navShown = false
            }
        }
    }
    val navBar: @Composable (Modifier) -> Unit = { }
    if (langDlg) {
        AlertDialog(
            onDismissRequest = { langDlg = false },
            title = { Text("Язык сайта") },
            text = {
                Column {
                    Text("Выберите язык, на котором вам удобно работать. Выбор запоминается.", fontSize = 13.sp)
                    Spacer(Modifier.height(8.dp))
                    Row(
                        Modifier.fillMaxWidth().clickable { CoglasWeb.setTranslate(ctx, true); st.tab = 1; langDlg = false }.padding(vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        RadioButton(selected = CoglasWeb.trOn, onClick = null)
                        Spacer(Modifier.width(8.dp))
                        Column {
                            Text("Русский")
                            Text("сайт переводится на русский", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                    Row(
                        Modifier.fillMaxWidth().clickable { CoglasWeb.setTranslate(ctx, false); st.tab = 1; langDlg = false }.padding(vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        RadioButton(selected = !CoglasWeb.trOn, onClick = null)
                        Spacer(Modifier.width(8.dp))
                        Column {
                            Text("Deutsch")
                            Text("сайт без перевода, как в оригинале", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { langDlg = false }) { Text("Закрыть") } }
        )
    }
    // уведомление и список пропущенных при подсчёте; на вкладке «Сайт» следим за окном подсчёта
    SkippedDialogs()
    LaunchedEffect(tab) { if (tab == 1) watchSiteCount(ctx.applicationContext) }
    // справка «Info»: на весь экран (сайт на это время уходит под неё), «Назад» закрывает справку
    if (helpOpen) {
        CoglasHelp(onClose = { helpOpen = false })
        return
    }
    // где можно прятать нижние кнопки: на сайте (в любом положении) и в ландшафте на любой вкладке
    // нижних кнопок («App», «Сайт», «Настройки») в окне больше нет: App — во вкладке «Прочее», настройки — в Настройки приложения
    val navHideable = false
    Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        // на вкладке «Сайт» своей шапки у приложения нет: наверху шапка самого сайта (домик, окна, гамбургер, скан)
        if (tab != 1) CgTopBar(
            tab = tab,
            appPage = st.appPage,
            desktop = CoglasWeb.desktop,
            onToggleView = {
                val on = !CoglasWeb.desktop
                CoglasWeb.setDesktop(ctx, on)
                Toast.makeText(ctx, if (on) "Вид: ПК (как на мониторе). Масштабируйте щипком." else "Вид: мобильный", Toast.LENGTH_SHORT).show()
            },
            onBack = stepBack,
            onRefresh = {
                when (tab) {
                    0 -> if (isList) { if (WorkLists.st(mode).detail != null) WorkLists.reloadDetail(mode) else WorkLists.reload(mode, ctx) } else when (st.appPage) {
                        "orders" -> if (st.openOrder != null) st.open(st.openOrder!!) else st.loadOrders()
                        "info" -> if (st.scanned.isNotEmpty()) st.search(st.scanned)
                        else -> { if (st.appPage.startsWith("menu:")) CgList.load(st.appPage.removePrefix("menu:")) }
                    }
                    else -> CoglasWeb.reload()
                }
            },
            onHome = { st.tab = 1; CoglasWeb.home() },
            onScan = { if (tab == 1) CoglasWeb.requestScanSmart() else scanFor = if (isList) "wl" else "info" },
            titleOverride = when (mode) { "orders", "notes" -> WorkLists.st(mode).detail?.title ?: (if (mode == "orders") "Заказы" else "Накладные"); else -> null },
            receive = tab == 0 && st.receiveOpen,
            compact = landscape,
            onSearch = { st.receiveSearchTick++ },
            receiveScan = if (tab == 0 && st.receiveOpen && st.receiveStep == 0) ({ st.receiveScanTick++ }) else null
        )
        if (tab == 1 && CoglasWeb.progress in 1..99) {
            LinearProgressIndicator(progress = { CoglasWeb.progress / 100f }, modifier = Modifier.fillMaxWidth())
        } else if (tab == 1 && CoglasWeb.trOn && CoglasWeb.trBusy > 0) {
            // страница уже загружена, идёт перевод — показываем это, а не «зависший» сайт
            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
        }

        Box(
            Modifier.weight(1f).fillMaxWidth().pointerInput(Unit) {
                // любое касание экрана (в том числе по сайту) сбрасывает минутный отсчёт; события не забираем
                awaitPointerEventScope {
                    while (true) {
                        awaitPointerEvent(androidx.compose.ui.input.pointer.PointerEventPass.Initial)
                        touch[0] = System.currentTimeMillis()
                    }
                }
            }
        ) {
            // фоновая вкладка сайта (вторая «вкладка браузера»): лежит под видимым сайтом, ею никто не пользуется руками,
            // в ней работает автоматика заказов и накладных. Нужен настоящий размер, иначе сайт считает высоту 0.
            // Фоновая копия создаётся через 3 с после загрузки видимой, чтобы не тормозить первое открытие.
            var bgAllowed by remember { mutableStateOf(CoglasWeb.hasBg()) }
            LaunchedEffect(CoglasWeb.pageReady) {
                if (CoglasWeb.pageReady && !bgAllowed) {
                    kotlinx.coroutines.delay(3000)
                    bgAllowed = true
                }
            }
            if (bgAllowed) key(CoglasWeb.bgKey) {
                AndroidView(
                    modifier = Modifier.fillMaxSize(),
                    factory = { c ->
                        CoglasWeb.bgView(c).apply {
                            layoutParams = android.view.ViewGroup.LayoutParams(
                                android.view.ViewGroup.LayoutParams.MATCH_PARENT,
                                android.view.ViewGroup.LayoutParams.MATCH_PARENT
                            )
                        }
                    }
                )
            }
            // сайт всегда живёт под родными окнами: у него общая сессия входа, через неё идут запросы заказов
            key(CoglasWeb.viewKey) {
                AndroidView(
                    modifier = Modifier.fillMaxSize(),
                    factory = { c ->
                        CoglasWeb.view(c).apply {
                            layoutParams = android.view.ViewGroup.LayoutParams(
                                android.view.ViewGroup.LayoutParams.MATCH_PARENT,
                                android.view.ViewGroup.LayoutParams.MATCH_PARENT
                            )
                        }
                    },
                    // update вызывается при каждой перекомпоновке (а прогресс загрузки меняется десятки раз) —
                    // тяжёлых вызовов здесь быть не должно, иначе прокрутка сайта дёргается
                    update = { w ->
                        if (w.visibility != android.view.View.VISIBLE) w.visibility = android.view.View.VISIBLE
                    }
                )
            }

            if (tab == 1) BusyOverlay()
            if (tab == 1) FoundCheck()
            if (tab == 1) NoticeOverlay()
            if (tab == 1) FoundBanner()

            if (tab == 1 && CoglasWeb.fabs && CoglasWeb.loadError.isEmpty()) {
                // плавающие кнопки «Назад» и «Скан» приложения: включаются в настройках, перетаскиваются пальцем куда угодно
                // в портрете «Скан» стоит в шапке сайта (жёлто-оранжевая кнопка), плавающей остаётся только «Назад»
                // плавающая «←»: нажимает «Zurück» на сайте; нет такой кнопки — главная страница сайта
                val siteArrowBack: () -> Unit = { CoglasWeb.siteBack { clicked -> if (!clicked) CoglasWeb.home() } }
                val reloadCtx = LocalContext.current
                FloatingButtons(onBack = siteArrowBack, onBackLong = { CoglasWeb.reloadAndRestore(reloadCtx) }, onScan = { CoglasWeb.requestScanSmart() }, showScan = landscape || !CoglasWeb.siteBar)
            }

            if (tab == 1 && !CoglasWeb.fabs && CoglasWeb.loadError.isEmpty()) {
                // плавающие стрелки выключены: кнопка пропущенных внизу слева
                SkippedButton(Modifier.align(Alignment.BottomStart).padding(start = 12.dp, bottom = 16.dp))
                // и «→» для «Buchen» внизу справа (выше запасной кнопки «Скан», если она есть)
                if (CoglasWeb.buchenOnPage || CoglasWeb.dnOnPage || CoglasWeb.homeMode) {
                    val scanBelow = !landscape && !CoglasWeb.siteBar
                    Row(
                        Modifier.align(Alignment.BottomEnd).padding(end = 12.dp, bottom = if (scanBelow) 72.dp else 16.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        if (CoglasWeb.homeMode) HomeArrow() else if (CoglasWeb.buchenOnPage) BuchenArrow()
                        if (CoglasWeb.dnOnPage) SiteArrow()
                    }
                }
            }

            if (tab == 1 && !CoglasWeb.fabs && MoveAll.visible && (CoglasWeb.buchenOnPage || CoglasWeb.homeMode) && CoglasWeb.loadError.isEmpty()) {
                MoveAllFab(Modifier.align(Alignment.TopEnd))
            }

            if (tab == 1 && !CoglasWeb.fabs && CoglasWeb.articleOnPage.isNotEmpty() && CoglasWeb.loadError.isEmpty()) {
                val labelCtx = LocalContext.current
                Box(Modifier.align(Alignment.BottomStart).padding(12.dp)) {
                    ShelfButton("Etikett в Chrome") { ChromeLabel.open(labelCtx, CoglasWeb.articleOnPage) }
                }
            }

            // плавающие стрелки выключены: кнопки перемещения всё равно показывает приложение
            if (tab == 1 && !CoglasWeb.fabs && CoglasWeb.shelfOnPage && CoglasWeb.loadError.isEmpty()) {
                androidx.compose.foundation.layout.Column(
                    Modifier.align(Alignment.CenterEnd).padding(end = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    ShelfButton("Переместить отмеченные") { CoglasWeb.shelfStart("sel") }
                    ShelfButton("Переместить всё") { CoglasWeb.shelfStart("total") }
                }
            }

            if (tab == 1 && !landscape && !CoglasWeb.fabs && CoglasWeb.loadError.isEmpty() && !CoglasWeb.siteBar) {
                // запасная кнопка: только когда шапки сайта нет на странице (например, экран входа)
                // сканер приложения: код подставится в поле, которого вы коснулись последним (или в пустое поле «Артикул / GTIN»)
                androidx.compose.material3.SmallFloatingActionButton(
                    onClick = { CoglasWeb.requestScanSmart() },
                    modifier = Modifier.align(Alignment.BottomEnd).padding(end = 12.dp, bottom = 16.dp)
                ) { Text("Скан") }
            }

            if (tab == 1 && CoglasWeb.loadError.isNotEmpty()) {
                Column(
                    Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).padding(24.dp),
                    verticalArrangement = Arrangement.Center,
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Text(CoglasWeb.loadError, textAlign = TextAlign.Center)
                    Spacer(Modifier.height(12.dp))
                    Button(onClick = { CoglasWeb.reload() }) { Text("Повторить") }
                }
            }

            // мини-окно сканера после «Buchen»: поверх сайта
            if (tab == 1 && BuchenScan.open) BuchenScanOverlay(onCamera = { scanFor = "buchen" })

            if (tab == 1 && CoglasAuto.visible) {
                CoglasAutoBanner(Modifier.align(Alignment.BottomCenter))
            }

            // большое число после скана в заказе / накладной на сайте (✕ — не найден)
            if (tab == 1) BigScanCount()
            // очередь отметок: ход работы сверху
            if (tab == 1) ScanMarkerBar(Modifier.align(Alignment.TopCenter))

            if (navHideable) {
                // кнопки медленно поднимаются снизу и так же медленно уходят вниз
                androidx.compose.animation.AnimatedVisibility(
                    visible = navShown,
                    modifier = Modifier.align(Alignment.BottomCenter).fillMaxWidth(),
                    enter = androidx.compose.animation.slideInVertically(androidx.compose.animation.core.tween(700)) { it } +
                        androidx.compose.animation.fadeIn(androidx.compose.animation.core.tween(700)),
                    exit = androidx.compose.animation.slideOutVertically(androidx.compose.animation.core.tween(700)) { it } +
                        androidx.compose.animation.fadeOut(androidx.compose.animation.core.tween(700))
                ) {
                    navBar(Modifier)
                }
                if (!navShown) {
                    // узкая полоса у нижнего края: свайп снизу вверх показывает нижние кнопки
                    var acc by remember { androidx.compose.runtime.mutableFloatStateOf(0f) }
                    Box(
                        Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(24.dp)
                            .pointerInput(Unit) {
                                detectVerticalDragGestures(
                                    onDragStart = { acc = 0f },
                                    onVerticalDrag = { _, dy ->
                                        acc += dy
                                        if (acc < -36f) {
                                            acc = 0f
                                            navHint = false
                                            touch[0] = System.currentTimeMillis()
                                            navShown = true
                                        }
                                    }
                                )
                            },
                        contentAlignment = Alignment.BottomCenter
                    ) {
                        Box(
                            Modifier.padding(bottom = 5.dp).width(44.dp).height(4.dp)
                                .background(Color.Gray.copy(alpha = 0.45f), androidx.compose.foundation.shape.RoundedCornerShape(2.dp))
                        )
                    }
                }
            }

            if (tab != 1) {
                Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                    when (tab) {
                        0 -> if (isList) WorkListScreen(mode, onScan = { scanFor = "wl" }) else AppTab(onCamera = { scanFor = "info" }, goSite = { st.tab = 1 })
                        else -> Column(Modifier.fillMaxSize()) {
                            Row(Modifier.fillMaxWidth().padding(12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                OutlinedButton(onClick = { langDlg = true }, modifier = Modifier.weight(1f)) {
                                    Text("Язык сайта: " + if (CoglasWeb.trOn) "RU" else "DE")
                                }
                                OutlinedButton(onClick = { helpOpen = true }, modifier = Modifier.weight(1f)) { Text("Справка Info") }
                            }
                            // сотрудники настраивают вид окна и сбрасывают сканы, остальное — только администратор
                            Box(Modifier.weight(1f)) { SettingsTab(isAdmin) { } }
                        }
                    }
                }
            }
        }

        if (!navHideable) navBar(Modifier)
    }
}

@Composable
private fun CgTopBar(tab: Int, appPage: String, desktop: Boolean, onToggleView: () -> Unit, onBack: () -> Unit, onRefresh: () -> Unit, onHome: () -> Unit, onScan: () -> Unit, receive: Boolean = false, onSearch: () -> Unit = {}, receiveScan: (() -> Unit)? = null, compact: Boolean = false, titleOverride: String? = null) {
    // название открытого окна — по центру шапки
    val title = titleOverride ?: when (tab) {
        0 -> if (receive) "Прием товаров" else when (appPage) {
            "orders" -> "Заказы на приход"
            "info" -> "Infoscan"
            else -> if (appPage.startsWith("menu:")) (CoglasSchema.find(appPage.removePrefix("menu:"))?.ru ?: "App") else "App"
        }
        1 -> "Сайт"
        else -> "Настройки"
    }
    Surface(color = MaterialTheme.colorScheme.surface, shadowElevation = 3.dp) {
        Box(Modifier.fillMaxWidth().height(if (compact) 44.dp else 56.dp)) {
            Text(
                title,
                modifier = Modifier.align(Alignment.Center).padding(horizontal = 96.dp),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                textAlign = TextAlign.Center
            )
            // слева: «назад» как в iOS — шеврон и подпись
            Row(
                Modifier.align(Alignment.CenterStart)
                    .clickable(onClick = onBack)
                    .padding(start = 4.dp, end = 12.dp, top = 12.dp, bottom = 12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    Icons.AutoMirrored.Filled.KeyboardArrowLeft, contentDescription = "Назад",
                    tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(30.dp)
                )
                Text("Назад", color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.bodyLarge)
            }
            // справа: сканер (и обновление/вид, если нужно)
            Row(Modifier.align(Alignment.CenterEnd).padding(end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                if (tab == 1 && !compact) {
                    TextButton(onClick = onToggleView) { Text(if (desktop) "ПК" else "Моб.") }
                }
                if (!compact && (tab == 1 || (tab == 0 && appPage.isNotEmpty() && !receive))) {
                    IconButton(onClick = onRefresh) { Icon(Icons.Default.Refresh, contentDescription = "Обновить") }
                }
                if (tab == 1 && !compact) {
                    IconButton(onClick = onHome) { Icon(Icons.Default.Home, contentDescription = "Главная Coglas") }
                }
                if (receive && receiveScan != null) {
                    // «Прием товаров»: сканер на 10 минут — товары подряд, внизу срок годности последнего
                    TextButton(onClick = receiveScan) { Text("Скан") }
                }
                if (!receive) {
                    // в приеме товаров сканер и поиск — внутри окна, наверху кнопок нет
                    // кнопка сканера: на сайте — в поле сайта, в App — Infoscan
                    TextButton(onClick = onScan) { Text("Скан") }
                }
            }
        }
    }
}

// ---------------------------------------------------------------- общие кусочки

@Composable
private fun CgLoading(text: String) {
    Column(Modifier.fillMaxSize().padding(24.dp), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
        CircularProgressIndicator()
        Spacer(Modifier.height(12.dp))
        Text(text, style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable
private fun CgErrorBox(err: CgError, onRetry: () -> Unit, goSite: () -> Unit) {
    Column(
        Modifier.fillMaxSize().padding(24.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text(err.message ?: "Ошибка", textAlign = TextAlign.Center, color = MaterialTheme.colorScheme.error)
        Spacer(Modifier.height(16.dp))
        if (err.needSite) {
            Button(onClick = goSite, modifier = Modifier.fillMaxWidth().height(52.dp)) { Text("Открыть сайт и войти") }
            Spacer(Modifier.height(8.dp))
            OutlinedButton(onClick = onRetry, modifier = Modifier.fillMaxWidth().height(52.dp)) { Text("Повторить") }
        } else {
            Button(onClick = onRetry, modifier = Modifier.fillMaxWidth().height(52.dp)) { Text("Повторить") }
        }
    }
}

@Composable
internal fun CgCardView(card: CgCard) {
    Card(
        Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        elevation = CardDefaults.cardElevation(defaultElevation = 2.dp)
    ) {
        Column(Modifier.padding(14.dp)) {
            Text(card.title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
            card.lines.forEach {
                Spacer(Modifier.height(2.dp))
                Text(it, style = MaterialTheme.typography.bodyMedium)
            }
        }
    }
}

// ---------------------------------------------------------------- заказы

@Composable
private fun OrdersTab(goSite: () -> Unit) {
    val st = CoglasState
    LaunchedEffect(Unit) {
        if (st.orders == null && !st.ordersBusy && st.ordersErr == null) st.loadOrders()
    }
    if (st.openOrder != null) {
        OrderDetailView(goSite)
        return
    }
    val page = st.orders
    val err = st.ordersErr
    var oq by remember { mutableStateOf("") }
    when {
        page == null && err != null -> CgErrorBox(err, onRetry = { st.loadOrders() }, goSite = goSite)
        page == null -> CgLoading("Загружаю заказы…")
        else -> LazyColumn(
            Modifier.fillMaxSize(),
            contentPadding = PaddingValues(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            item {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        if (page.items.isEmpty()) "Заказов нет" else "Заказов: ${page.items.size} из ${page.total}",
                        style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f)
                    )
                    if (st.ordersBusy) CircularProgressIndicator(Modifier.width(22.dp).height(22.dp), strokeWidth = 2.dp)
                    else TextButton(onClick = { st.loadOrders() }) { Text("Обновить") }
                }
            }
            if (err != null) {
                item { Text(err.message ?: "Ошибка", color = MaterialTheme.colorScheme.error) }
            }
            item {
                OutlinedTextField(
                    value = oq, onValueChange = { oq = it }, singleLine = true,
                    placeholder = { Text("Поиск: номер заказа, поставщик") },
                    modifier = Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.large
                )
            }
            val needle = oq.trim().lowercase()
            val shownOrders = if (needle.isEmpty()) page.items else page.items.filter {
                (it.number + " " + it.supplier + " " + it.status + " " + it.planned).lowercase().contains(needle)
            }
            if (needle.isNotEmpty() && shownOrders.isEmpty()) {
                item { Text("Среди загруженных заказов ничего не найдено", color = MaterialTheme.colorScheme.onSurfaceVariant) }
            }
            items(shownOrders) { o ->
                Card(
                    onClick = { st.open(o) },
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                    elevation = CardDefaults.cardElevation(defaultElevation = 2.dp)
                ) {
                    Column(Modifier.padding(14.dp)) {
                        Text(o.number, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                        if (o.supplier.isNotEmpty()) Text(o.supplier, style = MaterialTheme.typography.bodyMedium)
                        Spacer(Modifier.height(4.dp))
                        val meta = listOfNotNull(
                            o.planned.takeIf { it.isNotEmpty() }?.let { "план $it" },
                            o.status.takeIf { it.isNotEmpty() },
                            o.positions.takeIf { it >= 0 }?.let { "поз. $it" }
                        ).joinToString(" · ")
                        Text(meta, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        }
    }
}

@Composable
private fun OrderDetailView(goSite: () -> Unit) {
    val st = CoglasState
    val o = st.openOrder ?: return
    val d = st.detail
    val err = st.detailErr
    val ctx = LocalContext.current
    if (st.receiveOpen && d != null) {
        ReceiveScreen(remember(o.id) { ReceiveStore.forOrder(ctx, o, d) })
        return
    }
    Column(Modifier.fillMaxSize()) {
        when {
            err != null -> CgErrorBox(err, onRetry = { st.open(o) }, goSite = goSite)
            d == null -> CgLoading("Загружаю заказ ${o.number}…")
            else -> LazyColumn(
                Modifier.fillMaxSize(),
                contentPadding = PaddingValues(12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                // единственная кнопка заказа
                item {
                    Button(
                        onClick = { st.receiveStep = 0; st.receiveOpen = true },
                        enabled = d.positions.isNotEmpty(),
                        modifier = Modifier.fillMaxWidth().height(56.dp)
                    ) { Text("Прием товаров", style = MaterialTheme.typography.titleMedium) }
                }
                item {
                    Card(
                        Modifier.fillMaxWidth(),
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                        elevation = CardDefaults.cardElevation(defaultElevation = 2.dp)
                    ) {
                        Column(Modifier.padding(14.dp)) {
                            Text("Заказ ${d.number}", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                            d.header.forEach { (k, v) ->
                                Spacer(Modifier.height(6.dp))
                                Text(k, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                Text(v, style = MaterialTheme.typography.bodyMedium)
                            }
                        }
                    }
                }
                item {
                    Text(
                        "Позиции: ${d.total} · ✓ готово ${d.done} · в работе ${d.proc} · создано ${d.created}" +
                            (if (d.shown < d.total) "\n(показано ${d.shown} из ${d.total})" else ""),
                        style = MaterialTheme.typography.titleSmall
                    )
                }
                items(d.positions) { p ->
                    Card(
                        Modifier.fillMaxWidth(),
                        colors = CardDefaults.cardColors(
                            containerColor = if (p.done) MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.45f)
                            else MaterialTheme.colorScheme.surface
                        ),
                        elevation = CardDefaults.cardElevation(defaultElevation = 1.dp)
                    ) {
                        Column(Modifier.padding(12.dp)) {
                            Text(
                                "${p.number}. " + (if (p.done) "✓ " else "") + p.title,
                                style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium
                            )
                            if (p.details.isNotEmpty()) {
                                Spacer(Modifier.height(2.dp))
                                Text(p.details, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                    }
                }
            }
        }
    }
}

// ---------------------------------------------------------------- Infoscan

@Composable
private fun InfoscanTab(onCamera: () -> Unit, goSite: () -> Unit) {
    val st = CoglasState
    val focus = LocalFocusManager.current
    val doSearch = { focus.clearFocus(); st.search(st.query) }
    Column(Modifier.fillMaxSize().padding(12.dp)) {
        OutlinedTextField(
            value = st.query,
            onValueChange = { st.query = it },
            label = { Text("Штрихкод / номер LE") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            keyboardActions = KeyboardActions(onSearch = { doSearch() })
        )
        Spacer(Modifier.height(8.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = doSearch, enabled = !st.scanBusy, modifier = Modifier.weight(1f).height(52.dp)) { Text("Найти") }
            OutlinedButton(onClick = onCamera, modifier = Modifier.weight(1f).height(52.dp)) { Text("Сканировать") }
        }
        Spacer(Modifier.height(8.dp))

        val scan = st.scan
        val err = st.scanErr
        when {
            st.scanBusy -> CgLoading("Ищу: ${st.scanned} …")
            err != null -> CgErrorBox(err, onRetry = { st.search(st.scanned) }, goSite = goSite)
            scan == null -> Text(
                "Введите штрихкод или номер LE (паллеты, ящика) либо отсканируйте камерой — покажу, что это, где лежит и что внутри.",
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            scan.entities.isEmpty() -> Text("Ничего не найдено по коду: ${st.scanned}", style = MaterialTheme.typography.bodyLarge)
            else -> LazyColumn(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                items(scan.entities) { CgCardView(it) }
                if (scan.contents.isNotEmpty() || scan.contentTotal > 0) {
                    item {
                        Text("Содержимое (${scan.contentTotal})", style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(top = 4.dp))
                    }
                    items(scan.contents) { CgCardView(it) }
                }
            }
        }
    }
}

// ---------------------------------------------------------------- вкладка App

@Composable
private fun AppTab(onCamera: () -> Unit, goSite: () -> Unit) {
    val st = CoglasState
    when (st.appPage) {
        "orders" -> OrdersTab(goSite)
        "info" -> InfoscanTab(onCamera, goSite)
        "barcodes" -> { val c = LocalContext.current; BarcodeListScreen(remember { Prefs(c) }) { st.appPage = "" } }
        else -> if (st.appPage.startsWith("menu:")) MenuWorkScreen(st.appPage.removePrefix("menu:")) else AppHome()
    }
}

/** Пункт меню System сайта: de — немецкое название на сайте, ru — название в App. */
internal data class MenuItem(val de: String, val ru: String)
internal data class MenuGroup(val title: String, val items: List<MenuItem>)

/** Меню System сайта Coglas (снято с окна System). Группы названы по смыслу и порядку пунктов. */
internal val SYSTEM_MENU = listOf(
    MenuGroup("Справочники", listOf(
        MenuItem("Anhänge", "Вложения"),
        MenuItem("Artikel", "Артикулы"),
        MenuItem("Checklistenvorlagen", "Шаблоны чек-листов"),
        MenuItem("Geschäftspartner", "Партнёры"),
        MenuItem("Ladehilfsmitteltypen", "Типы паллет и тары")
    )),
    MenuGroup("Рабочее место", listOf(
        MenuItem("Aktuelle Arbeitsstation", "Текущая рабочая станция"),
        MenuItem("Arbeitsstationen", "Рабочие станции"),
        MenuItem("Bildschirmskalierung", "Масштаб экрана"),
        MenuItem("Mein Profil", "Мой профиль")
    )),
    MenuGroup("Склад", listOf(
        MenuItem("Infoscan", "Инфоскан"),
        MenuItem("Lagerübersicht", "Обзор склада"),
        MenuItem("Shopfloor", "Shopfloor"),
        MenuItem("Bestandsbewegungen", "Движение запасов"),
        MenuItem("Chargenverfolgung", "Отслеживание партий"),
        MenuItem("Inventuraufträge", "Задания инвентаризации"),
        MenuItem("Inventurlisten", "Списки инвентаризации"),
        MenuItem("Inventurzählung", "Подсчёт инвентаризации"),
        MenuItem("Vorwarnzeit Haltbarkeit", "Предупреждение о сроке годности")
    )),
    MenuGroup("Приход", listOf(
        MenuItem("Bestellungen", "Заказы"),
        MenuItem("Lieferscheine", "Накладные"),
        MenuItem("Wareneingänge", "Приходы товара")
    )),
    MenuGroup("Комплектация", listOf(
        MenuItem("Kommissionierleitstand", "Пульт комплектации"),
        MenuItem("Kommissionierung", "Комплектация")
    )),
    MenuGroup("Перемещение и транспорт", listOf(
        MenuItem("Lagereinheit umlagern", "Переместить складскую единицу"),
        MenuItem("Transport", "Транспорт"),
        MenuItem("Transportleitstand", "Пульт транспорта"),
        MenuItem("Vorholungsbedarfe", "Потребность в подвозе")
    )),
    MenuGroup("Отгрузка", listOf(
        MenuItem("Kundenaufträge", "Заказы клиентов"),
        MenuItem("Scan, Label & Ship", "Скан, этикетка и отправка"),
        MenuItem("Verladung", "Погрузка"),
        MenuItem("Verpackung", "Упаковка"),
        MenuItem("Warenausgänge", "Отгрузки")
    )),
    MenuGroup("Прочее", listOf(
        MenuItem("About", "О программе")
    ))
)

/** Карточка админа: собрать данные сайта (меню System и его страницы) для построения экранов App. */
@Composable
internal fun ScanCard() {
    val ctx = LocalContext.current
    @Suppress("UNUSED_VARIABLE") val ver = CoglasSchema.version
    val all = CoglasSchema.all()
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        elevation = CardDefaults.cardElevation(defaultElevation = 1.dp)
    ) {
        Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Данные сайта для App", style = MaterialTheme.typography.titleSmall)
            Text(
                "Страниц собрано: ${CoglasSchema.scannedCount()} из ${all.size}",
                style = MaterialTheme.typography.bodyMedium
            )
            if (CoglasScan.running) {
                val p = if (CoglasScan.total > 0) CoglasScan.done / CoglasScan.total.toFloat() else 0f
                LinearProgressIndicator(progress = { p }, modifier = Modifier.fillMaxWidth())
                Text(CoglasScan.status, style = MaterialTheme.typography.bodySmall)
                OutlinedButton(onClick = { CoglasScan.stop() }) { Text("Остановить") }
            } else {
                if (CoglasScan.status.isNotEmpty()) Text(CoglasScan.status, style = MaterialTheme.typography.bodySmall)
                Button(onClick = { CoglasScan.start(ctx) }, modifier = Modifier.fillMaxWidth()) { Text("Собрать данные сайта") }
                if (CoglasSchema.scannedCount() > 0) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(onClick = { cgShare(ctx, CoglasSchema.report()) }, modifier = Modifier.weight(1f)) { Text("Отправить данные") }
                        OutlinedButton(onClick = { cgCopy(ctx, CoglasSchema.report()) }, modifier = Modifier.weight(1f)) { Text("Копировать") }
                    }
                }
            }
            Text(
                "Сканер только открывает пункты меню System и читает заголовки, кнопки, вкладки, столбцы и названия полей. " +
                    "Ничего не нажимает, не вводит и не сохраняет на сайте; значения из таблиц не читает. " +
                    "Войдите на вкладке «Сайт» и не закрывайте окно Coglas, пока идёт сбор.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

// ---------------------------------------------------------------- настройки (только админ)

/** Отчёт файлом .txt: длинный текст не обрезается, как при копировании в мессенджер. */
private fun cgShareFile(ctx: Context, text: String) {
    try {
        val dir = java.io.File(ctx.cacheDir, "export").also { it.mkdirs() }
        val f = java.io.File(dir, "coglas_report.txt")
        f.writeText(text, Charsets.UTF_8)
        val uri = androidx.core.content.FileProvider.getUriForFile(ctx, "${ctx.packageName}.files", f)
        val i = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_STREAM, uri)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        ctx.startActivity(Intent.createChooser(i, "Отправить файл").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    } catch (e: Exception) {
        android.widget.Toast.makeText(ctx, "Не удалось создать файл", android.widget.Toast.LENGTH_SHORT).show()
    }
}

private fun cgCopy(ctx: Context, text: String) {
    val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
    cm.setPrimaryClip(ClipData.newPlainText("coglas", text))
    Toast.makeText(ctx, "Скопировано", Toast.LENGTH_SHORT).show()
}

private fun cgShare(ctx: Context, text: String) {
    val i = Intent(Intent.ACTION_SEND).apply {
        type = "text/plain"
        putExtra(Intent.EXTRA_TEXT, text)
    }
    ctx.startActivity(Intent.createChooser(i, "Поделиться").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
}

@Composable
private fun PageLines(label: String, v: List<String>) {
    if (v.isEmpty()) return
    Spacer(Modifier.height(6.dp))
    Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    Text(v.joinToString(" · "), style = MaterialTheme.typography.bodySmall)
}

@Composable
private fun PageCard(p: CgPage) {
    var open by remember(p.key) { mutableStateOf(false) }
    val app = p.inApp()
    Card(
        onClick = { open = !open },
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = if (app.isNotEmpty()) MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.45f)
            else MaterialTheme.colorScheme.surface
        ),
        elevation = CardDefaults.cardElevation(defaultElevation = 1.dp)
    ) {
        Column(Modifier.padding(12.dp)) {
            Text(p.title.ifEmpty { p.key }, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
            Text(p.key, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.height(2.dp))
            Text(
                (if (app.isEmpty()) "В App: нет — нужно сделать" else "В App: есть ($app)") +
                    " · заходов ${p.visits} · API ${p.apis.size}",
                style = MaterialTheme.typography.bodySmall,
                color = if (app.isEmpty()) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant
            )
            if (open) {
                PageLines("Меню", p.menu)
                PageLines("Заголовки", p.headings)
                PageLines("Кнопки", p.buttons)
                PageLines("Поля", p.fields)
                if (p.inputs > 0 || p.tables > 0) PageLines("Элементы", listOf("полей ввода ${p.inputs}", "таблиц ${p.tables}"))
                PageLines("Запросы API", p.apis)
            }
        }
    }
}

@Composable
private fun SettingsTab(admin: Boolean, goSite: () -> Unit) {
    val st = CoglasState
    val ctx = LocalContext.current
    var clickDialog by remember { mutableStateOf(false) }
    var clickText by remember { mutableStateOf("") }
    var dev by remember { mutableStateOf(false) }
    var showPages by remember { mutableStateOf(false) }
    @Suppress("UNUSED_VARIABLE") val ver = CoglasPages.version
    val pages = CoglasPages.list()

    val result = st.tool
    if (result.isNotEmpty()) {
        Column(Modifier.fillMaxSize().padding(12.dp)) {
            Surface(
                Modifier.weight(1f).fillMaxWidth(),
                color = MaterialTheme.colorScheme.surfaceVariant,
                shape = androidx.compose.foundation.shape.RoundedCornerShape(12.dp)
            ) {
                SelectionContainer {
                    Text(
                        result,
                        modifier = Modifier.verticalScroll(rememberScrollState()).padding(12.dp),
                        fontFamily = FontFamily.Monospace, fontSize = 11.sp
                    )
                }
            }
            Spacer(Modifier.height(8.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { cgCopy(ctx, result) }, modifier = Modifier.weight(1f)) { Text("Копировать") }
                OutlinedButton(onClick = { cgShare(ctx, result) }, modifier = Modifier.weight(1f)) { Text("Поделиться") }
                OutlinedButton(onClick = { cgShareFile(ctx, result) }, modifier = Modifier.weight(1f)) { Text("Файлом") }
                Button(onClick = { st.tool = "" }, modifier = Modifier.weight(1f)) { Text("Закрыть") }
            }
        }
        return
    }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        // ---- перевод сайта ----
        Card(
            Modifier.fillMaxWidth(),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            elevation = CardDefaults.cardElevation(defaultElevation = 2.dp)
        ) {
            Column(Modifier.padding(14.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Перевод сайта на русский", style = MaterialTheme.typography.titleMedium)
                        Text(
                            "Словарь + ИИ. Артикулы, коды и номера не меняются.",
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Switch(checked = CoglasWeb.trOn, onCheckedChange = { CoglasWeb.setTranslate(ctx, it); st.tab = 1 })
                }
                val note = CoglasWeb.trNote
                Spacer(Modifier.height(6.dp))
                Text(
                    if (note.isNotEmpty()) note else "В памяти переводов: ${CoglasTr.cacheSize(ctx)} фраз",
                    style = MaterialTheme.typography.bodySmall,
                    color = if (note.isNotEmpty()) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.height(8.dp))
                Button(
                    onClick = { CoglasWeb.retryTranslate(true); st.tab = 1 },
                    enabled = CoglasWeb.trOn,
                    modifier = Modifier.fillMaxWidth().height(52.dp)
                ) { Text("Перевести страницу полностью") }
                Text(
                    "Обычный перевод пропускает длинные строки, строки с цифрами и слова ЗАГЛАВНЫМИ. Эта кнопка переводит и их (до перезагрузки страницы).",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 4.dp)
                )
                Spacer(Modifier.height(8.dp))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = { CoglasWeb.retryTranslate(false); st.tab = 1 }, modifier = Modifier.weight(1f)) { Text("Перевести заново") }
                    OutlinedButton(onClick = { CoglasTr.clearCache(ctx); CoglasWeb.trNote = "Память переводов очищена" }, modifier = Modifier.weight(1f)) { Text("Очистить память") }
                }
            }
        }

        // ---- вид сайта ----
        Card(
            Modifier.fillMaxWidth(),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            elevation = CardDefaults.cardElevation(defaultElevation = 2.dp)
        ) {
            Row(Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Вид сайта: ПК", style = MaterialTheme.typography.titleMedium)
                    Text(
                        "Сайт рисуется как на большом мониторе (широкая страница), масштаб меняется щипком. Тот же переключатель есть вверху вкладки «Сайт».",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Switch(checked = CoglasWeb.desktop, onCheckedChange = { CoglasWeb.setDesktop(ctx, it); st.tab = 1 })
            }
        }

        // ---- тёмная тема сайта ----
        Card(
            Modifier.fillMaxWidth(),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            elevation = CardDefaults.cardElevation(defaultElevation = 2.dp)
        ) {
            Row(Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Тёмная тема сайта", style = MaterialTheme.typography.titleMedium)
                    Text(
                        "Светлые фоны сайта становятся тёмными, чёрный текст — светлым. Картинки, фото и штрихкоды остаются как есть. Применяется сразу.",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Switch(checked = CoglasWeb.dark, onCheckedChange = { CoglasWeb.setDark(ctx, it) })
            }
        }

        // ---- уведомления поверх сайта ----
        Card(
            Modifier.fillMaxWidth(),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            elevation = CardDefaults.cardElevation(defaultElevation = 2.dp)
        ) {
            Column(Modifier.padding(14.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Уведомления на экране", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                    Switch(checked = CoglasWeb.appNotices, onCheckedChange = { CoglasWeb.setAppNotices(ctx, it) })
                }
                Text(
                    if (CoglasWeb.appNotices) "Включено: галочка после сканирования и сообщения сайта показывает приложение. Применяется сразу."
                    else "Отключено: уведомления показывает сам сайт, как в браузере; приложение ничего не рисует.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                listOf(
                    0 to "Крупные по центру экрана (как раньше)",
                    1 to "Компактные: узкая полоса сверху, маленькая галочка",
                    2 to "Только сообщения, без значка после сканирования"
                ).forEach { (v, label) ->
                    Row(
                        Modifier.fillMaxWidth().clickable(enabled = CoglasWeb.appNotices) { CoglasWeb.setNoticeStyle(ctx, v) },
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        RadioButton(selected = CoglasWeb.noticeStyle == v, enabled = CoglasWeb.appNotices, onClick = { CoglasWeb.setNoticeStyle(ctx, v) })
                        Text(label, style = MaterialTheme.typography.bodyMedium)
                    }
                }
            }
        }

        // ---- сброс сохранённых сканов ----
        ScanResetCard()

        // ---- вид списков сайта ----
        Card(
            Modifier.fillMaxWidth(),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            elevation = CardDefaults.cardElevation(defaultElevation = 2.dp)
        ) {
            Column(Modifier.padding(14.dp)) {
                Text("Вид списков", style = MaterialTheme.typography.titleMedium)
                Text(
                    "Как выглядят строки-позиции на сайте. Применяется сразу.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                listOf(
                    0 to "Обычный (как на сайте)",
                    1 to "1. Компактная карточка (2–3 строки) — текст слева, фото справа, кнопки в ряд снизу",
                    2 to "2. Одна строка — номер и название, остальное по нажатию"
                ).forEach { (v, label) ->
                    Row(
                        Modifier.fillMaxWidth().clickable { CoglasWeb.setListView(ctx, v) },
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        RadioButton(selected = CoglasWeb.listView == v, onClick = { CoglasWeb.setListView(ctx, v) })
                        Text(label, style = MaterialTheme.typography.bodyMedium)
                    }
                }
                Text(
                    "3. Свой список в приложении — будет добавлен позже.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }

        // ---- сканер ----
        if (admin) {
            Card(
                Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                elevation = CardDefaults.cardElevation(defaultElevation = 2.dp)
            ) {
                Row(Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Сканер приложения на сайте", style = MaterialTheme.typography.titleMedium)
                        Text(
                            "Когда сайт просит камеру, открывается сканер приложения (с ИИ), а код подставляется в поле страницы. Выключите, чтобы сайт использовал свою камеру.",
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Switch(checked = CoglasWeb.nativeScan, onCheckedChange = { CoglasWeb.setNativeScan(ctx, it) })
                }
            }
        }

        // ---- плавающие кнопки ----
        Card(
            Modifier.fillMaxWidth(),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            elevation = CardDefaults.cardElevation(defaultElevation = 2.dp)
        ) {
            Row(Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Поиск сверху", style = MaterialTheme.typography.titleMedium)
                    Text(
                        "Включено: сайт прокручивается так, чтобы поле поиска было наверху экрана. Выключено: сайт как есть.",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Switch(checked = CoglasWeb.searchTop, onCheckedChange = { CoglasWeb.switchSearchTop(ctx, it) })
            }
        }
        Card(
            Modifier.fillMaxWidth(),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            elevation = CardDefaults.cardElevation(defaultElevation = 2.dp)
        ) {
            Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Плавающие кнопки «Назад» и «Скан»", style = MaterialTheme.typography.titleMedium)
                        Text(
                            "Включено: кнопки приложения лежат поверх сайта, их можно перетащить пальцем в любое место. Выключено: кнопок на экране нет.",
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Switch(checked = CoglasWeb.fabs, onCheckedChange = { CoglasWeb.setFabs(ctx, it) })
                }
                if (CoglasWeb.fabs) {
                    TextButton(onClick = { CoglasWeb.resetFabs(ctx) }) { Text("Вернуть кнопки на место") }
                }
            }
        }

        OutlinedButton(onClick = { Diag.share(ctx) }, modifier = Modifier.fillMaxWidth()) { Text("Отправить отчёт о сбоях") }

        // дальше — настройки работы и разработчика: сотрудникам не показываются
        if (!admin) return@Column

        // ---- сканер в заказе: GTIN-фильтр ----
        Card(
            Modifier.fillMaxWidth(),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            elevation = CardDefaults.cardElevation(defaultElevation = 2.dp)
        ) {
            Row(Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Сканер в заказе: поиск по GTIN", style = MaterialTheme.typography.titleMedium)
                    Text(
                        "В окне заказа (позиции) код сам вставляется в фильтр «Артикул GTIN» (фильтр открывается автоматически), сайт находит товар, и приложение ставит галочку. Перед каждым новым кодом поле очищается. Выключено — код вставляется как раньше.",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Switch(checked = CoglasWeb.gtinMode, onCheckedChange = { CoglasWeb.setGtinMode(ctx, it) })
            }
        }

        // ---- страницы сайта для развития App ----
        Card(
            Modifier.fillMaxWidth(),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            elevation = CardDefaults.cardElevation(defaultElevation = 2.dp)
        ) {
            Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Страницы сайта для развития App", style = MaterialTheme.typography.titleMedium)
                val todo = pages.count { it.inApp().isEmpty() }
                Text(
                    if (pages.isEmpty()) "Пока пусто. Походите по разделам во вкладке «Сайт» — страницы, кнопки, поля и запросы записываются сами."
                    else "Страниц: ${pages.size} · уже в App: ${pages.size - todo} · нужно сделать: $todo",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Button(
                    onClick = { CoglasWeb.snapshot { Toast.makeText(ctx, "Данные страницы сохранены", Toast.LENGTH_SHORT).show() } },
                    modifier = Modifier.fillMaxWidth().height(48.dp)
                ) { Text("Снять данные открытой страницы") }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(
                        onClick = { st.tool = CoglasPages.report() },
                        enabled = pages.isNotEmpty(), modifier = Modifier.weight(1f)
                    ) { Text("Отчёт") }
                    OutlinedButton(
                        onClick = { showPages = !showPages },
                        enabled = pages.isNotEmpty(), modifier = Modifier.weight(1f)
                    ) { Text(if (showPages) "Скрыть список" else "Список") }
                    OutlinedButton(
                        onClick = { CoglasPages.clear() },
                        enabled = pages.isNotEmpty(), modifier = Modifier.weight(1f)
                    ) { Text("Очистить") }
                }
                OutlinedButton(
                    onClick = {
                        CoglasPages.exportFile { ok ->
                            Toast.makeText(
                                ctx,
                                if (ok) "Сохранено: Загрузки / coglas_report.txt" else "Не удалось сохранить файл",
                                Toast.LENGTH_LONG
                            ).show()
                        }
                    },
                    enabled = pages.isNotEmpty(), modifier = Modifier.fillMaxWidth()
                ) { Text("Сохранить файл в «Загрузки»") }
                if (showPages) pages.forEach { PageCard(it) }
            }
        }

        // ---- инструменты разработчика (свёрнуты) ----
        OutlinedButton(onClick = { dev = !dev }, modifier = Modifier.fillMaxWidth().height(48.dp)) {
            Text(if (dev) "Скрыть инструменты разработчика" else "Инструменты разработчика")
        }
        if (dev) {
            Card(
                Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                elevation = CardDefaults.cardElevation(defaultElevation = 2.dp)
            ) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = { CoglasWeb.probe(ctx) { st.tool = it.ifEmpty { "Пусто" } } }, modifier = Modifier.fillMaxWidth().height(48.dp)) {
                        Text("Разведка: кнопки и поля страницы")
                    }
                    Button(onClick = { CoglasWeb.pageText { st.tool = it.ifEmpty { "Пусто" } } }, modifier = Modifier.fillMaxWidth().height(48.dp)) {
                        Text("Текст страницы")
                    }
                    Button(
                        onClick = {
                            val n = CoglasWeb.bridge.size()
                            st.tool = if (n == 0) "Лог пуст. Походите по сайту (откройте заказ, поиск и т.д.), затем снова нажмите «Лог запросов»."
                            else "Запросов в логе: $n\n(данные входа и токены скрыты)\n\n" + CoglasWeb.bridge.dump()
                        },
                        modifier = Modifier.fillMaxWidth().height(48.dp)
                    ) { Text("Лог запросов сайта") }
                    Button(onClick = { clickDialog = true }, modifier = Modifier.fillMaxWidth().height(48.dp)) { Text("Нажать кнопку по тексту") }
                    OutlinedButton(
                        onClick = { st.tool = if (CoglasWeb.lastRaw.isEmpty()) "Пусто" else CoglasWeb.lastRaw.take(60000) },
                        modifier = Modifier.fillMaxWidth().height(48.dp)
                    ) { Text("Raw: последний ответ сервера") }
                    OutlinedButton(
                        onClick = { CoglasWeb.bridge.clear(); Toast.makeText(ctx, "Лог очищен", Toast.LENGTH_SHORT).show() },
                        modifier = Modifier.fillMaxWidth().height(48.dp)
                    ) { Text("Очистить лог") }
                }
            }
        }

        OutlinedButton(onClick = { CoglasWeb.home(); goSite() }, modifier = Modifier.fillMaxWidth().height(48.dp)) {
            Text("Открыть главную Coglas")
        }
        HorizontalDivider()
    }

    if (clickDialog) {
        AlertDialog(
            onDismissRequest = { clickDialog = false },
            title = { Text("Нажать по тексту") },
            text = {
                OutlinedTextField(
                    value = clickText, onValueChange = { clickText = it }, singleLine = true,
                    label = { Text("Текст кнопки, например: Lager") }
                )
            },
            confirmButton = {
                Button(onClick = {
                    val t = clickText.trim()
                    clickDialog = false
                    if (t.isNotEmpty()) CoglasWeb.click(ctx, t) { st.tool = it.ifEmpty { "Пусто" } }
                }) { Text("Нажать") }
            },
            dismissButton = { TextButton(onClick = { clickDialog = false }) { Text("Отмена") } }
        )
    }
}


/** Плавающие кнопки «Назад» и «Скан»: положение хранится в долях экрана, перетаскиваются пальцем. */
@Composable
private fun FloatingButtons(onBack: () -> Unit, onBackLong: () -> Unit, onScan: () -> Unit, showScan: Boolean = true) {
    val ctx = LocalContext.current
    val sp = remember { ctx.applicationContext.getSharedPreferences("coglas_tr", Context.MODE_PRIVATE) }
    androidx.compose.foundation.layout.BoxWithConstraints(Modifier.fillMaxSize()) {
        val w = constraints.maxWidth.toFloat()
        val h = constraints.maxHeight.toFloat()
        // «→» стоит рядом с «←» и перемещается вместе с ней
        // ещё одна «→» — на окне с кнопкой «Buchen»
        val dn = CoglasWeb.dnOnPage
        val buchen = CoglasWeb.buchenOnPage
        val homeMode = CoglasWeb.homeMode
        // места постоянные: «←», оранжевая «Скан», «→». Стрелки появляются и пропадают, ничего не сдвигая.
        val next: @Composable (Modifier) -> Unit = { drag ->
            Box(Modifier.size(48.dp)) {
                if (showScan) Surface(
                    onClick = onScan,
                    modifier = drag.size(48.dp),
                    shape = androidx.compose.foundation.shape.RoundedCornerShape(14.dp),
                    color = Color(0xFFFFA000),
                    contentColor = Color.Black,
                    shadowElevation = 6.dp
                ) { Box(contentAlignment = Alignment.Center) { Text("Скан", fontSize = 13.sp) } }
            }
            Box(Modifier.size(48.dp)) {
                if (buchen) BuchenArrow() else if (dn) SiteArrow()
                // действия на странице нет: «→» возвращает в окно, закрытое «←»; некуда — серая
                else ForwardArrow()
            }
        }
        // крест: «домик» всегда над «Скан», «Переместить всё» над «домиком», по бокам стрелки, остальное — под «Скан»
        val moveAll: (@Composable () -> Unit)? = if (MoveAll.visible && (buchen || homeMode)) ({
            Surface(
                onClick = { MoveAll.start(ctx) },
                modifier = Modifier.size(width = 104.dp, height = 48.dp),
                shape = androidx.compose.foundation.shape.RoundedCornerShape(14.dp),
                color = MaterialTheme.colorScheme.primaryContainer,
                shadowElevation = 6.dp
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Text(if (MoveAll.running) "Перемещаю…" else "Переместить всё", fontSize = 12.sp, textAlign = TextAlign.Center)
                }
            }
        }) else null
        val below: @Composable () -> Unit = {
            // вторая «→», когда нужны обе
            if (buchen && dn) SiteArrow()
            if (Skipped.visible) SkippedButton()
        }
        DragFab(sp, "fab_back", 0.78f, 0.90f, w, h, onBack, next, below, above = {
            if (CoglasWeb.shelfOnPage) {
                ShelfButton("Переместить отмеченные") { CoglasWeb.shelfStart("sel") }
                ShelfButton("Переместить всё") { CoglasWeb.shelfStart("total") }
            } else moveAll?.invoke()
            if (CoglasWeb.articleOnPage.isNotEmpty()) {
                val labelCtx = LocalContext.current
                ShelfButton("Etikett в Chrome") { ChromeLabel.open(labelCtx, CoglasWeb.articleOnPage) }
            }
            HomeArrow()
        }, onLongClick = onBackLong) {
            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Назад")
        }
    }
}

/** «Домик» после «Buchen»: пять раз «Назад» на сайте, потом на этом месте снова «→». */
@Composable
private fun HomeArrow(modifier: Modifier = Modifier) {
    Surface(
        onClick = { CoglasWeb.homeFiveBack() },
        enabled = !CoglasWeb.homeRunning,
        modifier = modifier.size(48.dp),
        shape = androidx.compose.foundation.shape.RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.primaryContainer,
        contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
        shadowElevation = 6.dp
    ) {
        Box(contentAlignment = Alignment.Center) {
            if (CoglasWeb.homeRunning) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
            else Icon(Icons.Filled.Home, contentDescription = "На главную")
        }
    }
}

@Composable
private fun ForwardArrow() {
    val ctx = LocalContext.current
    val active = SiteForward.stack.isNotEmpty() && !SiteForward.running
    Surface(
        onClick = { SiteForward.open(ctx) },
        enabled = active,
        modifier = Modifier.size(48.dp),
        shape = androidx.compose.foundation.shape.RoundedCornerShape(14.dp),
        color = if (active) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant,
        contentColor = if (active) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.outline,
        shadowElevation = 6.dp
    ) {
        Box(contentAlignment = Alignment.Center) {
            if (SiteForward.running) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
            else Icon(Icons.AutoMirrored.Filled.ArrowForward, contentDescription = "Вернуться в закрытое окно")
        }
    }
}

/** «→»: нажимает на сайте «Lieferschein … hinzufügen (Pos)», «Manuelle Vereinnahmung (Pos) offener Menge» или «Verarbeiten». */
@Composable
private fun SiteArrow(modifier: Modifier = Modifier) {
    Surface(
        onClick = { CoglasWeb.addDeliveryNote() },
        modifier = modifier.size(48.dp),
        shape = androidx.compose.foundation.shape.RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.primaryContainer,
        shadowElevation = 6.dp
    ) {
        Box(contentAlignment = Alignment.Center) {
            Icon(Icons.AutoMirrored.Filled.ArrowForward, contentDescription = "Нажать кнопку сайта")
        }
    }
}

/**
 * «→» вместо нажатия «Buchen» на сайте: тап — жёлто-оранжевая, ещё тап — зелёная и «Buchen» нажимается.
 * Убрали с экрана (другое окно, кнопки «Buchen» больше нет) — снова обычная.
 */
@Composable
private fun BuchenArrow(modifier: Modifier = Modifier) {
    val ctx = LocalContext.current
    val step = CoglasWeb.buchenStep
    androidx.compose.runtime.DisposableEffect(Unit) { onDispose { CoglasWeb.buchenStep = 0 } }
    Surface(
        onClick = { CoglasWeb.buchenArrowTap(ctx) },
        modifier = modifier.size(48.dp),
        shape = androidx.compose.foundation.shape.RoundedCornerShape(14.dp),
        color = when (step) {
            1 -> Color(0xFFFFA000)
            2 -> Color(0xFF2E7D32)
            else -> MaterialTheme.colorScheme.primaryContainer
        },
        contentColor = when (step) {
            1 -> Color.Black
            2 -> Color.White
            else -> MaterialTheme.colorScheme.onPrimaryContainer
        },
        shadowElevation = 6.dp
    ) {
        Box(contentAlignment = Alignment.Center) {
            Icon(Icons.AutoMirrored.Filled.ArrowForward, contentDescription = "Провести (Buchen)")
        }
    }
}

/** Плавающая кнопка «Переместить всё» справа от кнопок «Buchen»; её можно перетащить пальцем. Исчезает после выполнения. */
@Composable
private fun MoveAllFab(modifier: Modifier) {
    val ctx = LocalContext.current
    var ox by remember { androidx.compose.runtime.mutableFloatStateOf(0f) }
    var oy by remember { androidx.compose.runtime.mutableFloatStateOf(0f) }
    androidx.compose.material3.ExtendedFloatingActionButton(
        onClick = { MoveAll.start(ctx) },
        modifier = modifier
            .padding(top = 80.dp, end = 12.dp)
            .offset { androidx.compose.ui.unit.IntOffset(ox.toInt(), oy.toInt()) }
            .pointerInput(Unit) {
                detectDragGestures { change, drag -> change.consume(); ox += drag.x; oy += drag.y }
            }
    ) { Text(if (MoveAll.running) "Перемещаю…" else "Переместить всё") }
}

@Composable
private fun ShelfButton(text: String, onClick: () -> Unit) {
    Surface(
        onClick = onClick,
        modifier = Modifier.size(width = 104.dp, height = 48.dp),
        shape = androidx.compose.foundation.shape.RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.primaryContainer,
        shadowElevation = 6.dp
    ) {
        Box(contentAlignment = Alignment.Center) { Text(text, fontSize = 12.sp, lineHeight = 14.sp, textAlign = TextAlign.Center) }
    }
}

@Composable
private fun DragFab(
    sp: android.content.SharedPreferences, key: String, defX: Float, defY: Float,
    w: Float, h: Float, onClick: () -> Unit, next: (@Composable (Modifier) -> Unit)? = null, below: (@Composable () -> Unit)? = null,
    above: (@Composable () -> Unit)? = null,
    onLongClick: (() -> Unit)? = null,
    content: @Composable () -> Unit
) {
    val tick = CoglasWeb.fabResetTick
    var fx by remember(key, tick) { androidx.compose.runtime.mutableFloatStateOf(sp.getFloat(key + "_x", defX)) }
    var fy by remember(key, tick) { androidx.compose.runtime.mutableFloatStateOf(sp.getFloat(key + "_y", defY)) }
    val sizePx = with(androidx.compose.ui.platform.LocalDensity.current) { 48.dp.toPx() }
    val maxX = (w - sizePx).coerceAtLeast(1f)
    val maxY = (h - sizePx).coerceAtLeast(1f)
    // ширина всегда на три кнопки, чтобы у края экрана ничего не прыгало
    val rowPx = if (next != null) with(androidx.compose.ui.platform.LocalDensity.current) { 160.dp.toPx() } else sizePx
    // место под кнопкой, что висит ниже: у нижнего края стрелки чуть приподнимаются, чтобы она поместилась
    val belowPx = with(androidx.compose.ui.platform.LocalDensity.current) { 112.dp.toPx() }
    val belowWidth = with(androidx.compose.ui.platform.LocalDensity.current) { 220.dp.toPx() }
    // сверху всегда место под «Переместить всё» и «домик», снизу постоянно оставлено место, чтобы группа не сдвигалась
    val abovePx = with(androidx.compose.ui.platform.LocalDensity.current) { 168.dp.toPx() }
    fun top() = (fy.coerceIn(0f, 1f) * maxY).coerceAtLeast(abovePx).coerceAtMost((maxY - belowPx).coerceAtLeast(0f))
    if (above != null) {
        Box(
            Modifier.offset {
                androidx.compose.ui.unit.IntOffset(
                    // колонка шириной 104 по середине над «Скан» (середина ряда — 80)
                    ((fx.coerceIn(0f, 1f) * maxX).coerceAtMost((w - rowPx).coerceAtLeast(0f)) + 28.dp.toPx()).toInt(),
                    (top() - abovePx).toInt()
                )
            }
        ) {
            // прижата к низу: «домик» стоит на одном месте, есть «Переместить всё» или нет
            androidx.compose.foundation.layout.Column(
                Modifier.width(104.dp).height(160.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp, Alignment.Bottom),
                horizontalAlignment = Alignment.CenterHorizontally
            ) { above() }
        }
    }
    if (below != null) {
        Box(
            Modifier.offset {
                androidx.compose.ui.unit.IntOffset(
                    // по середине под «Скан»
                    ((fx.coerceIn(0f, 1f) * maxX).coerceAtMost((w - rowPx).coerceAtLeast(0f)) + (rowPx - belowWidth) / 2)
                        .coerceIn(0f, (w - belowWidth).coerceAtLeast(0f)).toInt(),
                    (top() + sizePx + 8.dp.toPx()).toInt()
                )
            }
        ) {
            androidx.compose.foundation.layout.Column(
                Modifier.width(220.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) { below() }
        }
    }
    val dragMod = Modifier.pointerInput(key, tick, maxX, maxY) {
                detectDragGestures(
                    onDragEnd = { sp.edit().putFloat(key + "_x", fx).putFloat(key + "_y", fy).apply() }
                ) { change, drag ->
                    change.consume()
                    fx = (fx + drag.x / maxX).coerceIn(0f, 1f)
                    fy = (fy + drag.y / maxY).coerceIn(0f, 1f)
                }
            }
    Row(
        Modifier.offset {
            androidx.compose.ui.unit.IntOffset(
                (fx.coerceIn(0f, 1f) * maxX).coerceAtMost((w - rowPx).coerceAtLeast(0f)).toInt(),
                top().toInt()
            )
        },
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
    Surface(
        modifier = Modifier
            .size(48.dp)
            .pointerInput(key, tick) {
                detectTapGestures(onTap = { onClick() }, onLongPress = onLongClick?.let { long -> { _ -> long() } })
            }
            .then(dragMod),
        shape = androidx.compose.foundation.shape.RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.primaryContainer,
        shadowElevation = 6.dp
    ) {
        Box(contentAlignment = Alignment.Center) { content() }
    }
    next?.invoke(dragMod)
    }
}


/** Штрих-код отсканирован и товар найден: значок штрих-кода, лазерная полоса проходит сверху вниз и обратно, код «зеленеет». */
@Composable
private fun FoundCheck() {
    val tick = CoglasWeb.foundTick
    var show by remember { mutableStateOf(false) }
    val sweep = remember { androidx.compose.animation.core.Animatable(0f) }
    val pop = remember { androidx.compose.animation.core.Animatable(0.6f) }
    LaunchedEffect(tick) {
        if (tick > 0 && tick != CoglasWeb.seenFoundTick) {
            CoglasWeb.seenFoundTick = tick
            show = true
            pop.snapTo(0.6f)
            sweep.snapTo(0f)
            pop.animateTo(1f, androidx.compose.animation.core.tween(180))
            sweep.animateTo(1f, androidx.compose.animation.core.tween(420))
            sweep.animateTo(0f, androidx.compose.animation.core.tween(420))
            kotlinx.coroutines.delay(250)
            show = false
        }
    }
    if (show && CoglasWeb.noticeStyle != 2 && CoglasWeb.appNotices) {
        val compact = CoglasWeb.noticeStyle != 0
        val widths = remember { listOf(3, 1, 2, 1, 1, 3, 2, 1, 3, 1, 1, 2, 1, 3, 2, 1, 1, 2, 3, 1, 2, 1, 3) }
        Box(
            Modifier.fillMaxSize().then(if (compact) Modifier.padding(top = 64.dp, end = 12.dp) else Modifier),
            contentAlignment = if (compact) Alignment.TopEnd else Alignment.Center
        ) {
            Surface(
                shape = androidx.compose.foundation.shape.RoundedCornerShape(if (compact) 12.dp else 22.dp),
                color = Color(0xEE263238),
                shadowElevation = 10.dp,
                modifier = Modifier.size(if (compact) 52.dp else 150.dp).graphicsLayer(scaleX = pop.value, scaleY = pop.value)
            ) {
                Canvas(Modifier.fillMaxSize().padding(if (compact) 10.dp else 24.dp)) {
                    val total = widths.sum().toFloat()
                    val unit = size.width / total
                    val laserY = size.height * sweep.value
                    fun bars(c: Color) {
                        var x = 0f
                        widths.forEachIndexed { i, w ->
                            if (i % 2 == 0) drawRect(c, Offset(x, 0f), Size(w * unit, size.height))
                            x += w * unit
                        }
                    }
                    bars(Color.White)                                   // весь код
                    clipRect(0f, 0f, size.width, laserY) { bars(Color(0xFF66BB6A)) }  // пройденная лазером часть — зелёная
                    drawRect(Color(0xFFFF1744), Offset(-8f, laserY - 2f), Size(size.width + 16f, 4f))  // лазер
                }
            }
        }
    }
}

/** Синяя надпись с названием товара: появляется, когда сайт нашёл товар и приложение его отметило (с вибрацией). */
@Composable
private fun FoundBanner() {
    val tick = CoglasWeb.foundTextTick
    var show by remember { mutableStateOf(false) }
    LaunchedEffect(tick) {
        if (tick > 0 && tick != CoglasWeb.seenBannerTick) {
            CoglasWeb.seenBannerTick = tick
            show = true
            CoglasWeb.foundBannerShown = true
            try {
                kotlinx.coroutines.delay(3500)
            } finally {
                show = false
                CoglasWeb.foundBannerShown = false
            }
        }
    }
    if (show) {
        Box(Modifier.fillMaxSize().padding(top = 64.dp), contentAlignment = Alignment.TopCenter) {
            Surface(
                shape = androidx.compose.foundation.shape.RoundedCornerShape(24.dp),
                color = if (CoglasWeb.foundBad) Color(0xFFC62828) else Color(0xFF1565C0),
                shadowElevation = 6.dp,
                modifier = Modifier.padding(horizontal = 12.dp).clickable { show = false; CoglasWeb.foundBannerShown = false }
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)
                ) {
                    Icon(if (CoglasWeb.foundBad) Icons.Default.Close else Icons.Default.Check, contentDescription = null, tint = Color.White, modifier = Modifier.size(20.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(
                        if (CoglasWeb.foundBad || CoglasWeb.foundText.startsWith("Нашли")) CoglasWeb.foundText else "Отмечено: " + CoglasWeb.foundText,
                        color = Color.White,
                        style = MaterialTheme.typography.bodyMedium,
                        maxLines = 2
                    )
                }
            }
        }
    }
}

/** Зелёное уведомление сайта: 10 секунд на экране, нажатие плавно убирает его. Красные уведомления приложение не показывает вообще. */
@Composable
private fun NoticeOverlay() {
    val tick = CoglasWeb.noticeTick
    var show by remember { mutableStateOf(false) }
    var dismissTick by remember { mutableIntStateOf(0) }
    val alpha = remember { androidx.compose.animation.core.Animatable(1f) }
    LaunchedEffect(tick) {
        if (tick > 0 && tick != CoglasWeb.seenNoticeTick) {
            CoglasWeb.seenNoticeTick = tick
            if (CoglasWeb.noticeError || !CoglasWeb.appNotices) return@LaunchedEffect
            alpha.snapTo(1f)
            show = true
            kotlinx.coroutines.delay(10000)
            alpha.animateTo(0f, androidx.compose.animation.core.tween(400))
            show = false
        }
    }
    LaunchedEffect(dismissTick) {
        if (dismissTick > 0) {
            alpha.animateTo(0f, androidx.compose.animation.core.tween(350))
            show = false
        }
    }
    if (show && !CoglasWeb.noticeError && CoglasWeb.appNotices) {
        val col = Color(0xFF2E7D32)
        if (CoglasWeb.noticeStyle != 0) {
            // компактное уведомление: узкая полоса под верхней шапкой, центр экрана остаётся свободным
            Box(
                Modifier.fillMaxSize().padding(top = if (CoglasWeb.foundBannerShown) 112.dp else 64.dp),
                contentAlignment = Alignment.TopCenter
            ) {
                Surface(
                    shape = androidx.compose.foundation.shape.RoundedCornerShape(24.dp),
                    color = col,
                    shadowElevation = 6.dp,
                    modifier = Modifier.padding(horizontal = 12.dp).graphicsLayer(alpha = alpha.value).clickable { dismissTick++ }
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)
                    ) {
                        Icon(Icons.Default.Check, contentDescription = null, tint = Color.White, modifier = Modifier.size(20.dp))
                        Spacer(Modifier.width(8.dp))
                        Text(
                            CoglasWeb.noticeText,
                            color = Color.White,
                            style = MaterialTheme.typography.bodyMedium,
                            maxLines = 3
                        )
                    }
                }
            }
        } else {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    modifier = Modifier.padding(horizontal = 20.dp).graphicsLayer(alpha = alpha.value).clickable { dismissTick++ }
                ) {
                    Surface(
                        shape = androidx.compose.foundation.shape.CircleShape,
                        color = col,
                        shadowElevation = 10.dp,
                        modifier = Modifier.size(110.dp)
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(Icons.Default.Check, contentDescription = null, tint = Color.White, modifier = Modifier.size(72.dp))
                        }
                    }
                    Spacer(Modifier.height(16.dp))
                    Surface(
                        shape = androidx.compose.foundation.shape.RoundedCornerShape(14.dp),
                        color = col,
                        shadowElevation = 10.dp
                    ) {
                        Text(
                            CoglasWeb.noticeText,
                            color = Color.White,
                            style = MaterialTheme.typography.titleMedium,
                            textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                            modifier = Modifier.padding(horizontal = 18.dp, vertical = 12.dp)
                        )
                    }
                }
            }
        }
    }
}

/** Ожидание: экран слегка затемняется, по центру крутится круг. Касания не перехватывает. */
@Composable
private fun BusyOverlay() {
    val busy = CoglasWeb.progress in 1..99 || CoglasWeb.busyNet || CoglasWeb.busyAuto || CoglasWeb.busyClick
    var shown by remember { mutableStateOf(false) }
    LaunchedEffect(busy) {
        if (busy) {
            kotlinx.coroutines.delay(250)   // короткие загрузки не мигают
            shown = true
            kotlinx.coroutines.delay(20000) // защита: значок не висит вечно
            shown = false
        } else {
            shown = false
        }
    }
    androidx.compose.animation.AnimatedVisibility(
        visible = shown,
        enter = androidx.compose.animation.fadeIn(),
        exit = androidx.compose.animation.fadeOut()
    ) {
        Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.12f)), contentAlignment = Alignment.TopCenter) {
            Surface(
                shape = androidx.compose.foundation.shape.CircleShape,
                color = MaterialTheme.colorScheme.surface.copy(alpha = 0.92f),
                shadowElevation = 8.dp,
                modifier = Modifier.padding(top = 4.dp).size(60.dp)
            ) {
                Box(contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(Modifier.size(38.dp), strokeWidth = 4.dp)
                }
            }
        }
    }
}

/** Настройки COGLAS: стереть запомненные коды и количества сканов (сайт при этом не меняется). */
@Composable
private fun ScanResetCard() {
    val ctx = LocalContext.current
    var ask by remember { mutableStateOf(false) }
    remember { ScanSession.load(ctx) }
    val codes = ScanSession.items.size
    Card(
        Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        elevation = CardDefaults.cardElevation(defaultElevation = 2.dp)
    ) {
        Column(Modifier.padding(14.dp)) {
            Text("Сохранённые сканы", style = MaterialTheme.typography.titleMedium)
            Text(
                if (codes == 0 && !ScanSession.hasManual() && !OrderScan.hasScans() && ScanSession.savedCount() == 0) "В памяти нет отсканированных кодов."
                else "В памяти: кодов $codes, всего сканов ${ScanSession.totalScans()}.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(Modifier.height(8.dp))
            OutlinedButton(onClick = { ask = true }, enabled = codes > 0 || ScanSession.hasManual() || ScanSession.savedCount() > 0 || OrderScan.hasScans(), modifier = Modifier.fillMaxWidth()) {
                Text("Сбросить сканы")
            }
        }
    }
    if (ask) {
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { ask = false },
            title = { Text("Сбросить сканы?") },
            text = { Text("Все запомненные коды и количества будут удалены. Следующий скан начнётся с 1.") },
            confirmButton = {
                TextButton(onClick = {
                    ask = false
                    ScanSession.clearAll(ctx)
                    OrderScan.clearScans()
                    OrderScan.hideBig()
                    android.widget.Toast.makeText(ctx, "Сканы сброшены", android.widget.Toast.LENGTH_SHORT).show()
                }) { Text("Сбросить") }
            },
            dismissButton = { TextButton(onClick = { ask = false }) { Text("Отмена") } }
        )
    }
}
