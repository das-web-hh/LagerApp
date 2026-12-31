package ru.storage.app

import android.Manifest
import android.app.Activity
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import android.content.Context
import android.content.Intent
import android.content.ContextWrapper
import android.widget.Toast
import androidx.activity.compose.BackHandler
import android.os.Bundle
import androidx.fragment.app.FragmentActivity
import androidx.activity.compose.setContent
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Place
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : FragmentActivity() {
    // Приложение само открыло окно и ждёт от него результат (сканер документа, камера, выбор файла): это не «вышли из приложения»
    private var ownScreen = false

    @Deprecated("Deprecated in Java")
    @Suppress("DEPRECATION")
    override fun startActivityForResult(intent: Intent, requestCode: Int, options: Bundle?) {
        if (requestCode >= 0) ownScreen = true
        super.startActivityForResult(intent, requestCode, options)
    }

    @Deprecated("Deprecated in Java")
    @Suppress("DEPRECATION")
    override fun startIntentSenderForResult(
        intent: android.content.IntentSender, requestCode: Int, fillInIntent: Intent?,
        flagsMask: Int, flagsValues: Int, extraFlags: Int, options: Bundle?
    ) {
        ownScreen = true
        super.startIntentSenderForResult(intent, requestCode, fillInIntent, flagsMask, flagsValues, extraFlags, options)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putLong("adminActive", if (AppLock.adminStays && !AppLock.locked) AppLock.activeAt else 0L)
    }

    override fun onStart() {
        super.onStart()
        AppLock.returned()
    }

    override fun onStop() {
        // свернули, открыли список задач, погасили экран — приложение сразу закрывается на PIN / отпечаток
        if (!isChangingConfigurations) AppLock.left(ownScreen)
        // приложение уходит в фон (звонок, другое приложение, клавиатура другого окна): черновики сразу на диск
        Incoming.persistOpen(applicationContext)
        kotlin.concurrent.thread { BWareDraft.flushAll() }
        kotlin.concurrent.thread { AutoReceiveHolder.flushDrafts() }
        try { ManualHolder.flushAll(applicationContext) } catch (e: Exception) { }
        super.onStop()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Админ: задача осталась в списке (даже если систему выгрузила приложение) — не спрашиваем заново;
        // смахнули или закрыли (savedInstanceState пуст) — спрашиваем
        if (savedInstanceState == null) AppLock.locked = true
        else AppLock.restore(savedInstanceState.getLong("adminActive"))
        // в списке запущенных приложений не показывается, что было на экране
        if (Build.VERSION.SDK_INT >= 33) setRecentsScreenshotEnabled(false)
        ScanSounds.init(applicationContext)
        // списки «Приём по имени» / «Автоприём», которые не успели сохранить, возвращаются с телефона
        try { AutoReceiveHolder.restore(applicationContext) } catch (e: Exception) { }
        BatchSync.start()
        // сеансы «Приём вручную» тоже возвращаются с телефона
        try { ManualHolder.restore(applicationContext) } catch (e: Exception) { }
        // открытая партия возвращается на экран, даже если систему выгрузила приложение из памяти
        try { Incoming.restoreOpen(applicationContext) } catch (e: Exception) { }
        if (savedInstanceState == null) Incoming.handleIntent(this, intent)
        Nav.target = intent?.getStringExtra("open")
        if (savedInstanceState == null) IosLists.handleIntent(intent)
        Journal.init(applicationContext)
        Ui.load(applicationContext)
        PrintCfg.load(applicationContext)
        ScreenCfg.load(applicationContext)
        DateCfg.load(applicationContext)
        SiteCfg.load(applicationContext)
        SearchCfg.load(applicationContext)
        AutoPause.load(applicationContext)
        FileNavCfg.load(applicationContext)
        Speaker.init(applicationContext)
        setContent {
            AppTheme { AppRoot() }
        }
    }

    override fun onResume() {
        super.onResume()
        ownScreen = false   // здесь, а не в onStart: полупрозрачное окно не вызывает onStop / onStart
        AppGuard.onResume(applicationContext)
        Cloud.startPeriodic(applicationContext)
    }

    override fun onUserInteraction() {
        super.onUserInteraction()
        AppLock.touch()
    }

    override fun dispatchTouchEvent(event: android.view.MotionEvent): Boolean {
        // касание экрана убирает большое число после скана; само нажатие работает как обычно
        if (event.actionMasked == android.view.MotionEvent.ACTION_DOWN) OrderScan.hideBig()
        // мини-окно после «Buchen» закрывается от касания в любом другом месте
        if (event.actionMasked == android.view.MotionEvent.ACTION_DOWN) BuchenScan.onTouchDown(event.x, event.y)
        return super.dispatchTouchEvent(event)
    }

    override fun dispatchKeyEvent(event: android.view.KeyEvent): Boolean {
        AppLock.touch()
        if (!AppGuard.blocked && !VerGuard.isBlocked && BtScan.onKey(this, event)) return true
        return super.dispatchKeyEvent(event)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (intent.action == Intent.ACTION_MAIN && !AppLock.adminStays) AppLock.locked = true   // открыли заново с иконки
        setIntent(intent)
        Incoming.handleIntent(this, intent)
        intent.getStringExtra("open")?.let { Nav.target = it }
        IosLists.handleIntent(intent)
    }
}

