package ru.storage.app

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.MutableContextWrapper
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Color
import android.os.Handler
import android.os.Looper
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.PermissionRequest
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone
import kotlin.concurrent.thread
import kotlin.coroutines.resume

/*
 * Coglas (WMS stroeh.coglas.com) внутри Warehouse: бывший WmsHelper 0.6.0.
 * Сайт открывается в одном общем WebView (сессия входа общая), поверх него — родные экраны приложения:
 * Заказы, Infoscan и инструменты. Сайт переводится на русский (словарь + ИИ с памятью переводов).
 */

private fun JSONObject.str(key: String): String = if (isNull(key)) "" else optString(key)

/** Ошибка запроса к Coglas. needSite = true: нет сессии, нужно войти на сайте. */
class CgError(msg: String, val needSite: Boolean = false) : Exception(msg)

/** Сюда JS-страница присылает журнал запросов, ответы API и тексты на перевод. */
class CgBridge {
    private val items = ArrayList<String>()
    private val main = Handler(Looper.getMainLooper())
    var onResult: ((Int, Int, String) -> Unit)? = null
    var onTranslate: ((String) -> Unit)? = null
    var onScan: (() -> Unit)? = null
    var onMenuResult: ((String) -> Unit)? = null
    /** Сканер меню: сюда приходит список пунктов System (JSON). */
    var onMenuList: ((String) -> Unit)? = null
    var onPageChanged: (() -> Unit)? = null
    /** Страница просит показать клавиатуру (двойное/тройное нажатие или долгое удержание на поле). */
    var onShowKb: (() -> Unit)? = null
    @Volatile var translateOn = true
    @Volatile var scanNative = true
    @Volatile var gtinNative = true
    @Volatile var desktopMode = false
    @Volatile var darkMode = false
    @Volatile var listMode = 0
    @Volatile var noticesNative = true
    /** Мост фоновой вкладки: её журнал, «Провести» и вердикты скана не должны попадать в состояние видимого сайта. */
    @Volatile var quiet = false

    @JavascriptInterface
    fun log(line: String) {
        if (quiet) return
        synchronized(items) {
            items.add(line)
            if (items.size > 200) items.removeAt(0)
        }
        CoglasPages.noteLog(line)
    }

    /** Экран сборки для голосового помощника (pickvoice.js). */
    @JavascriptInterface
    fun pickEvent(json: String) {
        if (quiet) return
        main.post { PickVoice.event(json) }
    }

    @JavascriptInterface
    fun pickMute(): Boolean = PickVoice.muted()

    /** Новый скан прерывает речь. */
    @JavascriptInterface
    fun pickStop() {
        if (quiet) return
        main.post { PickVoice.stop() }
    }

    /** Сайт открывает свой сканер (getUserMedia) — вместо камеры сайта открываем сканер приложения. */
    @JavascriptInterface
    fun scanOn(): Boolean = scanNative

    /**
     * Настоящее касание экрана в точке (x, y) окна страницы (CSS-пиксели, dpr — масштаб): сайт не реагирует на «программные»
     * нажатия значка «Erfassen», а на касание пальцем реагирует. Возвращает false, если вкладки нет.
     */
    @JavascriptInterface
    fun realTap(x: Double, y: Double, innerWidth: Double): Boolean = CoglasWeb.realTapOn(quiet, x, y, innerWidth)

    /** Открыть список сайта касанием и нажать в нём строку text. false — так не получится (старый Android, фоновая вкладка). */
    @JavascriptInterface
    fun pickSelect(x: Double, y: Double, innerWidth: Double, text: String): Boolean {
        if (quiet || android.os.Build.VERSION.SDK_INT < 29) return false
        if (!CoglasWeb.realTapOn(false, x, y, innerWidth)) return false
        SelectPick.choose(text)
        return true
    }

    /** Вспомогательные уведомления приложения включены: false — сообщения сайта показываются как на самом сайте. */
    @JavascriptInterface
    fun noticesOn(): Boolean = noticesNative

    /** Режим «Заказ: код в фильтр GTIN и отметка позиции» включён в настройках. */
    @JavascriptInterface
    fun gtinOn(): Boolean = gtinNative

    /** Позиции, которые страница показывает в момент «Провести» / Buchen: [{article,name,barcode,qty,expiry}]. */
    @JavascriptInterface
    fun buchenItems(json: String) {
        if (quiet) return
        main.post { try { BuchenLog.pageItems(json) } catch (e: Exception) { } }
    }

    /** Номер записи (EB1234567) на странице, где нажали «Buchen». */
    @JavascriptInterface
    fun buchenDoc(doc: String) {
        if (quiet) return
        main.post { BuchenLog.setPageDoc(doc) }
    }

    /** Нажато «Verarbeiten»: количества, которые стоят в окне приёма. */
    @JavascriptInterface
    fun processed(doc: String, json: String) {
        if (quiet) return
        main.post { CoglasWeb.onProcessed(doc, json) }
    }

    /** Палец или кнопка «→» нажали «Провести» / Buchen (в любом окне, до ответа сайта). */
    @JavascriptInterface
    fun buchenPressed() {
        if (quiet) return
        main.post { CoglasWeb.onBuchenPressed() }
    }

    /** Нажата кнопка «Провести» / Buchen: запоминаем количество товаров. */
    @JavascriptInterface
    fun buchenClick(rows: Int) {
        if (quiet) return
        main.post { CoglasWeb.onBuchenClick(rows) }
    }

    /** Открытая на сайте запись: номер EB… или "-", когда запись закрыта. */
    @JavascriptInterface
    fun newNote(order: String, note: String) {
        if (quiet) return
        main.post { CoglasWeb.onNewNote(order, note) }
    }

    @JavascriptInterface
    fun recordState(id: String) {
        if (quiet) return
        main.post { CoglasWeb.onRecord(id) }
    }

    /** Тип упаковки, выбранный человеком в окне «Оприходование» последним ("" — ещё не выбирали, ставится EURO). */
    @JavascriptInterface
    fun lastType(): String = CoglasWeb.lastType()

    @JavascriptInterface
    fun saveLastType(type: String) {
        if (quiet) return
        CoglasWeb.saveLastType(type)
    }

    /** Страницу только что обновили долгим нажатием «←»: receipt.js возвращает введённое. */
    @JavascriptInterface
    fun restoring(): Boolean = !quiet && System.currentTimeMillis() < CoglasWeb.restoreUntil

    /** Скан на сайте: по коду найдено несколько позиций. Отметки ждут, пока человек выберет сам и нажмёт ▶. */
    @JavascriptInterface
    fun scanMany(code: String, total: Int) {
        if (quiet) return
        main.post { ScanMarker.pause("По коду $code найдено позиций: $total. Отметьте нужные и нажмите ▶.") }
    }

    /** Пользователь сам поставил или снял галочку у позиции: запоминаем для «Продолжить подсчёт». */
    @JavascriptInterface
    fun manualMark(rec: String, key: String, name: String, on: Boolean) {
        if (quiet) return
        main.post { CoglasWeb.onManualMark(rec, key, name, on) }
    }

    /** Пользователь нажал на сайте «Сбросить» / Zurücksetzen: запомненные сканы забываем. */
    @JavascriptInterface
    fun resetClick() {
        if (quiet) return
        main.post { CoglasWeb.onResetClick() }
    }

    /** Сайт показал зелёное уведомление «накладная проведена» (на любом языке сайта). */
    @JavascriptInterface
    fun posted(text: String) {
        if (quiet) return
        main.post { CoglasWeb.onPosted(text) }
    }

    /** Сайт не обработал код (таймаут, нет поля, нет галочки): код снова может уйти на сайт при следующем скане. */
    @JavascriptInterface
    fun scanRetry(code: String) {
        if (quiet) return
        main.post { ScanSession.unmarkSent(code); OrderScan.big(0, false) }
    }

    /** Итог поиска кода в окне «Заказ» (режим GTIN): found = false — сайт не нашёл товар. */
    @JavascriptInterface
    fun scanVerdict(code: String, found: Boolean) {
        if (quiet) return
        main.post { CoglasWeb.siteVerdict(code, found) }
    }

    /** Итог скана, запущенного приложением в окнах «Заказы» / «Накладные» (OrderScan). */
    @JavascriptInterface
    fun gtinResult(json: String) {
        main.post { if (!ScanMarker.gtinResult(json)) OrderScan.onSiteResult(json) }
    }

    /** Короткое сообщение от страницы (например, «товар не найден»). */
    /** Сканы текущей партии для окна «Оприходование»: [{code, article, name, count}]. */
    @JavascriptInterface
    fun barcodeFor(article: String): String = try { SiteIndex.gtinOf(article) } catch (e: Exception) { "" }

    @JavascriptInterface
    fun scanCounts(): String {
        val arr = JSONArray()
        try {
            ScanSession.items.toList().forEach {
                arr.put(JSONObject().put("code", it.code).put("article", it.article).put("name", it.name).put("count", it.count))
            }
            // сканы из окон «Заказы» / «Накладные» приложения (если этого артикула нет среди сканов с сайта)
            val have = ScanSession.items.map { it.article.trim().lowercase() }.toSet()
            OrderScan.countsByArticle().forEach { (article, count) ->
                if (article !in have) arr.put(JSONObject().put("code", "").put("article", article).put("name", "").put("count", count))
            }
        } catch (e: Exception) { }
        return arr.toString()
    }

    /** На странице сайта есть кнопка «Buchen» / «Провести» (или её нет). */
    @JavascriptInterface
    fun buchenPresent(on: Boolean) {
        if (quiet) return
        main.post { CoglasWeb.buchenOnPage = on }
    }

    /** На странице есть кнопка «Lieferschein mit offener Bestellmenge hinzufügen (Pos)». */
    @JavascriptInterface
    fun dnPresent(on: Boolean) {
        if (quiet) return
        main.post { CoglasWeb.dnOnPage = on }
    }

    @JavascriptInterface
    fun markDone(id: Int, ok: Boolean) {
        main.post { ScanMarker.marked(id, ok) }
    }

    /** Сайт открыл заказ (orders) или накладную (notes): приложение читает все её позиции в фоне. */
    @JavascriptInterface
    fun recordOpen(kind: String, id: String) {
        if (quiet) return
        val n = id.toLongOrNull() ?: return
        main.post { try { SiteIndex.opened(kind, n) } catch (e: Exception) { } }
    }

    /** Открыли найденный в списке заказ / накладную: тот же товар ищется и отмечается, не прибавляя лишний скан. */
    @JavascriptInterface fun carryScan(code: String) { main.post { CoglasWeb.carryScan(code) } }

    /** Автоприём (ИИ) идёт: окно «Оприходование» заполняет он, скрипт окна не вмешивается. */
    @JavascriptInterface
    fun autoRunning(): Boolean = try { CoglasAuto.running } catch (e: Exception) { false }

    /** Товар найден по коду и отмечен галочкой: вибрация и большая галочка на экране. */
    @JavascriptInterface
    fun found() {
        main.post { CoglasWeb.scanFound() }
    }

    /** То же, но с текстом для синей надписи: артикул и название найденного и отмеченного товара. */
    @JavascriptInterface
    fun foundText(text: String) {
        main.post { CoglasWeb.scanFound(text) }
    }

    /** Результат поиска, который приложение сделало через строку поиска сайта. */
    @JavascriptInterface
    fun searchDone(id: Int, ok: Boolean, resp: String, body: String, err: String) {
        main.post { CoglasWeb.siteSearchDone(id, ok, resp, body, err) }
    }

    /** Красное уведомление сайта пропало (оно исчезает само, как у сайта). */
    @JavascriptInterface
    fun noticeEnd() {
        main.post { CoglasWeb.noticeGone = true }
    }

    /** Уведомление сайта: kind = post (накладная проведена) | ok (зелёное) | err (красное). */
    @JavascriptInterface
    fun notice(kind: String, text: String) {
        main.post { CoglasWeb.showNotice(kind, text) }
    }

    /** Ожидание: src = net (сайт грузит данные) | auto (приложение само нажимает и вставляет). */
    @JavascriptInterface
    fun busy(src: String, on: Boolean) {
        main.post {
            if (src == "net") CoglasWeb.busyNet = on else if (src == "auto") CoglasWeb.busyAuto = on
        }
    }

    @JavascriptInterface
    fun toast(msg: String) {
        main.post { CoglasWeb.siteToast(msg) }
    }

    /** Приложение показывает свой календарь вместо календаря сайта (обработчик задаёт экран Coglas). */
    var onPickDate: ((String, String) -> Unit)? = null

    /** Нажали на поле даты на сайте: true — календарь покажет приложение, календарь сайта подавляется. */
    @JavascriptInterface
    fun pickDate(initial: String, label: String): Boolean {
        val cb = onPickDate ?: return false
        main.post { cb(initial, label) }
        return true
    }

    /** Телефон в ландшафте: шапка сайта не прижата к верху, а прокручивается вместе со страницей. */
    @JavascriptInterface
    fun isLand(): Boolean = CoglasWeb.landscape

    @JavascriptInterface
    fun scan() {
        main.post { onScan?.invoke() }
    }

    /** Кнопка сканера приложения: сначала нажимается значок сканера на странице сайта, если он есть. */
    @JavascriptInterface
    fun scanBtn() {
        main.post { CoglasWeb.requestScanSmart() }
    }

    /** Долгое нажатие на кнопку сканера в шапке сайта: скан документа дня. */
    @JavascriptInterface
    fun scanDoc() {
        if (quiet) return
        main.post { CoglasWeb.onSiteDocScan?.invoke() }
    }

    /** На окне подсчёта открыта панель «Bereit zum scannen»: внешний сканер принимает любой цифровой код (и длинный номер палеты). */
    @JavascriptInterface
    fun article(nr: String) {
        if (quiet) return
        CoglasWeb.articleOnPage = nr.take(40)
    }

    @JavascriptInterface
    fun shelf(on: Boolean) {
        if (quiet) return
        CoglasWeb.shelfOnPage = on
    }

    @JavascriptInterface
    fun codePanel(open: Boolean) {
        if (quiet) return
        BtScan.palletPanel = open
    }

    /** Включён вид «ПК»: страница читает это при загрузке и ставит ширину окна как у монитора. */
    @JavascriptInterface
    fun desktopOn(): Boolean = desktopMode

    /** Включена тёмная тема сайта: страница читает это при загрузке и сразу красится тёмной. */
    @JavascriptInterface
    fun darkOn(): Boolean = darkMode

    /** Вид списка позиций: 0 — как на сайте, 1 — компактная карточка, 2 — одна строка. */
    @JavascriptInterface
    fun listViewMode(): Int = listMode

    /** Кнопка «скопировать разметку» на странице (список не перестроился). */
    @JavascriptInterface
    fun copyText(text: String) {
        if (quiet) return
        main.post { CoglasWeb.copyText(text) }
    }

    /** Итог открытия пункта меню System: "ok" или текст ошибки. */
    @JavascriptInterface
    fun menuResult(msg: String) {
        main.post { onMenuResult?.invoke(msg) }
    }

    @JavascriptInterface
    fun menuList(json: String) {
        main.post { onMenuList?.invoke(json) }
    }

    @JavascriptInterface
    fun showKb() {
        main.post { onShowKb?.invoke() }
    }

    @Volatile var searchTop = false

    @JavascriptInterface
    fun searchTopOn(): Boolean = searchTop

    /** Шапка сайта найдена (true) или на странице её нет, например экран входа (false). */
    @JavascriptInterface
    fun barFound(found: Boolean) {
        main.post { CoglasWeb.siteBar = found }
    }

    /** На сайте сменилась страница (заголовок). */
    @JavascriptInterface
    fun pageChanged(title: String) {
        main.post { onPageChanged?.invoke() }
    }

    @JavascriptInterface
    fun result(id: Int, status: Int, body: String) {
        main.post { onResult?.invoke(id, status, body) }
    }

    @JavascriptInterface
    fun translate(json: String) {
        onTranslate?.invoke(json)
    }

    @JavascriptInterface
    fun trOn(): Boolean = translateOn

    fun dump(): String = synchronized(items) { items.joinToString("\n") }
    fun size(): Int = synchronized(items) { items.size }
    fun clear() = synchronized(items) { items.clear() }
}

object CoglasWeb {
    const val START_URL = "https://stroeh.coglas.com/"
    private const val HOST = "coglas.com"

    val bridge = CgBridge()
    private var web: WebView? = null
    private var appCtx: Context? = null

    private fun typePrefs() = appCtx?.getSharedPreferences("coglas_type", Context.MODE_PRIVATE)
    fun lastType(): String = typePrefs()?.getString("last", "") ?: ""
    fun saveLastType(type: String) { typePrefs()?.edit()?.putString("last", type.take(80))?.apply() }
    private var script = ""
    private var docStart = false
    private val main = Handler(Looper.getMainLooper())

    /** Кнопка «Buchen» видна на текущей странице сайта: только тогда показывается «Переместить всё». */
    var buchenOnPage by mutableStateOf(false)

    /** Номер артикула открытой карточки товара; пусто — открыта другая страница. */
    var articleOnPage by mutableStateOf("")

    /** Открыто окно палеты / коробки (после Infoscan): показываются кнопки «Переместить отмеченные» и «Переместить всё». */
    var shelfOnPage by mutableStateOf(false)
    fun shelfStart(which: String) { runJs("window.__cgShelfStart && window.__cgShelfStart('$which')") { } }

    /** Кнопка «→» для «Buchen»: 0 — обычная, 1 — жёлто-оранжевая (готова), 2 — зелёная (нажимает сайт). */
    var buchenStep by mutableIntStateOf(0)
    fun buchenArrowTap(ctx: Context) {
        val w = web ?: return
        if (ScanMarker.paused) { siteToast("Сначала отметьте позиции и нажмите ▶"); return }
        when (buchenStep) {
            0 -> {
                w.evaluateJavascript("window.__cgBuchenArm && window.__cgBuchenArm()", null)
                buchenStep = 1
            }
            1 -> {
                buchenStep = 2
                val app = ctx.applicationContext
                // короткая пауза, чтобы было видно, что кнопка стала зелёной
                main.postDelayed({
                    // за это время кнопку могли убрать с экрана (другое окно) — тогда не нажимаем
                    if (buchenStep != 2) return@postDelayed
                    w.evaluateJavascript("window.__cgBuchenGo ? window.__cgBuchenGo() : 'none'") { res ->
                        val msg = when (res?.trim('"')) {
                            "ok" -> ""
                            "changed" -> "Открыта другая запись — нажмите «→» заново"
                            "disabled" -> "Кнопка «Buchen» на сайте сейчас неактивна"
                            else -> "Кнопка «Buchen» на странице не найдена"
                        }
                        if (msg.isNotEmpty()) android.widget.Toast.makeText(app, msg, android.widget.Toast.LENGTH_SHORT).show()
                        // зелёная держится немного: повторный тап в это время ничего не нажимает
                        main.postDelayed({ buchenStep = 0 }, if (msg.isEmpty()) 2000L else 0L)
                    }
                }, 350L)
            }
        }
    }

    /** После «Buchen»: на месте «→» стоит «домик», а кнопка «Переместить всё» видна. */
    var homeMode by mutableStateOf(false)
    var homeRunning by mutableStateOf(false)

    /** «Домик»: «Назад» на сайте, пока не откроется главная (не больше 9 раз); не дошли — открываем главную напрямую. */
    fun homeFiveBack() {
        if (homeRunning) return
        homeRunning = true
        homeStep(0)
    }

    private fun homeStep(n: Int) {
        runJs(HOME_PAGE_JS) { at ->
            if (at == "yes") { homeDone(); return@runJs }
            if (n >= 9) { home(); homeDone(); return@runJs }
            runJs(SITE_BACK_JS) { r ->
                if (r == "clicked") main.postDelayed({ homeStep(n + 1) }, 400L)
                else { home(); homeDone() }
            }
        }
    }

    private fun homeDone() {
        homeRunning = false
        homeMode = false
        MoveAll.visible = false
    }

    /** Главная страница сайта: на экране сразу плитки «Kommissionierung», «Verladung», «Verpackung». */
    private const val HOME_PAGE_JS = "(function(){var t=document.body.innerText||'';return /Kommissionierung|Комплектаци|Подбор/i.test(t)&&/Verladung|Погрузк/i.test(t)&&/Verpackung|Упаковк/i.test(t)?'yes':'no';})()"

    var dnOnPage by mutableStateOf(false)
    fun addDeliveryNote() {
        // пока отметки на паузе, дальше не идём: часть позиций ещё не отмечена
        if (ScanMarker.paused) { siteToast("Сначала отметьте позиции и нажмите ▶"); return }
        web?.evaluateJavascript("window.__cgAddDn && window.__cgAddDn()", null)
    }
    var progress by mutableIntStateOf(0)
    var canGoBack by mutableStateOf(false)
    var loadError by mutableStateOf("")
    var trOn by mutableStateOf(false)
    var trNote by mutableStateOf("")
    /** Сколько пакетов текста сейчас переводится (для индикатора на экране). */
    var trBusy by mutableIntStateOf(0)
    /** Перевод временно отключён сторожем: страница с ним не отрисовалась. */
    var trSafe by mutableStateOf(false)
    /** Шапка самого сайта (домик, окна, гамбургер, кнопка сканера) найдена на странице. */
    var siteBar by mutableStateOf(false)
    /** Переключатель «Поиск сверху». */
    var searchTop by mutableStateOf(false)

    fun switchSearchTop(ctx: Context, on: Boolean) {
        CoglasTr.setSearchTop(ctx, on)
        searchTop = on
        bridge.searchTop = on
        web?.evaluateJavascript("window.__cgSetSearchTop && window.__cgSetSearchTop(" + on + ")", null)
    }
    private var watchToken = 0
    /** Меняется, когда WebView пришлось создать заново (система убила его процесс). */
    var viewKey by mutableIntStateOf(0)
    /** Видимая страница сайта хотя бы раз загрузилась: после этого можно грузить фоновую. */
    var pageReady by mutableStateOf(false)
    var lastRaw = ""

    /** Вид сайта: true — как на ПК (широкая страница, десктопный User-Agent), false — мобильный. */
    var desktop by mutableStateOf(false)
    private var mobileUa = ""
    private var desktopUa = ""

    /** Тёмная тема сайта (переключатель во вкладке «Настройки»). Применяется сразу, без перезагрузки страницы. */
    var dark by mutableStateOf(false)

    private fun darkBg(on: Boolean): Int = if (on) Color.rgb(14, 14, 14) else Color.WHITE

    var listView by mutableStateOf(0)
    /** Уведомления поверх сайта: 0 — крупные по центру, 1 — компактные сверху, 2 — только сообщения (без значка сканирования). */
    var noticeStyle by mutableStateOf(1)

    fun setNoticeStyle(ctx: Context, v: Int) {
        CoglasTr.setNoticeStyle(ctx, v)
        noticeStyle = v
    }

    /** Вспомогательные уведомления приложения (зелёные сообщения и галочка после скана) вместо уведомлений сайта. */
    var appNotices by mutableStateOf(true)

    fun setAppNotices(ctx: Context, on: Boolean) {
        CoglasTr.setNotices(ctx, on)
        appNotices = on
        bridge.noticesNative = on
    }

    fun copyText(text: String) {
        val c = appCtx ?: return
        val cm = c.getSystemService(Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
        cm.setPrimaryClip(android.content.ClipData.newPlainText("LagerApp", text))
        android.widget.Toast.makeText(c, "Разметка скопирована — вставьте её в чат", android.widget.Toast.LENGTH_LONG).show()
    }

    fun setListView(ctx: Context, v: Int) {
        CoglasTr.setListView(ctx, v)
        listView = v
        bridge.listMode = v
        web?.evaluateJavascript("window.__cgSetListView && window.__cgSetListView(" + v + ")", null)
    }

    fun setDark(ctx: Context, on: Boolean) {
        CoglasTr.setDark(ctx, on)
        dark = on
        bridge.darkMode = on
        val w = web ?: return
        w.setBackgroundColor(darkBg(on))
        w.evaluateJavascript("window.__cgSetDark && window.__cgSetDark(" + on + ")", null)
    }

    // ---- масштаб: на каком масштабе оставили окно, на таком открываются и остальные
    private var zoomSaved = 0f
    private var curScale = 0f
    private var zoomUntil = 0L
    private var zoomApplying = false
    private var lastUpAt = 0L

    private fun noteTouch(e: MotionEvent) {
        val now = System.currentTimeMillis()
        when (e.actionMasked) {
            MotionEvent.ACTION_POINTER_DOWN -> zoomUntil = now + 2500L // щипок двумя пальцами
            MotionEvent.ACTION_DOWN -> if (now - lastUpAt < 350L) zoomUntil = now + 2500L // двойное касание
            MotionEvent.ACTION_UP -> lastUpAt = now
        }
    }

    private fun onScale(newScale: Float) {
        curScale = newScale
        if (zoomApplying) return
        val ctx = appCtx ?: return
        if (System.currentTimeMillis() < zoomUntil) {
            // масштаб поменял сам человек: запоминаем
            zoomSaved = newScale
            CoglasTr.setZoom(ctx, desktop, newScale)
        } else if (zoomSaved > 0f && Math.abs(newScale / zoomSaved - 1f) > 0.03f) {
            // страница сама сбросила масштаб (новое окно, перерисовка) — возвращаем сохранённый
            applyZoom(500L)
        }
    }

    /** Вернуть сохранённый масштаб (через delay мс: страница к этому времени успевает разложиться). */
    @Suppress("DEPRECATION")
    fun applyZoom(delay: Long) {
        main.postDelayed({
            val w = web ?: return@postDelayed
            if (zoomSaved <= 0f || zoomApplying) return@postDelayed
            val cur = if (curScale > 0f) curScale else w.scale
            if (cur <= 0f || Math.abs(cur / zoomSaved - 1f) <= 0.03f) return@postDelayed
            zoomApplying = true
            try { w.zoomBy((zoomSaved / cur).coerceIn(0.05f, 20f)) } catch (e: Exception) { }
            main.postDelayed({ zoomApplying = false }, 900L)
        }, delay)
    }

    private fun applyUa(w: WebView) {
        w.settings.userAgentString = if (desktop) desktopUa else mobileUa
    }

    fun setDesktop(ctx: Context, on: Boolean) {
        CoglasTr.setDesktop(ctx, on)
        desktop = on
        zoomSaved = CoglasTr.zoom(ctx, on)
        curScale = 0f
        bridge.desktopMode = on
        val w = web ?: return
        applyUa(w)
        w.reload()
    }

    /** Открыть окно сайта из меню System по названию (de — немецкое, ru — русское). */
    fun openMenu(de: String, ru: String) {
        main.post {
            runJs("window.__cgOpenMenu ? window.__cgOpenMenu(" + JSONObject.quote(de) + "," + JSONObject.quote(ru) +
                ") : 'nohook'") { r ->
                if (r == "nohook") menuToast("Сайт ещё не загрузился. Подождите и нажмите снова.")
            }
        }
    }

    /** Окно сайта, которое надо открыть сразу после входа в COGLAS (кнопки «Заказы» / «Накладные» на «Работе»): (de, ru). */
    var pendingMenu: Pair<String, String>? = null
    private var pendingTries = 0

    fun runPendingMenu() {
        pendingTries = 0
        pendingStep()
    }

    private fun pendingStep() {
        val p = pendingMenu ?: return
        if (pendingTries++ > 40) { pendingMenu = null; return }
        main.post {
            runJs("window.__cgOpenMenu ? 'ready' : 'nohook'") { r ->
                if (r == "ready") {
                    pendingMenu = null
                    openMenu(p.first, p.second)
                } else {
                    main.postDelayed({ pendingStep() }, 700)
                }
            }
        }
    }

    /** Пока идёт сканер, итог открытия пункта меню получает он (без всплывающих сообщений). */
    var menuListener: ((String) -> Unit)? = null

    private fun menuToast(msg: String) {
        val c = appCtx ?: return
        android.widget.Toast.makeText(c, msg, android.widget.Toast.LENGTH_LONG).show()
    }

    /** Сканер штрихкодов приложения (с ИИ) вместо камеры сайта. */
    var nativeScan by mutableStateOf(true)
    /** Сканер в заказе: код вставляется в фильтр «Артикул GTIN», найденная позиция отмечается галочкой. */
    var gtinMode by mutableStateOf(true)
    /** Плавающие кнопки «Назад» и «Скан» приложения (перетаскиваются). */
    var fabs by mutableStateOf(true)
    var fabResetTick by mutableIntStateOf(0)
    /** Счётчик «товар найден и отмечен»: по нему рисуется галочка на экране. */
    var foundTick by mutableIntStateOf(0)
    /** Значок ожидания по центру экрана: сайт что-то грузит / приложение само нажимает и вставляет. */
    var busyNet by mutableStateOf(false)
    var busyAuto by mutableStateOf(false)
    var busyClick by mutableStateOf(false)
    /** Уведомление сайта после «Провести»: галочка и текст на 5 секунд. */
    var noticeTick by mutableIntStateOf(0)
    var noticeText by mutableStateOf("")
    var noticeError by mutableStateOf(false)
    var noticeGone by mutableStateOf(false)

    fun showNotice(kind: String, text: String) {
        noticeText = text
        noticeError = kind == "err"
        noticeGone = false
        noticeTick++
        if (kind != "post") return
        // накладная проведена: партия сканов закрыта
        appCtx?.let { try { ScanSession.clear(it) } catch (e: Exception) { } }
        appCtx?.let { try { MissingBarcodes.endSession(it) } catch (e: Exception) { } }
        // звуковой сигнал «накладная проведена, всё успешно»
        try {
            val tg = android.media.ToneGenerator(android.media.AudioManager.STREAM_MUSIC, 100)
            tg.startTone(android.media.ToneGenerator.TONE_PROP_BEEP, 300)
            main.postDelayed({ try { tg.release() } catch (e: Exception) { } }, 600)
        } catch (e: Exception) { }
    }
    var onSiteScan: (() -> Unit)? = null
    var onSiteDocScan: (() -> Unit)? = null
    private var scanOpen = false
    private var snapToken = 0

    fun requestScan() {
        main.post {
            if (scanOpen) return@post
            val f = onSiteScan ?: return@post
            scanOpen = true
            f()
        }
    }

    fun scanClosed() { scanOpen = false }

    /** Кнопка сканера приложения: имитируем нажатие на значок сканера страницы (сайт сам вызовет сканер приложения). Нет значка или сайт промолчал — открываем сканер сразу. */
    fun requestScanSmart() {
        main.post {
            if (scanOpen) return@post
            busyClick = true
            runJs("window.__cgClickSiteScan ? window.__cgClickSiteScan() : 'nohook'") { r ->
                if (r == "clicked") {
                    main.postDelayed({ busyClick = false; if (!scanOpen) requestScan() }, 1500)
                } else {
                    busyClick = false
                    requestScan()
                }
            }
        }
    }

    fun setFabs(ctx: Context, on: Boolean) {
        CoglasTr.setFabs(ctx, on)
        fabs = on
    }

    fun resetFabs(ctx: Context) {
        ctx.applicationContext.getSharedPreferences("coglas_tr", Context.MODE_PRIVATE).edit()
            .remove("fab_back_x").remove("fab_back_y").remove("fab_scan_x").remove("fab_scan_y").apply()
        fabResetTick++
    }

    fun setGtinMode(ctx: Context, on: Boolean) {
        CoglasTr.setGtin(ctx, on)
        gtinMode = on
        bridge.gtinNative = on
    }

    // ---------------- поиск через строку поиска сайта (вкладка App) ----------------
    private var searchSeq = 0
    private val searchCbs = HashMap<Int, (Boolean, String, String) -> Unit>()
    private val searchKeys = HashMap<Int, String>()
    private val searchTexts = HashMap<Int, String>()
    private val webScope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.Main.immediate)

    private suspend fun jsAwait(js: String): String = kotlinx.coroutines.suspendCancellableCoroutine { c ->
        runJs(js) { r -> if (c.isActive) c.resumeWith(Result.success(r)) }
    }

    private fun finishSearch(id: Int, ok: Boolean, resp: String, err: String) {
        val cb = searchCbs.remove(id) ?: return
        searchKeys.remove(id)
        cb(ok, resp, err)
    }

    fun siteSearchDone(id: Int, ok: Boolean, resp: String, body: String, err: String) {
        if (ok && body.isNotEmpty()) {
            // запрос сайта запоминаем: пригодится для прямых запросов приложения
            val k = searchKeys[id]
            val c = appCtx
            if (k != null && c != null) {
                val t = searchTexts[id]
                val ed = c.getSharedPreferences("coglas_tr", Context.MODE_PRIVATE).edit().putString("search_body_$k", body)
                if (!t.isNullOrEmpty()) ed.putString("search_text_$k", t)
                ed.apply()
            }
        }
        if (id != searchSeq) { searchCbs.remove(id); searchKeys.remove(id); return }
        finishSearch(id, ok, resp, err)
    }