class Prefs(context: Context) {
    private val sp = context.getSharedPreferences("settings", Context.MODE_PRIVATE)

    var useFront: Boolean
        get() = sp.getBoolean("front", false)
        set(v) { sp.edit().putBoolean("front", v).apply() }

    var formats: Set<Int>
        get() = (sp.getStringSet("formats", emptySet()) ?: emptySet())
            .mapNotNull { it.toIntOrNull() }.toSet()
        set(v) { sp.edit().putStringSet("formats", v.map { it.toString() }.toSet()).apply() }
}

data class UserProfile(
    val firstName: String,
    val lastName: String,
    val phone: String,
    val email: String,
    val position: String = ""
)

@Composable
fun AppRoot() {
    val context = LocalContext.current
    val prefs = remember { Prefs(context) }
    val appScope = rememberCoroutineScope()
    // вход запоминается до выхода из аккаунта (кнопка в Профиле)
    val sessionSp = remember { context.getSharedPreferences("session", Context.MODE_PRIVATE) }
    fun loadUser(): AppUser? {
        val l = sessionSp.getString("login", "") ?: ""
        if (l.isEmpty() || !sessionSp.contains("status")) return null
        // сессия без аккаунта Firebase Auth (вход старой версией) больше не действует — нужен новый вход
        if (com.google.firebase.auth.FirebaseAuth.getInstance().currentUser == null) return null
        // сессия администратора со старой схемой входа (зашитый логин) больше не действует — нужен вход по Email
        if (sessionSp.getString("role", "") == "admin" && sessionSp.getInt("v", 0) < 2) return null
        return AppUser(
            l, sessionSp.getString("name", "") ?: "", sessionSp.getString("position", "") ?: "",
            sessionSp.getString("role", "worker") ?: "worker", sessionSp.getString("status", "pending") ?: "pending",
            sess = sessionSp.getLong("sess", 0L)
        )
    }
    var user by remember { mutableStateOf(loadUser()) }
    fun applyUser(u: AppUser?) {
        user = u
        Session.user = u
        Session.login = when {
            u == null -> "admin"
            u.isAdmin -> "admin" // прежний ключ: настройки и журнал администратора сохраняются
            else -> u.login
        }
    }
    fun saveUser(u: AppUser?) {
        val e = sessionSp.edit()
        if (u == null) {
            e.clear()
            try { com.google.firebase.auth.FirebaseAuth.getInstance().signOut() } catch (ex: Exception) { }
        } else {
            e.putString("login", u.login).putString("name", u.name).putString("position", u.position)
                .putString("role", u.role).putString("status", u.status).putInt("v", 2).putLong("sess", u.sess)
        }
        e.apply()
        applyUser(u)
    }
    remember {
        Session.user = user
        Session.login = user?.let { if (it.isAdmin) "admin" else it.login } ?: "admin"
        0
    }

    // администратор поменял своё имя в профиле — обновляем сохранённого пользователя
    SideEffect { Session.onUserUpdated = { u -> saveUser(u) } }

    val current = user
    val loggedIn = current != null && current.status == "active"
    val profile = remember(current) {
        val n = current?.name ?: ""
        UserProfile(n.substringBefore(' '), n.substringAfter(' ', ""), "", "", current?.position ?: "")
    }

    // после входа сверяем настройки аккаунта с Firebase
    LaunchedEffect(loggedIn) {
        if (loggedIn) {
            try {
                CloudSettings.pull(context, prefs)
            } catch (e: Exception) {
            }
        }
    }

    // чат, задачи, уведомления: подписки работают, пока пользователь вошёл
    DisposableEffect(current?.login, loggedIn) {
        if (loggedIn && current != null) {
            Live.start(context, current)
            ReceiptsLive.start(context)   // приёмки всех пользователей приходят сами
            DayDocs.listen(context)       // и сканы накладных
            Register.listen(context)      // и общий список «Регистра»
        }
        onDispose { if (loggedIn) { Live.stop(); ReceiptsLive.stop(); DayDocs.unlisten(); Register.unlisten() } }
    }
    // изменения в профиле (должность) и удаление аккаунта подхватываем из Firebase
    DisposableEffect(current?.login, loggedIn) {
        var reg: com.google.firebase.firestore.ListenerRegistration? = null
        if (loggedIn && current != null && !current.isAdmin) {
            reg = Users.listenUser(current.login) { u, fromCache ->
                if (u == null) {
                    if (!fromCache) saveUser(null)
                } else if (!fromCache && (u.blocked || u.sess != current.sess)) {
                    // администратор заблокировал аккаунт или завершил сеанс
                    Toast.makeText(
                        context,
                        if (u.blocked) "Доступ заблокирован администратором" else "Администратор завершил ваш сеанс",
                        Toast.LENGTH_LONG
                    ).show()
                    saveUser(null)
                } else if (u.status == "active" && (u.name != current.name || u.position != current.position)) {
                    saveUser(u)
                }
            }
        }
        onDispose { reg?.remove() }
    }
    // один аккаунт — один телефон: если аккаунт занят другим телефоном (вход по коду из Email), этот сеанс завершается;
    // у аккаунта без привязки (старые входы) телефон занимает тот, который открыл приложение первым
    DisposableEffect(current?.login) {
        var reg: com.google.firebase.firestore.ListenerRegistration? = null
        val cl = current?.login
        if (cl != null) {
            reg = Users.listenDevice(cl) { dev, fromCache ->
                if (!fromCache && !Users.releasing) {
                    if (dev.isEmpty()) appScope.launch { Users.bindDevice(cl) }
                    else if (dev != DeviceId.id()) {
                        Toast.makeText(context, "Этот аккаунт открыт на другом телефоне — вы вышли", Toast.LENGTH_LONG).show()
                        saveUser(null)
                    }
                }
            }
        }
        onDispose { reg?.remove() }
    }
    // разрешение на уведомления (Android 13+)
    val notifPerm = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }
    LaunchedEffect(loggedIn) {
        if (loggedIn && Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) notifPerm.launch(Manifest.permission.POST_NOTIFICATIONS)
    }
    // доступ к памяти для «Списки с iPhone»: один раз после установки и после каждого обновления (если ещё не выдан)
    val storageSettings = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { IosLists.schedule(context) }
    val storagePerm = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { IosLists.schedule(context) }
    LaunchedEffect(loggedIn) {
        if (loggedIn) {
            kotlinx.coroutines.delay(2500)
            if (!IosLists.hasAccess(context) && IosLists.markAsked(context)) IosLists.request(context, storageSettings, storagePerm)
        }
    }

    // после верного пароля: сначала анимация закрывает экран входа, и только потом открывается главный экран
    var splash by remember { mutableStateOf(false) }
    var pendingUser by remember { mutableStateOf<AppUser?>(null) }
    Box(Modifier.fillMaxSize()) {
    if (loggedIn) {
        val receiver = "${profile.firstName} ${profile.lastName}".trim()
        AutoReceiveHolder.receiver = receiver
        val doLogout = {
            Journal.log("Система", "Выход из аккаунта")
            val l = current?.login
            if (l == null) saveUser(null)
            else {
                // телефон освобождается (аккаунт можно открыть на другом телефоне), потом выход
                Users.releasing = true
                appScope.launch {
                    kotlinx.coroutines.withTimeoutOrNull(4000) { Users.releaseDevice(l) }
                    saveUser(null)
                    Users.releasing = false
                }
                Unit
            }
        }
        current?.let { cu ->
            AppGate(user = cu, onLogout = doLogout) {
                VersionGate(user = cu, onLogout = doLogout) {
                    MainScreen(prefs = prefs, profile = profile, onLogout = doLogout)
                }
            }
        }
        Incoming.pending.firstOrNull()?.let { IncomingChoiceDialog(it) }
    } else if (current != null) {
        // зарегистрировался, но админ ещё не назначил должность и не подтвердил
        PendingScreen(
            current,
            onApproved = { u -> pendingUser = u; splash = true },
            onLogout = {
                val l = current.login
                Users.releasing = true
                appScope.launch {
                    kotlinx.coroutines.withTimeoutOrNull(4000) { Users.releaseDevice(l) }
                    saveUser(null)
                    Users.releasing = false
                }
            }
        )
    } else {
        LoginScreen(onSuccess = { u ->
            if (u.status == "active") {
                pendingUser = u
                splash = true
            } else {
                saveUser(u)
            }
        })
    }
    if (splash) {
        WelcomeSplash(
            onCovered = {
                pendingUser?.let {
                    AppLock.unlockedNow()
                    saveUser(it)
                    Journal.log("Система", "Вход в аккаунт")
                }
            },
            onFinished = { splash = false }
        )
    }
    }
}