    /** Поиск: приложение открывает раздел на сайте (если он не открыт), вводит текст в строку поиска сайта и получает ответ сайта. */
    fun siteSearch(key: String, de: String, ru: String, text: String, cb: (Boolean, String, String) -> Unit) {
        val id = ++searchSeq
        searchCbs.keys.toList().forEach { if (it != id) { searchCbs.remove(it); searchKeys.remove(it) } }
        searchCbs[id] = cb
        searchKeys[id] = key
        searchTexts[id] = text
        webScope.launch {
            try {
                val chk = "window.__cgOnPage ? window.__cgOnPage(" + JSONObject.quote(de) + "," + JSONObject.quote(ru) + ") : 'nohook'"
                var ok = jsAwait(chk) == "yes"
                if (!ok) {
                    openMenu(de, ru)
                    val t0 = System.currentTimeMillis()
                    while (System.currentTimeMillis() - t0 < 12000 && !ok) {
                        kotlinx.coroutines.delay(500)
                        if (id != searchSeq) return@launch
                        ok = jsAwait(chk) == "yes"
                    }
                }
                if (id != searchSeq) return@launch
                if (!ok) { finishSearch(id, false, "", "Не удалось открыть раздел на сайте"); return@launch }
                kotlinx.coroutines.delay(300)
                var r = "busy"
                var n = 0
                while (r == "busy" && n < 25) {
                    if (id != searchSeq) return@launch
                    r = jsAwait("window.__cgSiteSearch ? window.__cgSiteSearch(" + id + "," + JSONObject.quote(text) + ") : 'nohook'")
                    if (r == "busy") { kotlinx.coroutines.delay(700); n++ }
                }
                if (r != "started") { finishSearch(id, false, "", "Сайт не готов к поиску"); return@launch }
                kotlinx.coroutines.delay(35000)
                if (searchCbs.containsKey(id)) finishSearch(id, false, "", "Сайт не ответил")
            } catch (e: Exception) {
                finishSearch(id, false, "", "Ошибка поиска")
            }
        }
    }

    /** Синяя надпись «Отмечено: …» после того, как найденный товар отмечен галочкой. */
    var foundText by mutableStateOf("")
    var foundTextTick by mutableIntStateOf(0)
    var foundBannerShown by mutableStateOf(false)
    /** Какие уведомления уже показаны: при возврате на вкладку «Сайт» старые не повторяются. */
    var seenFoundTick = 0
    var seenBannerTick = 0
    var seenNoticeTick = 0

    fun scanFound(text: String = "") {
        if (text.isNotBlank()) {
            foundBad = false; foundText = text; foundTextTick++
            appCtx?.let { try { ScanSession.refineLast(it, text) } catch (e: Exception) { } }
        }
        foundTick++
        val c = appCtx ?: return
        try {
            val v: android.os.Vibrator? = if (android.os.Build.VERSION.SDK_INT >= 31) {
                (c.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? android.os.VibratorManager)?.defaultVibrator
            } else {
                @Suppress("DEPRECATION")
                c.getSystemService(Context.VIBRATOR_SERVICE) as? android.os.Vibrator
            }
            if (v == null || !v.hasVibrator()) return
            // два коротких уверенных импульса: «готово»
            v.vibrate(android.os.VibrationEffect.createWaveform(longArrayOf(0, 70, 80, 70), -1))
        } catch (e: Exception) { }
    }

    fun siteToast(msg: String) {
        val c = appCtx ?: return
        android.widget.Toast.makeText(c, msg, android.widget.Toast.LENGTH_LONG).show()
    }

    fun setNativeScan(ctx: Context, on: Boolean) {
        CoglasTr.setScan(ctx, on)
        nativeScan = on
        bridge.scanNative = on
    }

    /**
     * Код со сканера приложения подставляется в поле страницы и подтверждается Enter, как от сканера-«клавиатуры».
     * Внутри открытого заказа / накладной при включённых уведомлениях: первый скан кода уходит на сайт (сайт находит товар,
     * приложение ставит галочку), повторные сканы того же кода на сайт НЕ уходят — только считаются в приложении.
     * Выключены уведомления — каждый скан уходит на сайт, ничего не запоминается.
     */
    fun deliverScan(code: String) {
        // автоматика ждёт код палеты — её путь; иначе окно «Vereinnahmung» принимает код через «Erfassen»
        if (OrderRecv.expectsPalletCode()) deliverScanUsual(code)
        else main.post { Erfassen.scan(web, code.trim()) { deliverScanUsual(code) } }
    }

    private fun deliverScanUsual(code: String) {
        main.post { OrderScan.hideBig() }   // следующий код: прежнее число убираем сразу
        // идёт ввод штрихкода палеты в окне «Оприходование»: код не товар, в сеанс сканов и «ненайденные» не пишем,
        // повторный ввод того же кода тоже уходит на сайт. Проверяем сразу: после этого вызов afterSiteScan сбросит ожидание.
        val palletCode = OrderRecv.expectsPalletCode()
        main.post {
            if (palletCode) {
                sendScanToSite(code.trim())
                return@post
            }
            runJs("(window.__cgRec ? window.__cgRec() : '') + '|' + (window.__cgReceiptOpen && window.__cgReceiptOpen() ? 'receipt' : (window.__cgScanCtx ? window.__cgScanCtx() : ''))") { res ->
                val c = appCtx
                val rec = res.substringBefore('|', "")
                val k = res.substringAfter('|')
                if (c != null && rec.length > 1) ScanSession.open(c, rec)
                if (c != null && (k == "order" || k == "note") && (SiteIndex.matches(k) || SiteIndex.loading)) {
                    // список позиций у приложения: считаем сразу, галочка на сайте — в очереди
                    val clean = code.trim()
                    ScanSession.record(c, clean)
                    ScanSession.markSent(clean)
                    val n = ScanSession.items.firstOrNull { it.code == clean }?.count ?: 1
                    if (SiteIndex.ready) SiteIndex.lookup(c, clean) { h ->
                        if (h != null) { scanLocalFound(h.name, n); OrderScan.big(n, true) }
                    }
                    ScanMarker.add(c, clean)
                } else if (c != null && k == "receipt" && code.trim().matches(Regex("\\d{8}|\\d{12,14}"))) {
                    countOnReceipt(c, code.trim())
                } else if (c != null && appNotices && (k == "order" || k == "note")) {
                    val clean = code.trim()
                    val repeat = ScanSession.wasSent(clean)
                    try { ScanSession.record(c, clean) } catch (e: Exception) { }
                    if (repeat) {
                        val e = ScanSession.items.firstOrNull { it.code == clean }
                        scanLocalFound(e?.name.orEmpty(), e?.count ?: 1)
                        OrderScan.big(e?.count ?: 1, true)
                    } else {
                        ScanSession.markSent(clean)
                        if (SiteIndex.matches(k)) {
                            // все позиции записи уже прочитаны приложением: находим товар сразу, галочку на сайте ставим в фоне
                            SiteIndex.lookup(c, clean) { h ->
                                if (h != null) {
                                    try { ScanSession.refineCode(c, clean, h.article, h.name) } catch (e: Exception) { }
                                    val n = ScanSession.items.firstOrNull { it.code == clean }?.count ?: 1
                                    SiteIndex.markQuiet(clean)
                                    try { MissingBarcodes.touch(clean); MissingBarcodes.result(c, clean, true) } catch (e: Exception) { }
                                    scanLocalFound(h.name, n)
                                    OrderScan.big(n, true)
                                } else {
                                    try { checkMissing(c, clean, k) } catch (e: Exception) { }
                                }
                                sendScanToSite(code)
                            }
                        } else {
                            try { checkMissing(c, clean, k) } catch (e: Exception) { }
                            sendScanToSite(code)
                        }
                    }
                } else {
                    // внутри открытой записи считаем; вне записи (поиск, меню) ничего не запоминаем
                    // Wareneingang: считаем всегда; после «Назад» из накладной записи может не быть — заводим свою,
                    // чтобы эти сканы не перешли в следующий заказ
                    if (c != null && k == "we" && ScanSession.current.isEmpty()) ScanSession.open(c, "WE-" + System.currentTimeMillis())
                    val inRecord = k == "order" || k == "note" || k == "we" ||
                        (rec != "-" && ScanSession.current.isNotEmpty() && code.trim().matches(Regex("\\d{8}|\\d{12,14}")))
                    if (c != null && inRecord) {
                        ScanSession.record(c, code)
                        val n = ScanSession.items.firstOrNull { it.code == code.trim() }?.count ?: 0
                        if (n > 1 || k == "we") OrderScan.big(n, true)
                    }
                    sendScanToSite(code)
                }
            }
        }
    }

    /** Скан на открытом окне подсчёта: прибавляем к количеству этого товара, на сайт код не вводим. */
    private fun countOnReceipt(c: Context, code: String) {
        Thread {
            val article = ScanSession.items.firstOrNull { it.code == code }?.article?.ifBlank { null }
                ?: try { ProductDb.get(c).findByBarcode(code)?.shownArticle } catch (e: Exception) { null }
            main.post {
                if (article.isNullOrBlank()) {   // товара нет в каталоге: запоминаем и вводим на сайт
                    ScanSession.record(c, code)
                    sendScanToSite(code)
                }
                else runJs("window.__cgReceiptHas(" + JSONObject.quote(article) + ")") { r ->
                    if (r == "yes") {
                        try { ScanSession.record(c, code); ScanSession.markSent(code) } catch (e: Exception) { }
                        OrderScan.big(ScanSession.items.firstOrNull { it.code == code }?.count ?: 1, true)
                    } else OrderScan.big(0, false)
                }
            }
        }.start()
    }

    /** Код с внешнего сканера: если на окне подсчёта ждёт панель «Bereit zum scannen», вводим в неё; иначе обычный путь. */
    fun deliverExternal(code: String) {
        val clean = code.trim()
        main.post {
            Erfassen.scan(web, clean) {
                runJs("window.__cgPanelScan ? window.__cgPanelScan(" + JSONObject.quote(clean) + ") : 'no'") { r ->
                    if (r != "ok") deliverScanUsual(clean)
                }
            }
        }
    }

    fun carryScan(code: String) {
        carryWhenReady(code.trim(), 0)
    }

    /** Код из списка: ждём (до 15 с), пока откроется запись и прочитаются её позиции, затем считаем и показываем число. */
    private fun carryWhenReady(clean: String, tries: Int) {
        runJs("(window.__cgRec ? window.__cgRec() : '') + '|' + (window.__cgScanCtx ? window.__cgScanCtx() : '')") { res ->
            val rec = res.substringBefore('|', "")
            val k = res.substringAfter('|')
            val ready = (k == "order" || k == "note") && !SiteIndex.loading
            if (!ready && tries < 30) {
                main.postDelayed({ carryWhenReady(clean, tries + 1) }, 500)
                return@runJs
            }
            val c = appCtx
            if (c != null && rec.length > 1) ScanSession.open(c, rec)
            // этот код в записи уже посчитан: только отметка на сайте
            if (ScanSession.items.any { it.code == clean }) {
                ScanSession.markSent(clean)
                sendScanToSite(clean)
            } else {
                ScanSession.seed(clean)
                deliverScan(clean)
            }
            // число на экране: не на всех путях скана оно показывается само (первый скан = 1)
            main.postDelayed({
                val item = ScanSession.items.firstOrNull { it.code == clean || it.article == clean }
                if (item != null && !OrderScan.bigShown && !ScanSession.rejected(clean)) OrderScan.big(item.count, true)
            }, 1500)
        }
    }

    private fun sendScanToSite(code: String) {
        runJs("window.__cgScanResult ? window.__cgScanResult(" + JSONObject.quote(code) + ") : 'nohook'") { r ->
            if (r != "ok") {
                ScanSession.unmarkSent(code)
                val ctx = appCtx
                if (ctx != null) {
                    val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
                    cm.setPrimaryClip(android.content.ClipData.newPlainText("barcode", code))
                    android.widget.Toast.makeText(ctx, "Нет поля для кода на странице. Код скопирован: $code", android.widget.Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    /** Красная надпись вместо синей: код не найден. */
    var foundBad by mutableStateOf(false)

    fun scanLocalFound(name: String, count: Int) {
        foundBad = false
        foundText = "Нашли" + (if (name.isNotBlank()) ": $name" else "") + " · отсканировано: $count"
        foundTextTick++
        scanFound()
    }

    /**
     * Ненайденные коды в окнах «Заказ» / «Накладная». Режим GTIN в заказе: итог сообщает страница (scanVerdict).
     * Иначе код ищется в каталоге приложения.
     */
    private fun checkMissing(c: Context, code: String, kind: String) {
        MissingBarcodes.touch(code)
        if (gtinMode) return   // итог (и звук) сообщает страница: scanVerdict
        finishMissing(c, code)
    }

    /** Кода нет среди позиций открытой записи: на сайт не вводим, показываем ошибку. */
    fun notInRecord(c: Context, code: String) {
        ScanSession.unmarkSent(code)
        OrderScan.big(0, false)
        MissingBarcodes.touch(code)
        finishMissing(c, code)
    }

    fun onBuchenClick(rows: Int) { try { BuchenLog.snapshot(appCtx, rows) } catch (e: Exception) { } }

    fun onBuchenPressed() {
        homeMode = true
        MoveAll.visible = true
        BuchenScan.open = true
        appCtx?.let { try { ScanSession.buchenPressed(it) } catch (e: Exception) { } }
    }

    fun onNewNote(order: String, note: String) {
        appCtx?.let { ScanSession.link(it, order, note) }
    }

    fun onRecord(id: String) {
        val c = appCtx ?: return
        if (id.length > 1) ScanSession.open(c, id)
        // пока висит «Продолжить подсчёт?», запись не закрываем: сайт при загрузке на миг выглядит «закрытым»,
        // и окно пропадало раньше, чем человек успевал ответить
        else if (id == "-" && ScanSession.resumeAsk == null) { ScanSession.close(c); OrderScan.hideBig() }
    }

    fun onManualMark(rec: String, key: String, name: String, on: Boolean) {
        val c = appCtx ?: return
        try {
            if (rec.length > 1) ScanSession.open(c, rec)
            ScanSession.manualMark(c, key, name, on)
        } catch (e: Exception) { }
    }

    fun onResetClick() {
        val c = appCtx ?: return
        try { ScanSession.clear(c) } catch (e: Exception) { }
        OrderScan.hideBig()
    }

    fun onProcessed(doc: String, json: String) {
        val c = appCtx ?: return
        try { BuchenLog.processed(c, doc, json) } catch (e: Exception) { }
        try {
            val a = JSONArray(json)
            Waiting.processed(c, doc, (0 until a.length()).mapNotNull { a.optJSONObject(it) }.map {
                WaitRow(it.optString("article"), "", it.optString("qty").toIntOrNull(), it.optString("expiry"))
            })
        } catch (e: Exception) { }
    }

    fun onPosted(text: String) {
        val c = appCtx ?: return
        if (homeMode) MoveAll.visible = true   // «домик» уже нажали — «Переместить всё» заново не показываем
        try { BuchenLog.posted(c, text) } catch (e: Exception) { }
        // партия закрыта и тогда, когда вспомогательные уведомления выключены
        try { ScanSession.posted(c) } catch (e: Exception) { }
        try { MissingBarcodes.endSession(c) } catch (e: Exception) { }
    }

    fun siteVerdict(code: String, found: Boolean) {
        val c = appCtx ?: return
        if (!found) ScanSession.unmarkSent(code)   // сайт не нашёл: следующий скан этого кода снова уйдёт на сайт
        if (!appNotices) return   // без уведомлений ничего не запоминаем
        // товар уже показан найденным по прочитанному списку записи: сайт подтвердил — повторно не шумим; не подтвердил — ошибка, как обычно
        if (SiteIndex.takeQuiet(code) && found) return
        // совпало — число сканов этого кода и обычный сигнал; не совпало — ✕ и сигнал ошибки
        if (found) OrderScan.big(ScanSession.items.firstOrNull { it.code == code }?.count ?: 1, true) else OrderScan.big(0, false)
        if (found) { MissingBarcodes.result(c, code, true); return }
        finishMissing(c, code)
    }

    /** Сайт (или режим без сайта) товар не нашёл: смотрим каталог приложения; нет и там — считаем ненайденным. */
    private fun finishMissing(c: Context, code: String, onResult: ((Boolean, String) -> Unit)? = null) {
        val app = c.applicationContext
        Thread {
            val p = try { ProductDb.get(app).findByBarcode(code) } catch (e: Exception) { null }
            val inDb = p != null
            main.post {
                onResult?.invoke(inDb, p?.name.orEmpty())
                if (inDb) { MissingBarcodes.result(app, code, true); return@post }
                runJs("window.__cgScanRef ? window.__cgScanRef() : ''") { ref ->
                    MissingBarcodes.result(app, code, false, if (ref.startsWith("#")) ref else "")
                }
            }
        }.start()
    }

    // камера для сканера на сайте: сначала разрешение Android, потом разрешение странице
    var camLauncher: (() -> Unit)? = null
    private var pendingPermission: PermissionRequest? = null

    fun camResult(granted: Boolean) {
        val req = pendingPermission
        pendingPermission = null
        if (req != null) {
            if (granted) req.grant(arrayOf(PermissionRequest.RESOURCE_VIDEO_CAPTURE)) else req.deny()
        }
    }

    fun asset(ctx: Context, name: String): String =
        ctx.assets.open("coglas/$name").bufferedReader(Charsets.UTF_8).use { it.readText() }

    private fun hostOk(url: String?): Boolean =
        try { android.net.Uri.parse(url).host?.endsWith(HOST) == true } catch (e: Exception) { false }

    @SuppressLint("SetJavaScriptEnabled")
    fun view(ctx: Context): WebView {
        appCtx = ctx.applicationContext
        web?.let { w ->
            (w.context as? MutableContextWrapper)?.baseContext = ctx
            (w.parent as? ViewGroup)?.removeView(w)
            holdParent = null
            w.alpha = 1f
            w.layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
            w.onResume()
            w.resumeTimers()
            return w
        }
        val app = ctx.applicationContext
        trOn = CoglasTr.enabled(app)
        bridge.translateOn = trOn
        nativeScan = CoglasTr.scan(app)
        bridge.scanNative = nativeScan
        gtinMode = CoglasTr.gtin(app)
        fabs = CoglasTr.fabs(app)
        bridge.gtinNative = gtinMode
        desktop = CoglasTr.desktop(app)
        bridge.desktopMode = desktop
        dark = CoglasTr.dark(app)
        bridge.darkMode = dark
        listView = CoglasTr.listView(app)
        noticeStyle = CoglasTr.noticeStyle(app)
        appNotices = CoglasTr.notices(app)
        bridge.noticesNative = appNotices
        bridge.listMode = listView
        searchTop = CoglasTr.searchTop(app)
        bridge.searchTop = searchTop
        CoglasPages.init(app)

        val dict = CoglasTr.dictJson(app).replace("\\", "\\\\").replace("'", "\\'")
        zoomSaved = CoglasTr.zoom(app, desktop)
        // bar.js (увеличенная шапка, полоса окон, кнопка сканера в шапке) не подключается: шапка сайта не переделывается.
        // pin.js только закрепляет её наверху на вертикальном экране; на горизонтальном она уезжает вместе со страницей.
        // sitesearch.js: поисковик сайта на самом верху (кроме заказов и накладных).
        // scanbtn.js добавляет в шапку сайта жёлто-оранжевую кнопку «Скан» (вертикальный экран); плавающая «Скан» остаётся в ландшафте и когда шапки нет (siteBar = false).
        script = asset(app, "hook.js") + "\n" + asset(app, "rowtap.js") + "\n" + asset(app, "uncheck.js") + "\n" + asset(app, "sitesearch.js") + "\n" + asset(app, "receipt.js") + "\n" + asset(app, "app.js").replace("__DICT__", dict) + "\n" + asset(app, "unload.js") + "\n" + asset(app, "scanctx.js") + "\n" + asset(app, "erfassen.js") + "\n" + asset(app, "shelf.js") + "\n" + asset(app, "fit.js") + "\n" + asset(app, "pickvoice.js")
        PickVoice.init(app)

        val w = WebView(MutableContextWrapper(ctx))
        // ВАЖНО: без match_parent WebView внутри Compose считает свою высоту «по содержимому» (0),
        // и у сайта 100% / 100vh превращаются в 0 — страница рисуется только шапкой.
        w.layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        val s = w.settings
        s.javaScriptEnabled = true
        s.domStorageEnabled = true
        s.useWideViewPort = true
        s.loadWithOverviewMode = true
        s.setSupportZoom(true)
        s.builtInZoomControls = true
        s.displayZoomControls = false
        s.mediaPlaybackRequiresUserGesture = false
        s.mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
        s.textZoom = 100
        // планшет: большая страница не успевала дорисоваться и оставалась пустая нижняя часть
        if (android.os.Build.VERSION.SDK_INT >= 23) s.offscreenPreRaster = true
        mobileUa = s.userAgentString
        // десктопный User-Agent: без "Android", "Mobile" и "wv"
        desktopUa = mobileUa
            .replace(Regex("\\(Linux; Android[^)]*\\)"), "(X11; Linux x86_64)")
            .replace(" Mobile", "")
            .replace("; wv", "")
        if (desktop) s.userAgentString = desktopUa
        w.overScrollMode = View.OVER_SCROLL_NEVER
        // Свайп вверх-вниз по сайту: не отдавать жест родителям (боковой свайп вкладок, прокрутки Compose),
        // иначе сайт получает ACTION_CANCEL посреди движения и «залипает».
        w.setOnTouchListener { v, e ->
            noteTouch(e)
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE -> v.parent?.requestDisallowInterceptTouchEvent(true)
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    v.parent?.requestDisallowInterceptTouchEvent(false)
                    // страница у верхней/нижней границы: лишний толчок перерисовки, чтобы не оставалась пустая полоса
                    v.postInvalidateDelayed(120L)
                    v.postInvalidateDelayed(600L)
                }
            }
            false
        }
        w.isVerticalScrollBarEnabled = false
        w.isHorizontalScrollBarEnabled = false
        w.setBackgroundColor(darkBg(dark))
        // Размер окна сайта изменился (панель кнопок внизу уехала/приехала, клавиатура, поворот): WebView иногда продолжает рисовать
        // страницу по старой высоте, а ниже остаётся серая пустота. Заставляем его заново принять размер и перерисоваться.
        var lastW = 0
        var lastH = 0
        w.addOnLayoutChangeListener { v, l, t0, r, b, _, _, _, _ ->
            val nw = r - l
            val nh = b - t0
            if (nw > 0 && nh > 0 && (nw != lastW || nh != lastH)) {
                lastW = nw; lastH = nh
                val wv = v as? WebView ?: return@addOnLayoutChangeListener
                for (d in longArrayOf(60L, 300L, 900L)) {
                    main.postDelayed({
                        if (web === wv) {
                            wv.requestLayout()
                            wv.invalidate()
                            wv.evaluateJavascript("try{window.dispatchEvent(new Event('resize'))}catch(e){}", null)
                        }
                    }, d)
                }
            }
        }

        CookieManager.getInstance().apply {
            setAcceptCookie(true)
            setAcceptThirdPartyCookies(w, true)
        }

        bridge.onResult = { id, status, body -> pending.remove(id)?.invoke(status, body) }
        bridge.onTranslate = { json -> translate(json) }
        bridge.onScan = { requestScan() }
        bridge.onShowKb = {
            val v = web
            if (v != null) {
                v.requestFocus()
                val imm = app.getSystemService(Context.INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager
                imm.showSoftInput(v, android.view.inputmethod.InputMethodManager.SHOW_IMPLICIT)
            }
        }
        bridge.onMenuResult = { m ->
            val l = menuListener
            if (l != null) l(m) else if (m != "ok") menuToast(m)
        }
        bridge.onPageChanged = { if (Session.isAdmin) scheduleSnapshot(900L) }
        CoglasPages.onNewForm = {
            if (Session.isAdmin) {
                scheduleSnapshot(1800L)
                // второй снимок позже: первый мог застать ещё старую страницу (заголовок и кнопки соседнего окна)
                val k = CoglasPages.currentKey()
                main.postDelayed({ if (web != null && CoglasPages.currentKey() == k) snapshot() }, 4500L)
            }
        }
        w.addJavascriptInterface(bridge, "WmsBridge")
        if (WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
            WebViewCompat.addDocumentStartJavaScript(w, script, setOf("https://stroeh.coglas.com"))
            docStart = true
        }

        w.setDownloadListener { url, _, _, _, _ ->
            try {
                app.startActivity(
                    Intent(Intent.ACTION_VIEW, android.net.Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                )
            } catch (e: Exception) {
            }
        }

        w.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                val host = request.url.host ?: return false
                if (host.endsWith(HOST)) return false
                try {
                    app.startActivity(Intent(Intent.ACTION_VIEW, request.url).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                } catch (e: Exception) {
                }
                return true
            }

            override fun onPageStarted(view: WebView, url: String?, favicon: Bitmap?) {
                loadError = ""
                busyNet = false; busyAuto = false
                // запасной вариант, если DOCUMENT_START_SCRIPT не поддерживается
                if (!docStart && hostOk(url)) view.evaluateJavascript(script, null)
            }

            override fun onScaleChanged(view: WebView?, oldScale: Float, newScale: Float) {
                onScale(newScale)
            }

            override fun onPageFinished(view: WebView, url: String?) {
                if (hostOk(url)) {
                    view.evaluateJavascript(script, null); watch(view); nudge(view, 0)
                    pushUnload()
                    applyZoom(1500L)
                    bgRefresh()
                    pageReady = true
                }
                canGoBack = view.canGoBack()
            }

            override fun doUpdateVisitedHistory(view: WebView, url: String?, isReload: Boolean) {
                canGoBack = view.canGoBack()
                if (Session.isAdmin && hostOk(url)) scheduleSnapshot(2500L)
            }

            override fun onRenderProcessGone(view: WebView, detail: android.webkit.RenderProcessGoneDetail): Boolean {
                // система убила процесс WebView (нехватка памяти / сон): страница стала бы пустой — создаём заново
                Diag.log("webview", "процесс сайта остановлен, создаю заново")
                main.post { recreateView() }
                return true
            }

            override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
                if (request.isForMainFrame) Diag.log("сеть", error.description.toString())
                if (request.isForMainFrame) loadError = "Нет соединения с сайтом Coglas. Проверьте интернет."
            }
        }

        Diag.init(app)
        w.webChromeClient = object : WebChromeClient() {
            override fun onConsoleMessage(m: android.webkit.ConsoleMessage): Boolean {
                if (m.messageLevel() == android.webkit.ConsoleMessage.MessageLevel.ERROR) Diag.log("js", m.message() + " (строка " + m.lineNumber() + ")")
                return false
            }

            override fun onProgressChanged(view: WebView, newProgress: Int) {
                progress = newProgress
            }

            override fun onPermissionRequest(request: PermissionRequest) {
                main.post {
                    val okHost = request.origin.host?.endsWith(HOST) == true
                    if (!okHost || PermissionRequest.RESOURCE_VIDEO_CAPTURE !in request.resources) {
                        request.deny()
                        return@post
                    }
                    if (nativeScan) {
                        // запасной путь: страница всё же попросила камеру — отдаём сканеру приложения
                        request.deny()
                        requestScan()
                        return@post
                    }
                    if (ContextCompat.checkSelfPermission(app, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
                        request.grant(arrayOf(PermissionRequest.RESOURCE_VIDEO_CAPTURE))
                    } else {
                        val launch = camLauncher
                        if (launch == null) {
                            request.deny()
                        } else {
                            pendingPermission = request
                            launch()
                        }
                    }
                }
            }
        }

        w.loadUrl(START_URL)
        web = w
        return w
    }

    private var holdParent: ViewGroup? = null

    /**
     * Окна приложения, которые работают с сайтом через его страницу (поиск артикулов и т.п.), на время работы крепят страницу
     * к экрану: размером 2 пикселя и почти прозрачную. Страница, отцеплённая от экрана, через несколько секунд «засыпает»
     * и перестаёт отвечать на запросы. Если сайт ещё не открывался, ничего не делает.
     */
    fun hold(act: android.app.Activity) {
        val w = web ?: return
        if (w.parent != null) {
            w.onResume()
            w.resumeTimers()
            return
        }
        val root = act.findViewById<ViewGroup>(android.R.id.content) ?: return
        (w.context as? MutableContextWrapper)?.baseContext = act
        w.alpha = 0.01f
        root.addView(w, android.widget.FrameLayout.LayoutParams(2, 2))
        holdParent = root
        w.onResume()
        w.resumeTimers()
    }

    /** Окно закрыто: страница снова отцепляется (только если держали её мы). */
    fun release() {
        val w = web ?: return
        val hp = holdParent ?: return
        holdParent = null
        if (w.parent === hp) {
            hp.removeView(w)
            w.alpha = 1f
            appCtx?.let { (w.context as? MutableContextWrapper)?.baseContext = it }
        }
    }

    /** Экран закрыт: сайт остаётся жить (сессия и страница сохраняются), но отцепляется от экрана. */
    fun detach() {
        bgDetach()
        val w = web ?: return
        (w.parent as? ViewGroup)?.removeView(w)
        appCtx?.let { (w.context as? MutableContextWrapper)?.baseContext = it }
        CookieManager.getInstance().flush()
    }

    /**
     * Сторож: через 25 с после загрузки смотрим, что на странице. Если перевод уже запущен, а страница пустая —
     * перезагружаем сайт без перевода (сайт важнее перевода). Если перевод даже не стартовал — виноват не он.
     */
    private fun watch(view: WebView) {
        val token = ++watchToken
        main.postDelayed({
            if (token != watchToken || web !== view || !trOn) return@postDelayed
            if (bridge.translateOn.not()) return@postDelayed
            view.evaluateJavascript("(document.body?document.body.innerText.trim().length:0)+'|'+(window.__cgStat||'')") { raw ->
                val v = (raw ?: "").trim('"')
                val len = v.substringBefore('|').toIntOrNull() ?: return@evaluateJavascript
                val stat = v.substringAfter('|', "")
                if (len >= 40) return@evaluateJavascript
                when (stat) {
                    "on", "off:loop" -> {
                        trSafe = true
                        bridge.translateOn = false
                        trNote = "Сайт не отрисовался с переводом — открыт без перевода."
                        view.reload()
                    }
                    "nostart" -> trNote = "Сайт не вышел с экрана загрузки (перевод ещё не запускался). Проверьте интернет и вход."
                    else -> { }
                }
            }
        }, 25000L)
    }

    /** Раз в полсекунды заставляем WebView перерисоваться: без этого он мог «замирать» с пустым экраном. */
    private fun nudge(view: WebView, n: Int) {
        if (n > 12) return
        main.postDelayed({
            if (web === view) {
                view.invalidate()
                if (n % 4 == 0) { view.onResume(); view.resumeTimers() }
                nudge(view, n + 1)
            }
        }, 500L)
    }

    private fun recreateView() {
        val old = web ?: return
        (old.parent as? ViewGroup)?.removeView(old)
        try { old.destroy() } catch (e: Exception) { }
        web = null
        pending.clear()
        trBusy = 0
        viewKey++
    }

    /** Экран снова виден: будим WebView (после сна/фона он мог остановить таймеры и отрисовку). */
    fun wake() {
        bg?.let { b -> b.onResume(); b.resumeTimers() }
        val w = web ?: return
        w.onResume()
        w.resumeTimers()
        w.postInvalidate()
    }

    fun goBack(): Boolean {
        val w = web ?: return false
        return if (w.canGoBack()) { w.goBack(); true } else false
    }

    /**
     * Системная «Назад» на вкладке «Сайт»: сайт — одностраничный (история WebView не меняется), поэтому нажимаем
     * кнопку «Назад» самой страницы (.btn-back или кнопка с текстом Назад/Zurück). onResult(true) — нажата.
     */
    fun siteBack(onResult: (Boolean) -> Unit) {
        main.post {
            SiteForward.remember { runJs(SITE_BACK_JS) { r -> onResult(r == "clicked") } }
        }
    }

    private const val SITE_BACK_JS = """(function(){
function vis(e){try{var r=e.getBoundingClientRect();if(r.width<=0||r.height<=0)return false;
var cs=getComputedStyle(e);return cs.visibility!=='hidden'&&cs.display!=='none'&&!e.disabled&&e.id!=='__cgScanBtn';}catch(x){return false;}}
function all(q){return [].slice.call(document.querySelectorAll(q)).filter(vis);}
function head(e){return !!e.closest('.topbar,nav.navbar,nav.navbar-fixed-top,[data-cgpin]');}
function hit(i){return i.closest('a,button,[role=button],[ng-click],.btn-back')||i;}
var back=all('a,button,[role=button],.btn').filter(function(e){
return !head(e)&&/^[←‹<\s]*(назад|zurück|zurueck|back)$/i.test((e.textContent||'').replace(/\s+/g,' ').trim());})[0];
var arrow=all('.btn-back,[class*=chevron-left],[class*=angle-left],[class*=arrow-left]').filter(head)[0];
var home=all('[class*=fa-home],[class*=fa-house],[class*=glyphicon-home],[class*=icon-home]').filter(head)[0];
var b=back||(arrow&&hit(arrow))||(home&&hit(home))||all('.btn-back')[0];
if(!b)return 'none';
try{b.click();}catch(x){return 'none';}return 'clicked';})()"""

    /** Ландшафт: сайт читает это через мост (isLand) и перестаёт прижимать свою шапку к верху экрана. */
    @Volatile var landscape = false
    fun applyLandscape(on: Boolean) {
        landscape = on
        main.post { web?.evaluateJavascript("try{window.__cgBarPlace&&window.__cgBarPlace()}catch(e){}", null) }
    }

    /** Дата из календаря приложения → в поле даты, на которое нажали на сайте (в фоне). */
    fun deliverDate(value: String) {
        main.post { runJs("window.__cgDateResult ? window.__cgDateResult(" + JSONObject.quote(value) + ") : 'nohook'") { } }
    }

    fun reload() { web?.reload() }

    @Volatile var restoreUntil = 0L
    private var restoreSeq = 0

    /** Долгое нажатие «←»: обновить зависшую страницу и вернуть галочки, количества и A / EURO. */
    fun reloadAndRestore(ctx: Context) {
        val w = web ?: return
        val app = ctx.applicationContext
        ScanSession.load(app)
        // повторное нажатие, пока прежнее восстановление не закончено: запись не теряем
        val rec = ScanSession.openId.ifEmpty { ScanSession.reloadRec }
        restoreUntil = System.currentTimeMillis() + 10 * 60_000L
        ScanSession.reloadRec = rec
        ScanMarker.restart()
        android.widget.Toast.makeText(app, "Обновляю страницу…", android.widget.Toast.LENGTH_SHORT).show()
        val seq = ++restoreSeq
        // метка на старой странице: пока она есть, новая ещё не загрузилась
        w.evaluateJavascript("window.__cgOld = true", null)
        w.stopLoading()
        w.reload()
        if (rec.isNotEmpty()) restoreWhenReady(app, rec, seq, System.currentTimeMillis() + 5 * 60_000L, 0)
    }

    /** Ждём, пока на новой странице появится список той же записи (два раза подряд), и отмечаем заново. */
    private fun restoreWhenReady(app: Context, rec: String, seq: Int, until: Long, seen: Int) {
        main.postDelayed({
            if (seq != restoreSeq) return@postDelayed
            if (System.currentTimeMillis() > until) { ScanSession.reloadRec = ""; return@postDelayed }
            var answered = false
            fun next(n: Int) { if (!answered) { answered = true; restoreWhenReady(app, rec, seq, until, n) } }
            // страница зависла и не отвечает: спрашиваем снова
            val silent = Runnable { next(0) }
            main.postDelayed(silent, 3000)
            runJs("!window.__cgOld && window.__cgRec && window.__cgScanCtx && document.querySelector('input[type=checkbox]') ? window.__cgRec() + '|' + window.__cgScanCtx() : ''") { res ->
                main.removeCallbacks(silent)
                val k = res.substringAfter('|', "")
                val ready = res.substringBefore('|') == rec && (k == "order" || k == "note")
                if (answered || seq != restoreSeq) return@runJs
                if (ready && seen >= 1) {
                    answered = true
                    ScanSession.restoreAfterReload(app, rec)
                    ScanSession.reloadRec = ""
                } else next(if (ready) seen + 1 else 0)
            }
        }, 1000)
    }

    /** Страница сайта создана (запросы к API идут через неё). */
    fun alive(): Boolean = web != null

    /** Создать страницу сайта в фоне, если её ещё нет: сессия входа общая, запросы работают и без открытого окна Coglas. Главный поток. */
    fun ensure(ctx: Context) { if (web == null) view(ctx) }

    private var lastSoftReload = 0L

    /** Страница «застряла» (нет связи с её скриптом): перезагрузить, но не чаще раза в минуту. true — перезагрузка запущена. */
    fun reloadIfStuck(): Boolean {
        val now = System.currentTimeMillis()
        if (web == null || now - lastSoftReload < 60_000L) return false
        lastSoftReload = now
        main.post { web?.reload() }
        return true
    }
    fun home() { web?.loadUrl(START_URL) }

    /** Автоматика: уйти на главную страницу сайта (в той же вкладке, где работает автоматика) — закрывает любую открытую форму. */
    fun homeAuto() { main.post { (if (bgUsable()) bg else web)?.loadUrl(START_URL) } }

    fun setTranslate(ctx: Context, on: Boolean) {
        CoglasTr.setEnabled(ctx, on)
        trOn = on
        trSafe = false
        bridge.translateOn = on
        // выключили — страница перезагружается и снова показывается по-немецки; включили — переводится
        web?.reload()
    }

    /** full = true: «перевести полностью» — в перевод идут и длинные строки, и строки с цифрами, и слова ЗАГЛАВНЫМИ. */
    fun retryTranslate(full: Boolean = false) {
        trNote = ""
        web?.evaluateJavascript("window.__cgRetry && window.__cgRetry(" + full + ")", null)
    }

    /** Снять данные страницы через delay мс; частые вызовы склеиваются в один. */
    fun scheduleSnapshot(delay: Long) {
        val t = ++snapToken
        main.postDelayed({ if (t == snapToken && web != null) snapshot() }, delay)
    }

    /** Снять данные текущей страницы сайта (заголовки, кнопки, меню, поля) для списка «что делать в App». */
    fun snapshot(done: (() -> Unit)? = null) {
        val ctx = appCtx ?: return
        runJs(asset(ctx, "pageinfo.js")) { txt ->
            CoglasPages.update(txt)
            done?.invoke()
        }
    }

    // ---------------- выполнить JS на странице ----------------

    /**
     * «Работа → Разгрузка» → сайт: список разгрузок с EB (номер машины и дата привоза) для автозаполнения формы
     * «Добавить накладную» (unload.js). Вызывается при загрузке страницы и при любом изменении записей разгрузки.
     */
    fun pushUnload() {
        val w = web ?: return
        val c = appCtx ?: return
        try {
            UnloadStore.load(c)
            val fmt = java.text.SimpleDateFormat("dd.MM.yyyy", java.util.Locale.ROOT)
            val arr = org.json.JSONArray()
            UnloadStore.items.forEach { r ->
                r.allDocs().filter { it.eb.isNotBlank() }.forEach { d ->
                    arr.put(
                        JSONObject().put("id", r.id).put("eb", Ai.latinOrder(d.eb)).put("car", r.car).put("doc", d.docNo)
                            .put("date", fmt.format(java.util.Date(r.arrivedAt)))
                    )
                }
            }
            val js = "window.__cgUnload=" + arr.toString() + ";"
            main.post { try { w.evaluateJavascript(js, null) } catch (e: Exception) { } }
        } catch (e: Exception) {
        }
    }

    // ---------------- фоновая вкладка (как вторая вкладка браузера) ----------------
    // Второй WebView с тем же входом (куки и хранилище общие). Автоматика заказов и накладных (OrderScan, OrderNote, OrderRecv)
    // работает в нём, поэтому не мешает тому, что открыто на видимой вкладке «Сайт», и наоборот. Пока фоновая вкладка
    // не загрузилась или показывает экран входа, автоматика работает на видимом сайте, как раньше.

    val bgBridge = CgBridge().apply { quiet = true; noticesNative = false; scanNative = false; translateOn = false }
    private var bg: WebView? = null
    private var bgScript = ""
    /** Меняется, если фоновую вкладку пришлось создать заново. */
    var bgKey by mutableIntStateOf(0)
    /** Фоновая вкладка загружена, вход выполнен: можно работать в ней. */
    @Volatile var bgReady = false
    private var bgReloads = 0

    @Volatile private var bgPausedUntil = 0L

    fun bgUsable(): Boolean = bgReady && bg != null && System.currentTimeMillis() >= bgPausedUntil

    /** Фоновая вкладка не справилась: на это время автоматика работает на видимом сайте. */
    fun hasBg(): Boolean = bg != null

    fun bgPause(ms: Long) { bgPausedUntil = System.currentTimeMillis() + ms }

    private fun bgCheck(w: WebView) {
        w.evaluateJavascript("(document.querySelector('input[type=password]')?'login':'ok')") { raw ->
            if (bg !== w) return@evaluateJavascript
            bgReady = (raw ?: "").contains("ok")
        }
    }

    /** Если вход в фоновой вкладке не прошёл, а на видимой странице он уже есть: перезагружаем фоновую (куки уже общие). */
    private fun bgRefresh() {
        val w = bg ?: return
        if (bgReady || bgReloads >= 6) return
        bgReloads++
        main.postDelayed({ if (bg === w && !bgReady) w.loadUrl(START_URL) }, 2500L)
    }

    @SuppressLint("SetJavaScriptEnabled")
    fun bgView(ctx: Context): WebView {
        appCtx = ctx.applicationContext
        bg?.let { w ->
            (w.context as? MutableContextWrapper)?.baseContext = ctx
            (w.parent as? ViewGroup)?.removeView(w)
            w.layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
            w.onResume()
            w.resumeTimers()
            return w
        }
        val app = ctx.applicationContext
        if (bgScript.isEmpty()) bgScript = asset(app, "hook.js")
        val w = WebView(MutableContextWrapper(ctx))
        w.layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        val s = w.settings
        s.javaScriptEnabled = true
        s.domStorageEnabled = true
        s.useWideViewPort = true
        s.loadWithOverviewMode = true
        s.mediaPlaybackRequiresUserGesture = false
        s.mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
        s.textZoom = 100
        // тот же вид сайта, что на видимой вкладке (мобильный или как на ПК): скрипты автоматики рассчитаны на него
        if (desktop) {
            val ua = s.userAgentString
            s.userAgentString = ua
                .replace(Regex("\\(Linux; Android[^)]*\\)"), "(X11; Linux x86_64)")
                .replace(" Mobile", "")
                .replace("; wv", "")
        }
        w.overScrollMode = View.OVER_SCROLL_NEVER
        w.setBackgroundColor(android.graphics.Color.WHITE)
        CookieManager.getInstance().setAcceptThirdPartyCookies(w, true)
        w.addJavascriptInterface(bgBridge, "WmsBridge")
        if (WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
            WebViewCompat.addDocumentStartJavaScript(w, bgScript, setOf("https://stroeh.coglas.com"))
        }
        w.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                val host = request.url.host ?: return false
                return !host.endsWith(HOST)
            }

            override fun onPageStarted(view: WebView, url: String?, favicon: Bitmap?) {
                bgReady = false
            }

            override fun onPageFinished(view: WebView, url: String?) {
                if (!hostOk(url)) return
                view.evaluateJavascript(bgScript, null)
                // страница одностраничная: даём ей время нарисовать форму входа или рабочий экран, потом смотрим, что на ней
                main.postDelayed({ if (bg === view) bgCheck(view) }, 2500L)
                main.postDelayed({ if (bg === view && !bgReady) bgCheck(view) }, 6000L)
            }
        }
        w.loadUrl(START_URL)
        bg = w
        return w
    }

    private fun bgDetach() {
        val w = bg ?: return
        (w.parent as? ViewGroup)?.removeView(w)
        appCtx?.let { (w.context as? MutableContextWrapper)?.baseContext = it }
    }

    /** Касание пальцем во вкладке: фоновой (isBg) или видимой. Вызывается из потока моста, само касание — в основном потоке. */
    fun realTapOn(isBg: Boolean, x: Double, y: Double, innerWidth: Double): Boolean {
        val w = (if (isBg) bg else web) ?: return false
        if (w.width <= 0 || innerWidth <= 0.0) return false
        // масштаб «CSS-пиксель → пиксель экрана» берём из ширины окна страницы
        val k = w.width.toDouble() / innerWidth
        val px = (x * k).toFloat()
        val py = (y * k).toFloat()
        main.post {
            try {
                val t0 = android.os.SystemClock.uptimeMillis()
                val down = MotionEvent.obtain(t0, t0, MotionEvent.ACTION_DOWN, px, py, 0)
                w.dispatchTouchEvent(down); down.recycle()
                main.postDelayed({
                    try {
                        val t1 = android.os.SystemClock.uptimeMillis()
                        val up = MotionEvent.obtain(t0, t1, MotionEvent.ACTION_UP, px, py, 0)
                        w.dispatchTouchEvent(up); up.recycle()
                    } catch (e: Exception) {}
                }, 70L)
            } catch (e: Exception) {}
        }
        return true
    }

    /** Для автоматики заказов: фоновая вкладка, если она готова, иначе видимый сайт (как раньше). */
    fun runJsAuto(js: String, onResult: (String) -> Unit) {
        val w = if (bgUsable()) bg else web
        if (w == null) { onResult("Сайт ещё не открыт."); return }
        w.evaluateJavascript(js) { raw ->
            val text = try {
                (JSONTokener(raw ?: "null").nextValue() as? String) ?: (raw ?: "")
            } catch (e: Exception) {
                raw ?: ""
            }
            onResult(text)
        }
    }

    /** Открыть окно сайта (Bestellungen / Lieferscheine) для автоматики: в фоновой вкладке или, если она не готова, на видимой. */
    fun openMenuAuto(de: String, ru: String) {
        main.post {
            runJsAuto("window.__cgOpenMenu ? window.__cgOpenMenu(" + JSONObject.quote(de) + "," + JSONObject.quote(ru) + ") : 'nohook'") { r ->
                if (r == "nohook") menuToast("Сайт ещё не загрузился. Подождите и повторите.")
            }
        }
    }

    fun runJs(js: String, onResult: (String) -> Unit) {
        val w = web
        if (w == null) { onResult("Сайт ещё не открыт."); return }
        w.evaluateJavascript(js) { raw ->
            val text = try {
                (JSONTokener(raw ?: "null").nextValue() as? String) ?: (raw ?: "")
            } catch (e: Exception) {
                raw ?: ""
            }
            onResult(text)
        }
    }

    fun probe(ctx: Context, cb: (String) -> Unit) = runJs(asset(ctx.applicationContext, "probe.js"), cb)
    fun pageText(cb: (String) -> Unit) = runJs("document.body.innerText.slice(0, 20000)", cb)
    fun click(ctx: Context, text: String, cb: (String) -> Unit) =
        runJs(asset(ctx.applicationContext, "click.js").replace("__T__", JSONObject.quote(text)), cb)

    // ---------------- запросы к API сайта (через страницу, с её сессией) ----------------

    private val pending = HashMap<Int, (Int, String) -> Unit>()
    private var nextId = 1

    suspend fun api(method: String, path: String, body: String?): Pair<Int, String> {
        val w = web ?: return -1 to "hook"
        return withContext(Dispatchers.Main) {
            // страница могла «заснуть» (экран сайта закрыт): будим перед каждым запросом
            w.onResume()
            w.resumeTimers()
            val id = nextId++
            val r = withTimeoutOrNull(30000L) {
                suspendCancellableCoroutine<Pair<Int, String>> { cont ->
                    pending[id] = { st, txt -> if (cont.isActive) cont.resume(st to txt) }
                    cont.invokeOnCancellation { pending.remove(id) }
                    val js = "(window.__wmsCall ? window.__wmsCall(" + id + "," + JSONObject.quote(method) + "," +
                        JSONObject.quote(path) + "," + (if (body == null) "null" else JSONObject.quote(body)) + ")" +
                        " : (window.WmsBridge && window.WmsBridge.result(" + id + ",-1,'hook')))"
                    w.evaluateJavascript(js, null)
                }
            }
            pending.remove(id)
            r ?: (-2 to "")
        }
    }

    // ---------------- перевод ----------------

    private val trLock = Any()

    private fun translate(json: String) {
        val app = appCtx ?: return
        main.post { trBusy++ }
        thread {
            try {
                val arr = JSONArray(json)
                val lines = (0 until arr.length()).map { arr.getString(it) }
                // пакеты переводятся строго по очереди: общая память переводов не портится
                val res = synchronized(trLock) { CoglasTr.translate(app, lines) }
                main.post { trNote = "" }
                if (res.isNotEmpty()) {
                    val js = "window.__cgApply && window.__cgApply(" + JSONObject.quote(JSONObject(res).toString()) + ")"
                    main.post { web?.evaluateJavascript(js, null) }
                }
            } catch (e: Throwable) {
                val m = e.message ?: "Ошибка перевода"
                main.post { trNote = m }
            } finally {
                main.post { if (trBusy > 0) trBusy-- }
            }
        }
    }
}

/** Перевод Coglas на русский: готовый словарь немецких слов + ИИ для остального; всё, что ИИ перевёл, запоминается на телефоне. */
object CoglasTr {
    private fun sp(ctx: Context) = ctx.applicationContext.getSharedPreferences("coglas_tr", Context.MODE_PRIVATE)

    // по умолчанию сайт на немецком и в мобильном виде
    private fun defaults(ctx: Context): android.content.SharedPreferences {
        val p = sp(ctx)
        // один раз после обновления: сбрасываем прежний выбор языка и вида, дальше действует выбор человека
        // ещё один сброс: по умолчанию сайт «как есть» (без перевода, мобильный вид, без компактных карточек)
        if (!p.getBoolean("def_asis", false)) p.edit().remove("on").remove("desktop").remove("listview").putBoolean("def_asis", true).apply()
        if (!p.getBoolean("def_de_mobile", false)) p.edit().remove("on").remove("desktop").putBoolean("def_de_mobile", true).apply()
        return p
    }
    fun enabled(ctx: Context): Boolean = defaults(ctx).getBoolean("on", false)
    fun setEnabled(ctx: Context, on: Boolean) { sp(ctx).edit().putBoolean("on", on).apply() }
    fun desktop(ctx: Context): Boolean = defaults(ctx).getBoolean("desktop", false)
    fun setDesktop(ctx: Context, on: Boolean) { sp(ctx).edit().putBoolean("desktop", on).apply() }
    fun dark(ctx: Context): Boolean = sp(ctx).getBoolean("dark", false)
    fun setDark(ctx: Context, on: Boolean) { sp(ctx).edit().putBoolean("dark", on).apply() }
    fun listView(ctx: Context): Int = defaults(ctx).getInt("listview", 0)
    fun searchTop(ctx: Context): Boolean = sp(ctx).getBoolean("search_top", false)
    fun setSearchTop(ctx: Context, on: Boolean) { sp(ctx).edit().putBoolean("search_top", on).apply() }
    fun noticeStyle(ctx: Context): Int = sp(ctx).getInt("nstyle", 1)
    fun setNoticeStyle(ctx: Context, v: Int) { sp(ctx).edit().putInt("nstyle", v).apply() }
    fun notices(ctx: Context): Boolean = sp(ctx).getBoolean("notices", true)
    fun setNotices(ctx: Context, on: Boolean) { sp(ctx).edit().putBoolean("notices", on).apply() }
    fun setListView(ctx: Context, v: Int) { sp(ctx).edit().putInt("listview", v).apply() }
    fun scan(ctx: Context): Boolean = sp(ctx).getBoolean("scan", true)
    fun setScan(ctx: Context, on: Boolean) { sp(ctx).edit().putBoolean("scan", on).apply() }
    fun fabs(ctx: Context): Boolean = sp(ctx).getBoolean("fabs", true)
    fun setFabs(ctx: Context, on: Boolean) { sp(ctx).edit().putBoolean("fabs", on).apply() }
    fun gtin(ctx: Context): Boolean = sp(ctx).getBoolean("gtin", true)
    fun setGtin(ctx: Context, on: Boolean) { sp(ctx).edit().putBoolean("gtin", on).apply() }
    /** Масштаб сайта, на котором человек оставил окно (отдельно для вида ПК и мобильного). */
    fun zoom(ctx: Context, desktop: Boolean): Float = sp(ctx).getFloat(if (desktop) "zoom_d" else "zoom_m", 0f)
    fun setZoom(ctx: Context, desktop: Boolean, v: Float) { sp(ctx).edit().putFloat(if (desktop) "zoom_d" else "zoom_m", v).apply() }
    fun cacheSize(ctx: Context): Int = cache(ctx).length()
    fun clearCache(ctx: Context) { sp(ctx).edit().remove("cache").apply() }

    private fun cache(ctx: Context): JSONObject =
        try { JSONObject(sp(ctx).getString("cache", "{}") ?: "{}") } catch (e: Exception) { JSONObject() }

    fun dictJson(ctx: Context): String {
        val o = JSONObject()
        for ((k, v) in DICT) o.put(k, v)
        val c = cache(ctx)
        for (k in c.keys()) o.put(k, c.optString(k, ""))
        return o.toString()
    }

    /** Блокирующий вызов (не в главном потоке): возвращает {немецкий текст -> русский}. */
    fun translate(ctx: Context, lines: List<String>): Map<String, String> {
        val c = cache(ctx)
        val out = LinkedHashMap<String, String>()
        val need = ArrayList<String>()
        for (l in lines.distinct()) {
            val k = l.lowercase(Locale.ROOT)
            val d = DICT[k] ?: c.optString(k, "")
            if (d.isNotEmpty()) out[l] = d else need.add(l)
        }
        if (need.isEmpty()) return out
        if (!AiCfg.ready(ctx)) throw RuntimeException("ИИ не настроен: перевод только по словарю")
        for (chunk in need.chunked(40)) {
            val ru = askAi(ctx, chunk)
            for (i in chunk.indices) {
                val t = ru.getOrNull(i)?.trim().orEmpty()
                if (t.isNotEmpty()) {
                    out[chunk[i]] = t
                    c.put(chunk[i].lowercase(Locale.ROOT), t)
                }
            }
        }
        // память переводов ограничена, чтобы не раздувалась
        if (c.length() > 3000) {
            val keys = ArrayList<String>()
            for (k in c.keys()) keys.add(k)
            for (k in keys.take(c.length() - 3000)) c.remove(k)
        }
        sp(ctx).edit().putString("cache", c.toString()).apply()
        return out
    }

    private fun askAi(ctx: Context, lines: List<String>): List<String> {
        val params = JSONObject().put("lines", JSONArray(lines))
        val answer = Ai.task(ctx, "translate_ru", params, null, true) { prompt(lines) }
        val s = answer.trim()
        val a = s.indexOf('{')
        val b = s.lastIndexOf('}')
        if (a < 0 || b <= a) throw RuntimeException("ИИ вернул не JSON")
        val arr = JSONObject(s.substring(a, b + 1)).getJSONArray("items")
        if (arr.length() != lines.size) throw RuntimeException("ИИ вернул ${arr.length()} строк вместо ${lines.size}")
        return (0 until arr.length()).map { arr.optString(it, "") }
    }

    private fun prompt(lines: List<String>): String {
        val numbered = lines.mapIndexed { i, l -> "${i + 1}. $l" }.joinToString("\n")
        return "You translate UI texts of a German warehouse-management web app (Coglas WMS) into Russian. " +
            "The lines are buttons, menu items, column headers, field labels, statuses and messages.\n" +
            "Rules: short, natural wording as in a Russian business app; keep brand names, product names, article numbers, " +
            "codes and abbreviations such as EAN, MHD, LE, GTIN unchanged; keep the capitalization style of the original; " +
            "no explanations.\n" +
            "Answer with JSON only (no markdown): {\"items\":[\"...\"]} with exactly ${lines.size} strings in the same order.\n" +
            "Lines:\n" + numbered
    }

    /** Ключи — строчными буквами. */
    private val DICT: Map<String, String> = mapOf(
        "lager" to "Склад", "bestellungen" to "Заказы", "bestellung" to "Заказ", "auftrag" to "Заказ", "aufträge" to "Заказы",
        "wareneingang" to "Приход товара", "warenausgang" to "Отгрузка", "umlagerung" to "Перемещение",
        "inventur" to "Инвентаризация", "kommissionierung" to "Комплектация", "versand" to "Отправка",
        "artikel" to "Артикул", "artikelnummer" to "Номер артикула", "artikelnr." to "Номер артикула", "bezeichnung" to "Наименование",
        "beschreibung" to "Описание", "menge" to "Количество", "anzahl" to "Количество", "einheit" to "Единица",
        "lagerplatz" to "Место хранения", "lagerplätze" to "Места хранения", "lagerbestand" to "Остаток на складе", "bestand" to "Остаток",
        "palette" to "Паллета", "paletten" to "Паллеты", "karton" to "Коробка", "lieferant" to "Поставщик", "lieferanten" to "Поставщики",
        "lieferschein" to "Накладная", "lieferung" to "Поставка", "kunde" to "Клиент", "kunden" to "Клиенты",
        "position" to "Позиция", "positionen" to "Позиции", "charge" to "Партия (Charge)", "mhd" to "Срок годности (MHD)",
        "mindesthaltbarkeitsdatum" to "Срок годности", "status" to "Статус", "datum" to "Дата", "uhrzeit" to "Время",
        "nummer" to "Номер", "name" to "Название", "typ" to "Тип", "art" to "Вид", "kategorie" to "Категория",
        "bemerkung" to "Примечание", "bemerkungen" to "Примечания", "notiz" to "Заметка",
        "suchen" to "Поиск", "suche" to "Поиск", "such..." to "Поиск...", "filter" to "Фильтр", "filtern" to "Фильтр", "alle" to "Все",
        "speichern" to "Сохранить", "abbrechen" to "Отмена", "zurück" to "Назад", "weiter" to "Далее", "fertig" to "Готово",
        "bestätigen" to "Подтвердить", "übernehmen" to "Применить", "schließen" to "Закрыть", "löschen" to "Удалить",
        "bearbeiten" to "Изменить", "hinzufügen" to "Добавить", "neu" to "Новый", "öffnen" to "Открыть", "drucken" to "Печать",
        "aktualisieren" to "Обновить", "senden" to "Отправить", "absenden" to "Отправить", "zurücksetzen" to "Сбросить",
        "ja" to "Да", "nein" to "Нет", "ok" to "ОК", "scannen" to "Сканировать", "scan" to "Скан", "barcode" to "Штрихкод",
        "anmelden" to "Войти", "abmelden" to "Выйти", "login" to "Вход", "logout" to "Выход",
        "benutzername" to "Имя пользователя", "benutzer" to "Пользователь", "passwort" to "Пароль", "kennwort" to "Пароль",
        "einstellungen" to "Настройки", "übersicht" to "Обзор", "startseite" to "Главная", "hilfe" to "Помощь", "profil" to "Профиль",
        "menü" to "Меню", "start" to "Старт", "ende" to "Конец", "seite" to "Страница", "von" to "из", "bis" to "до",
        "heute" to "Сегодня", "gestern" to "Вчера", "morgen" to "Завтра", "woche" to "Неделя", "monat" to "Месяц",
        "fehler" to "Ошибка", "warnung" to "Предупреждение", "hinweis" to "Примечание", "erfolgreich" to "Успешно",
        "laden..." to "Загрузка...", "laden" to "Загрузка", "bitte warten" to "Пожалуйста, подождите",
        "keine daten" to "Нет данных", "keine ergebnisse" to "Нет результатов", "keine einträge" to "Нет записей",
        "in bearbeitung" to "В работе", "erstellt" to "Создан", "erledigt" to "Выполнено", "abgeschlossen" to "Завершено",
        "offen" to "Открыт", "geschlossen" to "Закрыт", "aktiv" to "Активен", "inaktiv" to "Неактивен", "gesperrt" to "Заблокирован",
        "geplant" to "Запланировано", "geplantes wareneingangsdatum" to "Плановая дата прихода",
        "infoscan" to "Инфоскан", "lagerort" to "Место", "gewicht" to "Вес", "volumen" to "Объём", "preis" to "Цена",
        "mehr" to "Ещё", "weniger" to "Меньше", "details" to "Детали", "detail" to "Детали", "verlauf" to "История", "historie" to "История"
    )
}


// ======================= страницы сайта: что уже есть в App, что ещё нужно сделать =======================

class CgPage(
    val key: String,
    var title: String = "",
    var url: String = "",
    var visits: Int = 0,
    var last: Long = 0L,
    var headings: List<String> = emptyList(),
    var buttons: List<String> = emptyList(),
    var menu: List<String> = emptyList(),
    var fields: List<String> = emptyList(),
    var inputs: Int = 0,
    var tables: Int = 0,
    var apis: List<String> = emptyList()
) {
    /** Какая часть этой страницы уже сделана в App родным экраном ("" — нет). */
    fun inApp(): String = when {
        apis.any { it.contains("GoodsInOrder.Forms.GoodsInOrder") } -> "Заказы на приход"
        apis.any { it.contains("InfoScan", ignoreCase = true) } -> "Infoscan"
        else -> ""
    }
}

/** Журнал страниц сайта, по которым ходили в окне «Сайт»: заголовки, кнопки, поля и запросы API. Хранится на телефоне. */
object CoglasPages {
    private val map = LinkedHashMap<String, CgPage>()
    private var ctx: Context? = null
    private val main = Handler(Looper.getMainLooper())
    @Volatile private var current = ""
    var version by mutableIntStateOf(0)

    private val saver = Runnable { save() }

    private fun sp() = ctx?.getSharedPreferences("coglas_pages", Context.MODE_PRIVATE)

    @Synchronized
    fun init(c: Context) {
        if (ctx != null) return
        ctx = c.applicationContext
        try {
            val arr = JSONArray(sp()?.getString("pages", "[]") ?: "[]")
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                fun strs(k: String): List<String> {
                    val a = o.optJSONArray(k) ?: return emptyList()
                    return (0 until a.length()).map { a.optString(it) }
                }
                if (!o.getString("key").startsWith("form:")) continue // старые записи по адресу (он у сайта один) не нужны
                val p = CgPage(
                    o.getString("key"), o.optString("title"), o.optString("url"), o.optInt("visits"), o.optLong("last"),
                    strs("headings"), strs("buttons"), strs("menu"), strs("fields"), o.optInt("inputs"), o.optInt("tables"), strs("apis")
                )
                map[p.key] = p
            }
        } catch (e: Exception) {
        }
        main.postDelayed({ exportFile() }, 3000L)
    }

    @Synchronized
    private fun save() {
        try {
            val arr = JSONArray()
            for (p in map.values) {
                arr.put(
                    JSONObject().put("key", p.key).put("title", p.title).put("url", p.url).put("visits", p.visits).put("last", p.last)
                        .put("headings", JSONArray(p.headings)).put("buttons", JSONArray(p.buttons)).put("menu", JSONArray(p.menu))
                        .put("fields", JSONArray(p.fields)).put("inputs", p.inputs).put("tables", p.tables).put("apis", JSONArray(p.apis))
                )
            }
            sp()?.edit()?.putString("pages", arr.toString())?.apply()
        } catch (e: Exception) {
        }
        exportFile()
    }

    /**
     * Весь отчёт по страницам сайта сам обновляется одним файлом «Загрузки/coglas_report.txt» на телефоне
     * (после каждого нового окна/запроса, с паузой ~1,5 с). Его можно прикрепить из памяти телефона.
     */
    fun exportFile(done: ((Boolean) -> Unit)? = null) {
        val c = ctx ?: run { done?.invoke(false); return }
        if (map.isEmpty()) { done?.invoke(false); return }
        val text = report()
        thread {
            var ok = false
            try {
                val name = "coglas_report.txt"
                if (android.os.Build.VERSION.SDK_INT >= 29) {
                    val cr = c.contentResolver
                    val rel = android.os.Environment.DIRECTORY_DOWNLOADS + "/"
                    val coll = android.provider.MediaStore.Downloads.EXTERNAL_CONTENT_URI
                    var uri: android.net.Uri? = null
                    cr.query(
                        coll, arrayOf(android.provider.MediaStore.MediaColumns._ID),
                        android.provider.MediaStore.MediaColumns.DISPLAY_NAME + "=? AND " +
                            android.provider.MediaStore.MediaColumns.RELATIVE_PATH + "=?",
                        arrayOf(name, rel), null
                    )?.use { if (it.moveToFirst()) uri = android.content.ContentUris.withAppendedId(coll, it.getLong(0)) }
                    if (uri == null) {
                        val v = android.content.ContentValues()
                        v.put(android.provider.MediaStore.MediaColumns.DISPLAY_NAME, name)
                        v.put(android.provider.MediaStore.MediaColumns.MIME_TYPE, "text/plain")
                        v.put(android.provider.MediaStore.MediaColumns.RELATIVE_PATH, rel)
                        uri = cr.insert(coll, v)
                    }
                    uri?.let { u -> cr.openOutputStream(u, "wt")?.use { o -> o.write(text.toByteArray(Charsets.UTF_8)); ok = true } }
                } else {
                    val d = c.getExternalFilesDir(null)
                    if (d != null) { java.io.File(d, name).writeText(text, Charsets.UTF_8); ok = true }
                }
            } catch (e: Exception) {
            }
            if (done != null) main.post { done(ok) }
        }
    }

    private fun changed() {
        main.removeCallbacks(saver)
        main.postDelayed(saver, 1500L)
        main.post { version++ }
    }

    private fun page(key: String): CgPage = synchronized(this) {
        map.getOrPut(key) {
            if (map.size >= 150) map.keys.firstOrNull()?.let { map.remove(it) }
            CgPage(key)
        }
    }

    /** Форма сайта из запроса: formKey=... или начало actionKey до ".LayoutItems". */
    private fun formOf(line: String): String? {
        Regex("formKey=([A-Za-z0-9_.]+)").find(line)?.let { return it.groupValues[1] }
        val a = Regex("actionKey=([A-Za-z0-9_.]+)").find(line)?.groupValues?.get(1) ?: return null
        val i = a.indexOf(".LayoutItems")
        return if (i > 0) a.substring(0, i) else null
    }

    /** Запросы сайта: адрес в браузере всегда "#", поэтому страницы различаем по форме (formKey) в запросах API. */
    @Synchronized
    fun noteLog(line: String) {
        if (!Session.isAdmin) return
        val form = formOf(line)
        if (form != null && "form:$form" != current) {
            current = "form:$form"
            val p = page(current)
            p.visits++
            p.last = System.currentTimeMillis()
            if (p.title.isBlank()) p.title = form.substringAfterLast('.')
            main.post { onNewForm?.invoke() }
        }
        val key = current
        if (key.isEmpty()) return
        val api = Regex("actionKey=([A-Za-z0-9_.]+)").find(line)?.groupValues?.get(1)
            ?: Regex("^\\S+ (?:GET|POST|PUT|DELETE|PATCH) \\d+ (\\S+)").find(line)?.groupValues?.get(1)
                ?.substringBefore('?')?.takeIf { it.contains("/api/", ignoreCase = true) }
            ?: return
        val p = page(key)
        if (api in p.apis || p.apis.size >= 40) return
        p.apis = p.apis + api
        changed()
    }

    var onNewForm: (() -> Unit)? = null

    /** Ответ pageinfo.js: данные открытой страницы записываются на последнюю открытую форму. */
    @Synchronized
    fun update(json: String) {
        try {
            val o = JSONObject(json)
            val key = current
            if (!key.startsWith("form:")) return
            val p = page(key)
            fun strs(k: String): List<String> {
                val a = o.optJSONArray(k) ?: return emptyList()
                return (0 until a.length()).map { a.optString(it) }
            }
            val h = strs("headings")
            // снимок стартовой страницы («Добро пожаловать») не относится к другим окнам: не затираем ими данные
            if (h.any { it.startsWith("Добро пожаловать") } && !key.endsWith("Administration.Forms.About")) return
            // пустой снимок (страница ещё не нарисована) не стирает уже собранные кнопки и поля
            if (strs("buttons").isEmpty() && strs("fields").isEmpty() && (p.buttons.isNotEmpty() || p.fields.isNotEmpty())) return
            p.url = o.optString("url").take(300)
            val t = h.firstOrNull() ?: o.optString("title")
            if (t.isNotBlank()) p.title = t.take(80)
            p.headings = h; p.buttons = strs("buttons"); p.menu = strs("menu"); p.fields = strs("fields")
            p.inputs = o.optInt("inputs"); p.tables = o.optInt("tables")
            p.last = System.currentTimeMillis()
            changed()
        } catch (e: Exception) {
        }
    }

    /** Страницы: сначала те, которых ещё нет в App, потом по числу заходов. */
    @Synchronized
    fun list(): List<CgPage> = map.values.sortedWith(compareBy<CgPage> { it.inApp().isNotEmpty() }.thenByDescending { it.visits })

    @Synchronized
    fun clear() { map.clear(); current = ""; changed() }

    /** Для сканера меню: последняя открытая форма сайта и её запросы API. */
    @Synchronized
    fun currentKey(): String = current

    @Synchronized
    fun apisOf(key: String): List<String> = map[key]?.apis ?: emptyList()

    @Synchronized
    fun report(): String {
        val all = list()
        val todo = all.count { it.inApp().isEmpty() }
        val sb = StringBuilder()
        sb.append("Страницы сайта Coglas для App\n")
        sb.append("Всего: ${all.size} · уже в App: ${all.size - todo} · нужно сделать: $todo\n")
        for (p in all) {
            sb.append("\n== ").append(p.title.ifEmpty { "(без названия)" }).append("\n")
            sb.append("путь: ").append(p.key).append(" · заходов: ").append(p.visits).append("\n")
            val a = p.inApp()
            sb.append("в App: ").append(if (a.isEmpty()) "НЕТ" else "есть ($a)").append("\n")
            if (p.menu.isNotEmpty()) sb.append("меню: ").append(p.menu.joinToString(" | ")).append("\n")
            if (p.headings.isNotEmpty()) sb.append("заголовки: ").append(p.headings.joinToString(" | ")).append("\n")
            if (p.buttons.isNotEmpty()) sb.append("кнопки: ").append(p.buttons.joinToString(" | ")).append("\n")
            if (p.fields.isNotEmpty()) sb.append("поля: ").append(p.fields.joinToString(" | ")).append("\n")
            if (p.inputs > 0 || p.tables > 0) sb.append("полей ввода: ${p.inputs} · таблиц: ${p.tables}\n")
            if (p.apis.isNotEmpty()) sb.append("запросы API:\n").append(p.apis.joinToString("\n") { "  $it" }).append("\n")
        }
        return sb.toString()
    }
}

// ======================= данные Coglas (API сайта) =======================

data class CgOrder(val id: Long, val number: String, val supplier: String, val planned: String, val status: String, val positions: Int)
data class CgOrdersPage(val items: List<CgOrder>, val total: Int)
data class CgPos(
    val number: Int, val title: String, val details: String, val done: Boolean,
    /** для «Приема товаров»: артикул, название, штрихкод (GTIN), плановое количество и единица */
    val article: String = "", val name: String = "", val gtin: String = "", val qty: Double = 0.0, val unit: String = ""
)
data class CgOrderDetail(
    val id: Long, val number: String, val header: List<Pair<String, String>>, val total: Int, val shown: Int,
    val done: Int, val proc: Int, val created: Int, val positions: List<CgPos>
)
data class CgCard(val title: String, val lines: List<String>)
data class CgArticle(val number: String, val name: String, val gtin: String)
data class CgScan(val entities: List<CgCard>, val contents: List<CgCard>, val contentTotal: Int)

/** Товар на палете / в коробке: артикул, название, штрих-код (GTIN/EAN), количество, срок годности дд.мм.гггг ("" — нет), партия. */
data class PalletLine(
    val article: String, val name: String, val gtin: String, val qty: Double,
    val unit: String, val expiry: String, val batch: String
) {
    /** Что считается «одной и той же строкой»: артикул + срок + партия. */
    val key: String get() = (article.trim() + "|" + expiry.trim() + "|" + batch.trim()).lowercase()
}

/** Палета / коробка с сайта: дата прихода на склад (если есть) и товары на ней. */
data class PalletInfo(val code: String, val arrival: Long?, val lines: List<PalletLine>)

object CoglasData {