private data class Tab(val title: String, val icon: ImageVector)

/** Какие из четырёх главных вкладок сейчас на своём первом экране. Свайп между вкладками работает только там. */
object TabRoot {
    val flags = mutableStateListOf(true, true, true, true, true)
    fun set(i: Int, root: Boolean) { if (flags[i] != root) flags[i] = root }
}

@Composable
fun MainScreen(prefs: Prefs, profile: UserProfile, onLogout: () -> Unit) {
    val tabs = listOf(
        Tab("Главная", Icons.Default.Home),
        Tab("Работа", Icons.Default.Add),
        Tab("Прочее", Icons.Default.Menu),
        Tab("Еще", Icons.Default.Settings),
        Tab("Сайт", BtnIcons.Globe)
    )
    // порядок кнопок внизу: Главная, Работа, COGLAS, Прочее, Еще (внутренние номера вкладок прежние, COGLAS — 4)
    val order = listOf(0, 1, 4, 2, 3)
    var selected by rememberSaveable { mutableIntStateOf(0) }
    val ctx = LocalContext.current
    // у каждой вкладки свой цвет фона (у «Главной» — собственный синий); счётчик сбрасывает вкладку к корню
    val accents = listOf<Color?>(null, Color(0xFF1FA971), Color(0xFFF08A24), Color(0xFF8E5BD6), null)
    val resets = remember { mutableStateListOf(0, 0, 0, 0, 0) }
    /** Открыть вкладку из любого места: свёрнутая партия закрывается (остаётся в работе), вкладка открывается с начала. */
    fun go(i: Int) {
        Incoming.openPath = null
        if (i == 1) { TabNav.job = null; TabNav.jobAction = null; TabNav.oldJob = null }
        if (i == 2) { TabNav.other = null; TabNav.work = null }
        resets[i] = resets[i] + 1
        selected = i
    }
    val swipePx = with(LocalDensity.current) { 90.dp.toPx() }
    // кнопка виджета: сканер открывается сразу, на какой бы вкладке и в каком окне ни было приложение
    val widgetScan = rememberDocScanner()
    LaunchedEffect(Nav.target) {
        if (Nav.target == "scan") {
            Nav.target = null
            ScanOrigin.fromWidget = true
            widgetScan()
        } else if (Nav.target != null) selected = 0
    }
    // пришла партия по ссылке (WhatsApp, QR): открываем «Прочее → Сборка»
    // нажатие на уведомление «Новый список с iPhone» или открытие файла LGRP-… из файлового менеджера
    LaunchedEffect(IosLists.wantOpen) {
        if (IosLists.wantOpen) {
            go(2)
            TabNav.other = "Списки с iPhone"
            IosLists.wantOpen = false
        }
    }
    LaunchedEffect(AsmStore.pendingOpen) {
        if (AsmStore.pendingOpen) {
            go(2)
            TabNav.other = "Сборка"
            AsmStore.pendingOpen = false
        }
    }
    LaunchedEffect(Unit) { WorkTracker.ensureService(ctx) }
    // сайт Coglas начинает грузиться заранее, чтобы к открытию вкладки он был готов
    LaunchedEffect(Unit) { delay(300); CoglasWeb.ensure(ctx.applicationContext) }
    // первый запуск новой версии: все сохранённые на телефоне задания уходят в журнал
    LaunchedEffect(Unit) { delay(3000); InvLog.syncAll(ctx) }
    // общие настройки рабочего времени от администратора подтягиваются на этот телефон
    LaunchedEffect(Unit) {
        while (true) {
            try { WorkCloud.pull(ctx) } catch (e: Exception) { }
            delay(10 * 60_000L)
        }
    }
    LaunchedEffect(Unit) {
        delay(20_000)
        withContext(Dispatchers.IO) { try { Updater.auto(ctx) } catch (e: Exception) { } }
    }
    LaunchedEffect(Unit) {
        BtScan.load(ctx)
        withContext(Dispatchers.IO) { try { BtScan.autoConnect(ctx) } catch (e: Exception) { } }
    }
    // папки автоприёма: новые PDF и картинки сами уходят в очередь на распознавание
    LaunchedEffect(Unit) {
        delay(5000)
        while (true) {
            withContext(Dispatchers.IO) {
                try {
                    Folders.load(ctx)
                    if (Folders.auto && Folders.folders.isNotEmpty()) Folders.scanAll(ctx, true)
                } catch (e: Exception) {
                }
            }
            delay(120_000L)
        }
    }
    // снимки этикеток Post paket живут на телефоне двое суток; незаконченный анализ этикеток добирается
    // журнал и документы: отправляем на Диск то, что накопилось без связи
    LaunchedEffect(Unit) {
        withContext(Dispatchers.IO) {
            try {
                Journal.flush(ctx)
                DocStore.flush(ctx)
            } catch (e: Exception) {
            }
        }
    }
    LaunchedEffect(Unit) {
        LabelProcessor.resume(ctx)
        while (true) {
            withContext(Dispatchers.IO) { try { SendRetention.sweep(ctx) } catch (e: Exception) { } }
            delay(60 * 60 * 1000L)
        }
    }
    var lastBack by remember { mutableLongStateOf(0L) }
    // Системная «Назад»: с других вкладок — на главную; с главной — выход только двойным нажатием
    BackHandler {
        if (selected != 0) {
            selected = 0
        } else {
            val now = System.currentTimeMillis()
            if (now - lastBack < 2000) {
                var c: Context? = ctx
                while (c is ContextWrapper && c !is Activity) c = c.baseContext
                (c as? Activity)?.finish()
            } else {
                lastBack = now
                Toast.makeText(ctx, "Нажмите ещё раз для выхода", Toast.LENGTH_SHORT).show()
            }
        }
    }

    // Нижнее меню видно только на первых экранах четырёх вкладок (Главная, Работа, Прочее, Еще).
    // Когда открыто мини-приложение (приём по наименованию, автоприём и т. д.) или любой вложенный экран — меню скрыто;
    // назад ведёт системная кнопка «Назад».
    val hideBar = Incoming.openPath != null || !TabRoot.flags[selected]
    // Горизонтальный экран: нижние кнопки спрятаны внизу и не мешают; свайп вверх от нижнего края показывает их на 3 секунды
    val landscape = androidx.compose.ui.platform.LocalConfiguration.current.orientation ==
        android.content.res.Configuration.ORIENTATION_LANDSCAPE
    var navShown by remember { mutableStateOf(false) }
    var navTick by remember { mutableIntStateOf(0) }
    LaunchedEffect(navShown, navTick) {
        if (navShown) { delay(3000); navShown = false }
    }
    val navBar: @Composable () -> Unit = {
        NavigationBar {
                order.forEach { i ->
                    val tab = tabs[i]
                    NavigationBarItem(
                        selected = selected == i,
                        onClick = { go(i) },
                        icon = {
                            if (i == 2) {
                                // партии в работе (бывшая «Работа») и новые шаблоны накладных
                                val n = InvoiceProfiles.newCount + AutoReceiveHolder.jobs.count { !it.saved }
                                BadgedBox(badge = { if (n > 0) Badge { Text(n.toString()) } }) {
                                    Icon(tab.icon, contentDescription = tab.title)
                                }
                            } else if (i == 3 && Updater.latestNewer != null) {
                                BadgedBox(badge = { Badge() }) {
                                    Icon(tab.icon, contentDescription = tab.title)
                                }
                            } else Icon(tab.icon, contentDescription = tab.title)
                        },
                        label = { Text(tab.title) }
                    )
                }
        }
    }
    Scaffold(
        bottomBar = {
            if (!hideBar && !landscape) navBar()
        }
    ) { padding ->
        Box(
            modifier = Modifier.fillMaxSize().padding(padding)
                // свайп справа налево — следующее окно, слева направо — предыдущее; строки со своим свайпом его не запускают
                .pointerInput(selected, CoglasState.active) {
                    // в окне Coglas боковой свайп вкладок выключен: он «воровал» жесты у прокрутки сайта
                    if (CoglasState.active) return@pointerInput
                    var total = 0f
                    detectHorizontalDragGestures(
                        onDragStart = { total = 0f },
                        onDragCancel = { total = 0f },
                        onDragEnd = {
                            // только на первом экране каждой из четырёх вкладок
                            val canSwipe = TabRoot.flags[selected] && Incoming.openPath == null
                            val pos = order.indexOf(selected)
                            if (canSwipe && total <= -swipePx && pos < order.lastIndex) go(order[pos + 1])
                            else if (canSwipe && total >= swipePx && pos > 0) go(order[pos - 1])
                            total = 0f
                        },
                        onHorizontalDrag = { _, dx -> total += dx }
                    )
                }
        ) {
            AnimatedContent(
                targetState = selected,
                transitionSpec = {
                    val dir = if (order.indexOf(targetState) > order.indexOf(initialState)) 1 else -1
                    (slideInHorizontally(tween(220)) { w -> w * dir / 3 } + fadeIn(tween(220))) togetherWith
                        (slideOutHorizontally(tween(220)) { w -> -w * dir / 3 } + fadeOut(tween(120)))
                },
                label = "tabs"
            ) { tab ->
                val accent = accents[tab]
                androidx.compose.runtime.CompositionLocalProvider(LocalTabAccent provides accent) {
                Box(
                    Modifier.fillMaxSize().then(
                        if (accent == null) Modifier else Modifier.background(tabBackdrop(accent))
                    )
                ) {
                    key(resets[tab]) {
                        val openJob = Incoming.openPath?.let { AutoReceiveHolder.find(it) }
                        if (openJob != null && tab == selected) {
                            // свёрнутые партии остаются в AutoReceiveHolder и продолжают работать
                            AutoReceiveScreen(
                                openJob.file, "${profile.firstName} ${profile.lastName}".trim(),
                                if (openJob.nameMode) "name" else "auto"
                            ) { Incoming.openPath = null }
                        } else when (tab) {
                            0 -> HomeScreen(prefs, profile.firstName) { go(it) }
                            1 -> WorkScreen(prefs, "${profile.firstName} ${profile.lastName}".trim())
                            2 -> OtherScreen(prefs, "${profile.firstName} ${profile.lastName}".trim())
                            4 -> CoglasScreen(prefs) { selected = 0 }
                            else -> MoreScreen(profile, prefs, onLogout)
                        }
                    }
                    // журнал инвентаризации не ушёл на Диск (ошибка, остановка админом, лимит): сообщение не молчит
                    val logErr = InvLog.status
                    if (logErr.isNotBlank() && tab == selected) {
                        Text(
                            logErr,
                            color = MaterialTheme.colorScheme.onErrorContainer,
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.align(Alignment.BottomCenter).fillMaxWidth()
                                .background(MaterialTheme.colorScheme.errorContainer).padding(horizontal = 12.dp, vertical = 6.dp)
                        )
                    }
                }
                }
            }
            if (landscape && !hideBar) {
                androidx.compose.animation.AnimatedVisibility(
                    visible = navShown,
                    modifier = Modifier.align(Alignment.BottomCenter).fillMaxWidth(),
                    enter = androidx.compose.animation.slideInVertically(tween(300)) { it } + fadeIn(tween(300)),
                    exit = androidx.compose.animation.slideOutVertically(tween(300)) { it } + fadeOut(tween(300))
                ) {
                    // нажатие на кнопки продлевает показ ещё на 3 секунды
                    Box(Modifier.pointerInput(Unit) {
                        awaitPointerEventScope {
                            while (true) {
                                awaitPointerEvent(androidx.compose.ui.input.pointer.PointerEventPass.Initial)
                                navTick++
                            }
                        }
                    }) { navBar() }
                }
                if (!navShown) {
                    // узкая полоса у нижнего края: свайп снизу вверх показывает нижние кнопки
                    var acc by remember { mutableFloatStateOf(0f) }
                    Box(
                        Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(28.dp)
                            .pointerInput(Unit) {
                                detectVerticalDragGestures(
                                    onDragStart = { acc = 0f },
                                    onVerticalDrag = { _, dy ->
                                        acc += dy
                                        if (acc < -30f) { acc = 0f; navShown = true }
                                    }
                                )
                            }
                    )
                }
            }
        }
    }
}