    private fun apiError(status: Int, text: String): CgError = when (status) {
        -2 -> CgError("Нет ответа за 30 секунд. Проверьте интернет.")
        -1 -> CgError("Сайт Coglas ещё не готов. Откройте вкладку «Сайт», войдите и подождите несколько секунд.", true)
        0 -> CgError("Ошибка сети.")
        401, 403 -> CgError("Нет доступа ($status). Откройте вкладку «Сайт» и войдите в Coglas.", true)
        else -> CgError("Ошибка $status: " + text.take(300))
    }

    /** retry = true только для чтения (поиск списков): при обрыве сети запрос повторяется до 3 раз. Запись не повторяем: риск дубля. */
    suspend fun call(path: String, body: String, retry: Boolean = false): String {
        var last: CgError? = null
        for (attempt in 0..2) {
            val (st, txt) = CoglasWeb.api(
                "PUT", "/server/api/Process/executeAction?actionKey=$path", body
            )
            if (st == 200) {
                CoglasWeb.lastRaw = txt
                return txt
            }
            last = apiError(st, txt)
            val transient = st == 0 || st == -2 || st in 502..504
            if (!retry || !transient || attempt == 2) throw last
            kotlinx.coroutines.delay(1000L * (attempt + 1))
        }
        throw last ?: CgError("Ошибка сети.")
    }

    private inline fun <T> parsing(block: () -> T): T =
        try { block() } catch (e: CgError) { throw e } catch (e: Exception) {
            throw CgError("Не удалось разобрать ответ: " + (e.message ?: ""))
        }

    private fun fmtDate(s: String, withTime: Boolean = false): String {
        if (s.isEmpty()) return ""
        return try {
            val clean = s.replace(Regex("\\.\\d+Z$"), "Z")
            val inp = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }
            val d = inp.parse(clean)!!
            SimpleDateFormat(if (withTime) "dd.MM.yyyy HH:mm" else "dd.MM.yyyy", Locale.GERMANY)
                .apply { timeZone = TimeZone.getTimeZone("Europe/Berlin") }.format(d)
        } catch (e: Exception) {
            s
        }
    }

    private fun num(d: Double): String = if (d == Math.floor(d)) d.toLong().toString() else d.toString()

    private fun statusKey(calc: JSONObject?): String {
        val k = when (val raw = calc?.opt("Status")) {
            is JSONObject -> raw.str("Key")
            is String -> raw
            else -> ""
        }
        return k.substringAfterLast('.')
    }

    fun statusRu(k: String): String = when (k) {
        "Process" -> "в работе"
        "Created" -> "создан"
        "Done" -> "готово"
        "AuditRequired" -> "нужна проверка"
        "ReportedToErp" -> "передан в ERP"
        "Deactivated" -> "деактивирован"
        else -> k
    }

    private fun unitName(qu: JSONObject?): String {
        if (qu == null) return ""
        for (k in listOf("Shortcut", "ShortName", "Symbol", "Abbreviation", "Description", "Name")) {
            val v = qu.str(k)
            if (v.isNotEmpty()) return v
        }
        return ""
    }

    // ---------------- Заказы ----------------

    suspend fun orders(): CgOrdersPage = ordersPage(0, 30)

    /** Открытые заказы (в работе / созданные) страницей: skip — сколько пропустить, top — сколько взять. */
    private suspend fun ordersPage(skip: Int, top: Int): CgOrdersPage {
        val body = "{\"SearchRequest\":{\"SortConfigurationKey\":\"GoodsInOrder.SortConfigurations.Status\"," +
            "\"PropertyFilters\":[{\"Operator\":\"In\",\"Values\":[\"GoodsInOrder.Status.GoodsInOrder.Process\"," +
            "\"GoodsInOrder.Status.GoodsInOrder.Created\"],\"Key\":\"GoodsInOrder.EnumFilters.GoodsInOrder.Calculated.Status\"," +
            "\"PropertyPath\":\"Calculated.Status.Key\",\"OrPropertyPaths\":null,\"NoDbFilter\":false}]," +
            "\"InvertSorting\":false,\"CancelSearchRequestIfAbortedByClient\":true,\"Skip\":" + skip + ",\"Top\":" + top + "}," +
            "\"IncludeDeactivated\":true}"
        val txt = call("GoodsInOrder.Forms.GoodsInOrderList.LayoutItems.GoodsInOrderList.Actions.Search", body)
        return parsing {
            val pr = JSONObject(txt).optJSONObject("PageResult")
            val items = pr?.optJSONArray("Items")
            val total = pr?.optInt("Total") ?: 0
            val list = ArrayList<CgOrder>()
            if (items != null) {
                for (i in 0 until items.length()) {
                    val o = items.getJSONObject(i)
                    val calc = o.optJSONObject("Calculated")
                    val supplier = o.optJSONObject("Supplier")?.str("Name1") ?: ""
                    val pc = if (o.has("PositionCount")) o.optInt("PositionCount", -1) else (calc?.optInt("PositionCount", -1) ?: -1)
                    list.add(
                        CgOrder(
                            o.optLong("Id"), o.str("Number"), supplier, fmtDate(o.str("PlannedGoodsInDate")),
                            statusRu(statusKey(calc)), pc
                        )
                    )
                }
            }
            CgOrdersPage(list, total)
        }
    }

    /**
     * Поиск открытого заказа по номеру (EB1234567, можно только цифры или их конец). Фильтра по номеру у сайта нет в приложении,
     * поэтому открытые заказы читаются страницами по 100 (не больше 600) и отбираются здесь.
     */
    suspend fun findOrders(query: String): List<CgOrder> {
        val q = query.trim().lowercase()
        if (q.isEmpty()) return emptyList()
        val digits = q.filter { it.isDigit() }
        val out = ArrayList<CgOrder>()
        var skip = 0
        var total = Int.MAX_VALUE
        while (skip < total && skip < 600) {
            val pg = ordersPage(skip, 100)
            total = pg.total
            if (pg.items.isEmpty()) break
            skip += pg.items.size
            for (o in pg.items) {
                val n = o.number.trim().lowercase()
                val nd = n.filter { it.isDigit() }
                if (n == q || n.contains(q) || (digits.length >= 4 && nd.endsWith(digits))) out.add(o)
            }
        }
        return out
    }

    suspend fun order(id: Long, number: String): CgOrderDetail {
        val header = ArrayList<Pair<String, String>>()
        try {
            val txt = call(
                "GoodsInOrder.Forms.GoodsInOrder.LayoutItems.GoodsInOrderDetails.Actions.Read",
                JSONObject().put("Id", id).toString()
            )
            parsing {
                val r = JSONObject(txt).optJSONObject("Result")
                if (r != null) {
                    fun add(label: String, v: String) { if (v.isNotEmpty()) header.add(label to v) }
                    val sup = r.optJSONObject("Supplier")
                    val supName = listOf(sup?.str("Name1") ?: "", sup?.str("Name2") ?: "")
                        .filter { it.isNotEmpty() }.joinToString(" ")
                    val city = sup?.str("City") ?: ""
                    add("Поставщик", if (city.isNotEmpty()) "$supName ($city)" else supName)
                    add("Создан", fmtDate(r.str("CreationDate"), true))
                    add("План прихода", fmtDate(r.str("PlannedGoodsInDate")))
                    add("Статус", statusRu(statusKey(r.optJSONObject("Calculated"))))
                    add("Внешний номер", r.str("HostReferenceNumber2").ifEmpty { r.str("ExternalNumber") })
                    add("Категория", r.str("Category"))
                    add("Примечание", r.str("Remarks"))
                }
            }
        } catch (e: CgError) {
            if (e.needSite) throw e
            header.add("Шапка заказа" to (e.message ?: "ошибка"))
        }

        val positions = ArrayList<CgPos>()
        var done = 0
        var proc = 0
        var created = 0
        var total = 0
        var skip = 0
        while (true) {
            val body = JSONObject()
                .put(
                    "SearchRequest", JSONObject()
                        .put("SortConfigurationKey", "GoodsInOrder.SortConfigurations.Number")
                        .put("PropertyFilters", JSONArray())
                        .put("InvertSorting", false)
                        .put("CancelSearchRequestIfAbortedByClient", true)
                        .put("Skip", skip)
                        .put("Top", 100)
                )
                .put("ParentId", id)
                .put("AddOverdeliveryWarning", true)
                .put("AddSinglePartRequirements", true)
                .put("AddStockQualificationsRequiredFields", true)
                .toString()
            val txt = call("GoodsInOrder.Forms.GoodsInOrder.LayoutItems.Positions.Actions.Search", body)
            val got = parsing {
                val pr = JSONObject(txt).optJSONObject("PageResult")
                val items = pr?.optJSONArray("Items")
                total = pr?.optInt("Total") ?: 0
                if (items != null) {
                    for (i in 0 until items.length()) {
                        val p = items.getJSONObject(i)
                        val calc = p.optJSONObject("Calculated")
                        val art = calc?.optJSONObject("Article")
                        val title = listOf(art?.str("Number") ?: "", art?.str("Name") ?: "")
                            .filter { it.isNotEmpty() }.joinToString(" · ")
                        val key = statusKey(calc)
                        when (key) {
                            "Done" -> done++
                            "Process" -> proc++
                            "Created" -> created++
                        }
                        val parts = ArrayList<String>()
                        var planQty = 0.0
                        var planUnit = ""
                        if (!p.isNull("Quantity")) {
                            val unit = unitName(art?.optJSONObject("Calculated")?.optJSONObject("QuantityUnit"))
                            planQty = p.optDouble("Quantity")
                            planUnit = unit
                            parts.add((num(p.optDouble("Quantity")) + " " + unit).trim())
                        }
                        val gtin = art?.str("GTIN") ?: ""
                        if (gtin.isNotEmpty()) parts.add("EAN $gtin")
                        val mhd = fmtDate(p.str("ExpirationDate"))
                        if (mhd.isNotEmpty()) parts.add("MHD $mhd")
                        val sr = statusRu(key)
                        if (sr.isNotEmpty()) parts.add(sr)
                        positions.add(CgPos(p.optInt("Number"), title, parts.joinToString(" · "), key == "Done", art?.str("Number") ?: "", art?.str("Name") ?: "", gtin, planQty, planUnit))
                    }
                }
                items?.length() ?: 0
            }
            skip += got
            if (got <= 0 || skip >= total || skip >= 500) break
        }
        return CgOrderDetail(id, number, header, total, skip, done, proc, created, positions)
    }

    // ---------------- Поиск артикула (экран «Проблемные товары») ----------------

    /** Адреса поиска в списке артикулов сайта (Система → Артикул). Точный ключ пока не подтверждён: пробуем по очереди. */
    private val articleSearchKeys = listOf(
        "Article.Forms.ArticleList.LayoutItems.ArticleList.Actions.Search",
        "Articles.Forms.ArticleList.LayoutItems.ArticleList.Actions.Search",
        "Warehouse.Forms.ArticleList.LayoutItems.ArticleList.Actions.Search"
    )

    /** Ключ, который сработал, запоминается до закрытия приложения. */
    @Volatile private var articleKeyOk: String? = null

    private fun toArticle(a: JSONObject, code: String = ""): CgArticle {
        var gtin = a.str("GTIN")
        if (gtin.isEmpty() && code.length >= 8 && code.all { it.isDigit() }) gtin = code
        return CgArticle(a.str("Number"), a.str("Name"), gtin)
    }

    /** Ищет в сущности (или в её вложенных объектах) карточку артикула: объект с Number/Name и GTIN или типом …Article. */
    private fun findArticle(o: JSONObject, depth: Int = 0): JSONObject? {
        if (depth > 3) return null
        val type = o.str("EntityType")
        if ((type.endsWith("Article") || o.has("GTIN")) && (o.str("Number").isNotEmpty() || o.str("Name").isNotEmpty())) return o
        for (k in listOf("Article", "Calculated")) {
            o.optJSONObject(k)?.let { n -> findArticle(n, depth + 1)?.let { r -> return r } }
        }
        val ks = o.keys()
        while (ks.hasNext()) {
            val v = o.opt(ks.next())
            if (v is JSONObject) findArticle(v, depth + 1)?.let { r -> return r }
        }
        return null
    }

    /**
     * Товар по штрихкоду (GTIN/EAN): тот же запрос, что у формы «Информация о сканировании».
     * Если код не нашёлся как есть, пробуются варианты записи (без нулей слева, с нулями до 14 знаков). null — сайт ничего не нашёл.
     */
    suspend fun articleByBarcode(code: String): CgArticle? {
        val digits = code.isNotEmpty() && code.all { it.isDigit() }
        val variants = LinkedHashSet<String>()
        variants.add(code)
        if (digits) {
            val z = code.trimStart('0')
            if (z.isNotEmpty()) variants.add(z)
            if (code.length < 14) variants.add(code.padStart(14, '0'))
            if (code.length == 14 && code.startsWith("0")) variants.add(code.substring(1))
        }
        for (v in variants) {
            val body = JSONObject()
                .put("Barcode", v)
                .put("BarcodeConfigurationName", JSONObject.NULL)
                .put("IncludeAllBarcodeInfos", false)
                .toString()
            val txt = call("Warehouse.Forms.InfoScan.LayoutItems.InfoScan.Actions.GetEntitiesFromBarcode", body, retry = true)
            var found: CgArticle? = null
            parsing {
                val ents = JSONObject(txt).optJSONObject("Result")?.optJSONArray("Entities")
                if (ents != null) {
                    for (i in 0 until ents.length()) {
                        val art = findArticle(ents.getJSONObject(i))
                        if (art != null) {
                            found = toArticle(art, code)
                            break
                        }
                    }
                }
            }
            if (found != null) return found
        }
        return null
    }

    /**
     * Поиск по артикулу, части названия или штрихкоду в списке артикулов сайта (Система → Артикул).
     * Сервер текст фильтра может не принять, поэтому страницы читаются по 100 и отбираются здесь. Для штрихкода совпадение
     * ищется по всей записи артикула (поле GTIN может называться иначе) и поиск останавливается на первом найденном.
     */
    suspend fun articleSearch(text: String): List<CgArticle> {
        val words = text.lowercase().split(' ', '\t').filter { it.isNotBlank() }
        if (words.isEmpty()) return emptyList()
        val barcodeMode = text.trim().length >= 8 && text.trim().all { it.isDigit() }
        val keys = articleKeyOk?.let { listOf(it) } ?: articleSearchKeys
        var last: CgError? = null
        for (key in keys) {
            try {
                val out = ArrayList<CgArticle>()
                var skip = 0
                var total = Int.MAX_VALUE
                while (out.size < 30 && skip < total && skip < 2000) {
                    val sr = JSONObject()
                        .put("SortConfigurationKey", JSONObject.NULL)
                        .put("PropertyFilters", org.json.JSONArray())
                        .put("InvertSorting", false)
                        .put("CancelSearchRequestIfAbortedByClient", true)
                        .put("Skip", skip)
                        .put("Top", 100)
                    // имя поля полнотекстового фильтра на сайте неизвестно: лишние поля сервер игнорирует
                    for (k in listOf("FullTextFilter", "FullTextSearch", "FullText", "SearchText", "FilterText", "Filter", "Text")) sr.put(k, text)
                    val body = JSONObject().put("SearchRequest", sr).put("IncludeDeactivated", false).toString()
                    val txt = call(key, body, retry = true)
                    var got = 0
                    parsing {
                        val pr = JSONObject(txt).optJSONObject("PageResult")
                        total = pr?.optInt("Total") ?: 0
                        val items = pr?.optJSONArray("Items")
                        if (items != null) for (i in 0 until items.length()) {
                            val o = items.getJSONObject(i)
                            got++
                            val art = toArticle(o, if (barcodeMode) text.trim() else "")
                            val hay = if (barcodeMode) o.toString().lowercase()
                            else (art.number + " " + art.name + " " + art.gtin).lowercase()
                            if (words.all { hay.contains(it) }) {
                                // для штрихкода берём GTIN, который нашёлся в записи
                                out.add(if (barcodeMode && art.gtin.isEmpty()) art.copy(gtin = text.trim()) else art)
                            }
                        }
                    }
                    articleKeyOk = key
                    if (got <= 0) break
                    if (barcodeMode && out.isNotEmpty()) break
                    skip += got
                }
                return out
            } catch (e: CgError) {
                if (e.needSite) throw e
                last = e
            }
        }
        throw CgError("Поиск по артикулу на сайте не сработал (" + (last?.message ?: "нет ответа") + "). Штрихкод ищется как обычно.")
    }

    // ---------------- Список артикулов сайта целиком (приём по имени) ----------------

    private var articleCache: List<CgArticle> = emptyList()
    private var articleCacheAt = 0L
    private val articleMutex = Mutex()

    /** Забыть прочитанный список артикулов: следующий запрос прочитает его с сайта заново (повторная попытка поиска штрихкодов). */
    fun invalidateArticles() { articleCacheAt = 0L }

    /** GTIN записи списка артикулов: поле GTIN, а если оно называется иначе — любое поле gtin/ean/barcode с 8–14 цифрами. */
    private fun gtinOf(o: JSONObject): String {
        val direct = o.str("GTIN").trim()
        if (direct.isNotEmpty()) return direct
        val ks = o.keys()
        while (ks.hasNext()) {
            val k = ks.next()
            val kl = k.lowercase()
            if (kl.contains("gtin") || kl.contains("ean") || kl.contains("barcode")) {
                val v = o.opt(k)
                if (v is String) {
                    val d = v.trim()
                    if (d.length in 8..14 && d.all { it.isDigit() }) return d
                }
            }
        }
        return ""
    }

    /**
     * Артикулы сайта (Система → Артикул): номер, название, GTIN. Читаются страницами по 100 один раз и 15 минут лежат в памяти,
     * чтобы сверить все строки партии без сотен запросов. Читаются не больше 4000 записей.
     * Бросает CgError, если сайт не готов (needSite) или поиск не сработал.
     */
    suspend fun articleIndex(): List<CgArticle> = articleMutex.withLock {
        val now = System.currentTimeMillis()
        if (articleCache.isNotEmpty() && now - articleCacheAt < 15 * 60_000L) return@withLock articleCache
        val keys = articleKeyOk?.let { listOf(it) } ?: articleSearchKeys
        var last: CgError? = null
        for (key in keys) {
            try {
                val out = ArrayList<CgArticle>()
                var skip = 0
                var total = Int.MAX_VALUE
                while (skip < total && skip < 4000) {
                    val sr = JSONObject()
                        .put("SortConfigurationKey", JSONObject.NULL)
                        .put("PropertyFilters", org.json.JSONArray())
                        .put("InvertSorting", false)
                        .put("CancelSearchRequestIfAbortedByClient", true)
                        .put("Skip", skip)
                        .put("Top", 100)
                    val body = JSONObject().put("SearchRequest", sr).put("IncludeDeactivated", false).toString()
                    val txt = call(key, body, retry = true)
                    var got = 0
                    parsing {
                        val pr = JSONObject(txt).optJSONObject("PageResult")
                        total = pr?.optInt("Total") ?: 0
                        val items = pr?.optJSONArray("Items")
                        if (items != null) for (i in 0 until items.length()) {
                            val o = items.getJSONObject(i)
                            got++
                            out.add(CgArticle(o.str("Number"), o.str("Name"), gtinOf(o)))
                        }
                    }
                    articleKeyOk = key
                    if (got <= 0) break
                    skip += got
                }
                if (out.isNotEmpty()) {
                    articleCache = out
                    articleCacheAt = System.currentTimeMillis()
                }
                return@withLock out
            } catch (e: CgError) {
                if (e.needSite) throw e
                last = e
            }
        }
        throw CgError("Список артикулов на сайте не прочитался (" + (last?.message ?: "нет ответа") + ")")
    }

    // ---------------- Infoscan ----------------

    /** Палета / коробка по коду (InfoScan): только товары на ней. null — такого контейнера на сайте нет. Читается постранично по 50. */
    suspend fun pallet(code: String): PalletInfo? {
        val body = JSONObject()
            .put("Barcode", code)
            .put("BarcodeConfigurationName", JSONObject.NULL)
            .put("IncludeAllBarcodeInfos", false)
            .toString()
        val txt = call("Warehouse.Forms.InfoScan.LayoutItems.InfoScan.Actions.GetEntitiesFromBarcode", body, retry = true)
        var unitId = -1L
        var arrival: Long? = null
        parsing {
            val ents = JSONObject(txt).optJSONObject("Result")?.optJSONArray("Entities")
            if (ents != null) {
                for (i in 0 until ents.length()) {
                    val e = ents.getJSONObject(i)
                    if (e.str("EntityType").endsWith("StorageUnit") && !e.isNull("EquipmentTypeId")) {
                        unitId = e.optLong("Id")
                        arrival = isoMillis(e.optJSONObject("Calculated")?.str("GoodsInDate") ?: "")
                        break
                    }
                }
            }
        }
        if (unitId < 0) return null
        val byKey = LinkedHashMap<String, PalletLine>()
        var skip = 0
        var guard = 0
        while (guard++ < 40) {
            val reqBody = JSONObject()
                .put("ConsiderAllBlockingKindsForCalculatedQuantities", true)
                .put("Id", unitId)
                .put(
                    "SearchRequest", JSONObject()
                        .put("SortConfigurationKey", JSONObject.NULL)
                        .put("InvertSorting", false)
                        .put("CancelSearchRequestIfAbortedByClient", true)
                        .put("Skip", skip)
                        .put("Top", 50)
                ).toString()
            val page = call("Equipment.Forms.EquipmentDetails.LayoutItems.EquipmentContent.Actions.Search", reqBody, retry = true)
            var got = 0
            var total = 0
            parsing {
                val pr = JSONObject(page).optJSONObject("PageResult")
                total = pr?.optInt("Total") ?: 0
                val items = pr?.optJSONArray("Items")
                if (items != null) {
                    got = items.length()
                    for (i in 0 until items.length()) {
                        val l = palletLine(items.getJSONObject(i)) ?: continue
                        val old = byKey[l.key]
                        byKey[l.key] = if (old == null) l else old.copy(qty = old.qty + l.qty)
                    }
                }
            }
            skip += got
            if (got == 0 || skip >= total) break
        }
        return PalletInfo(code, arrival, byKey.values.toList())
    }

    private fun palletLine(q: JSONObject): PalletLine? {
        val art = q.optJSONObject("Calculated")?.optJSONObject("Article") ?: return null
        if (q.isNull("Quantity")) return null
        val qty = q.optDouble("Quantity")
        if (qty <= 0.0) return null
        val number = art.str("Number")
        val name = art.str("Name")
        if (number.isEmpty() && name.isEmpty()) return null
        return PalletLine(
            article = number, name = name.ifEmpty { number }, gtin = art.str("GTIN"), qty = qty,
            unit = unitName(art.optJSONObject("Calculated")?.optJSONObject("QuantityUnit")),
            expiry = fmtDate(q.str("ExpirationDate")), batch = q.str("Batch")
        )
    }

    private fun isoMillis(s: String): Long? {
        if (s.isEmpty()) return null
        return try {
            val clean = s.replace(Regex("\\.\\d+Z$"), "Z")
            SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }.parse(clean)?.time
        } catch (e: Exception) { null }
    }

    suspend fun infoscan(code: String): CgScan {
        val body = JSONObject()
            .put("Barcode", code)
            .put("BarcodeConfigurationName", JSONObject.NULL)
            .put("IncludeAllBarcodeInfos", false)
            .toString()
        val txt = call("Warehouse.Forms.InfoScan.LayoutItems.InfoScan.Actions.GetEntitiesFromBarcode", body)
        val cards = ArrayList<CgCard>()
        val unitIds = ArrayList<Long>()
        parsing {
            val ents = JSONObject(txt).optJSONObject("Result")?.optJSONArray("Entities")
            if (ents != null) {
                for (i in 0 until ents.length()) {
                    val e = ents.getJSONObject(i)
                    cards.add(describe(e))
                    if (e.str("EntityType").endsWith("StorageUnit") && !e.isNull("EquipmentTypeId")) unitIds.add(e.optLong("Id"))
                }
            }
        }
        val contents = ArrayList<CgCard>()
        var contentTotal = 0
        for (uid in unitIds) {
            val (list, total) = content(uid)
            contents.addAll(list)
            contentTotal += total
        }
        return CgScan(cards, contents, contentTotal)
    }

    private fun describe(e: JSONObject): CgCard {
        val type = e.str("EntityType").substringAfterLast('.')
        val calc = e.optJSONObject("Calculated")
        val bc = e.str("Barcode")
        val title = if (bc.isNotEmpty()) "$type  $bc" else type
        val lines = ArrayList<String>()
        val nm = listOf(e.str("Number"), e.str("Name"), e.str("Description")).filter { it.isNotEmpty() }.joinToString(" · ")
        if (nm.isNotEmpty()) lines.add(nm)
        val et = calc?.optJSONObject("EquipmentType")
        if (et != null) {
            val t = et.str("Description").ifEmpty { et.str("Name") }
            if (t.isNotEmpty()) lines.add("Тип: $t")
        }
        val parents = calc?.optJSONObject("Topology")?.optJSONArray("Parents")
        if (parents != null && parents.length() > 0) {
            val names = ArrayList<String>()
            for (i in 0 until parents.length()) {
                val n = parents.getJSONObject(i).str("Name")
                if (n.isNotEmpty()) names.add(n)
            }
            if (names.isNotEmpty()) lines.add("Место: " + names.joinToString(" > "))
        }
        val gi = fmtDate(calc?.str("GoodsInDate") ?: "", true)
        if (gi.isNotEmpty()) lines.add("Приход: $gi")
        return CgCard(title, lines)
    }

    private suspend fun content(unitId: Long): Pair<List<CgCard>, Int> {
        val body = JSONObject()
            .put("ConsiderAllBlockingKindsForCalculatedQuantities", true)
            .put("Id", unitId)
            .put(
                "SearchRequest", JSONObject()
                    .put("SortConfigurationKey", JSONObject.NULL)
                    .put("InvertSorting", false)
                    .put("CancelSearchRequestIfAbortedByClient", true)
                    .put("Skip", 0)
                    .put("Top", 50)
            ).toString()
        val txt = call("Equipment.Forms.EquipmentDetails.LayoutItems.EquipmentContent.Actions.Search", body)
        return parsing {
            val pr = JSONObject(txt).optJSONObject("PageResult")
            val items = pr?.optJSONArray("Items")
            val list = ArrayList<CgCard>()
            if (items != null) for (i in 0 until items.length()) list.add(quant(items.getJSONObject(i)))
            list to (pr?.optInt("Total") ?: 0)
        }
    }

    private fun quant(q: JSONObject): CgCard {
        val art = q.optJSONObject("Calculated")?.optJSONObject("Article")
        val lines = ArrayList<String>()
        val title: String
        if (art != null) {
            val t = listOf(art.str("Number"), art.str("Name")).filter { it.isNotEmpty() }.joinToString(" · ")
            title = t.ifEmpty { "артикул " + art.str("Id") }
            val desc = art.str("Description")
            if (desc.isNotEmpty()) lines.add(desc)
            val gtin = art.str("GTIN")
            if (gtin.isNotEmpty()) lines.add("EAN $gtin")
        } else {
            title = "(без артикула)"
        }
        val parts = ArrayList<String>()
        if (!q.isNull("Quantity")) {
            val unit = unitName(art?.optJSONObject("Calculated")?.optJSONObject("QuantityUnit"))
            parts.add((num(q.optDouble("Quantity")) + " " + unit).trim())
        }
        val mhd = fmtDate(q.str("ExpirationDate"))
        if (mhd.isNotEmpty()) parts.add("MHD $mhd")
        val batch = q.str("Batch")
        if (batch.isNotEmpty()) parts.add("Charge $batch")
        if (parts.isNotEmpty()) lines.add(parts.joinToString(" · "))
        return CgCard(title, lines)
    }
}
