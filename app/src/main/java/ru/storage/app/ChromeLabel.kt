package ru.storage.app

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Path
import android.graphics.Rect
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Browser
import android.provider.Settings
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.Toast

/**
 * «Etikett в Chrome»: открывает Chrome и по меню сайта (☰ → System → Artikel → Suche → товар) доходит до артикула.
 * «Artikeletikett drucken» человек нажимает сам. Служба действует только после нажатия кнопки в приложении,
 * только в Chrome на stroeh.coglas.com и не дольше 45 секунд.
 */
class ChromeLabelService : AccessibilityService() {
    private val handler = Handler(Looper.getMainLooper())
    private var pause = 0L
    private var menuTaps = 0

    private val tick = object : Runnable {
        override fun run() {
            val nr = ChromeLabel.target ?: return
            if (System.currentTimeMillis() > ChromeLabel.until) {
                finish("Не получилось открыть артикул $nr в Chrome")
                return
            }
            try { if (System.currentTimeMillis() >= pause) step(nr) } catch (e: Exception) { }
            if (ChromeLabel.target != null) handler.postDelayed(this, 700)
        }
    }

    fun begin() {
        pause = System.currentTimeMillis() + 2000
        menuTaps = 0
        handler.removeCallbacks(tick)
        handler.post(tick)
    }

    override fun onServiceConnected() { ChromeLabel.service = this }
    override fun onUnbind(intent: Intent?): Boolean { ChromeLabel.service = null; handler.removeCallbacks(tick); return false }
    override fun onAccessibilityEvent(event: AccessibilityEvent?) {}
    override fun onInterrupt() {}

    private fun finish(text: String) {
        ChromeLabel.target = null
        handler.removeCallbacks(tick)
        Toast.makeText(this, text, Toast.LENGTH_LONG).show()
    }

    private fun textOf(n: AccessibilityNodeInfo) = (n.text?.toString()?.takeIf { it.isNotBlank() } ?: n.contentDescription?.toString() ?: "").trim()
    private fun bounds(n: AccessibilityNodeInfo) = Rect().also { n.getBoundsInScreen(it) }

    private fun step(nr: String) {
        val root = rootInActiveWindow ?: return
        if (root.packageName?.toString() != ChromeLabel.CHROME) return
        val all = ArrayList<AccessibilityNodeInfo>()
        fun walk(n: AccessibilityNodeInfo?) {
            if (n == null || all.size > 3000) return
            all.add(n)
            for (i in 0 until n.childCount) walk(n.getChild(i))
        }
        walk(root)
        // только наш сайт: адрес в строке Chrome (при прокрутке строка может быть скрыта — тогда по странице)
        val url = all.firstOrNull { it.viewIdResourceName == "${ChromeLabel.CHROME}:id/url_bar" }?.text?.toString()
        if (url != null && !url.contains("stroeh.coglas.com")) return
        val web = all.firstOrNull { it.className?.toString() == "android.webkit.WebView" } ?: return
        if (all.any { it.isPassword }) { finish("Войдите в COGLAS в Chrome и нажмите кнопку ещё раз"); return }

        fun find(text: String) = all.firstOrNull { textOf(it).equals(text, true) && it.isVisibleToUser }
        fun has(part: String) = all.any { textOf(it).contains(part, true) }

        if (has("Neuen Artikel") || has("Sortierung nach")) {
            // список артикулов: сначала номер в «Suche», затем нажатие на найденный товар
            val search = all.firstOrNull {
                it.isEditable && it.viewIdResourceName != "${ChromeLabel.CHROME}:id/url_bar" &&
                    listOf(it.hintText, it.text, it.contentDescription).any { t ->
                        val v = t?.toString()?.trim().orEmpty()
                        v.equals("Suche", true) || v == nr
                    }
            } ?: return
            if (search.text?.toString()?.trim() != nr) {
                val args = Bundle().apply { putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, nr) }
                search.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
                search.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
                pause = System.currentTimeMillis() + 2500
                return
            }
            val exact = Regex("(^|\\s)" + Regex.escape(nr) + "(?=,|\\s|$)")
            val hit = all.firstOrNull { !it.isEditable && exact.containsMatchIn(textOf(it)) } ?: return
            click(hit)
            finish("Артикул $nr открыт. Нажмите «Artikeletikett drucken»")
            return
        }
        val group = find("Stammdaten")
        if (group != null) {
            val top = bounds(group).top
            all.firstOrNull { textOf(it).equals("Artikel", true) && bounds(it).top > top }?.let { click(it) }
            return
        }
        val system = find("System")
        if (system != null && find("Infoscan") != null) { click(system); return }
        // кнопка ☰ без подписи: справа в синей шапке сайта
        if (menuTaps >= 5) return
        val r = bounds(web)
        menuTaps++
        tap(r.right - r.width() * 0.062f, r.top + r.width() * 0.035f)
        pause = System.currentTimeMillis() + 2000
    }

    private fun click(node: AccessibilityNodeInfo) {
        var n: AccessibilityNodeInfo? = node
        var up = 0
        while (n != null && !n.isClickable && up < 4) { n = n.parent; up++ }
        if (n?.isClickable != true || !n.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
            val r = bounds(node)
            tap(r.exactCenterX(), r.exactCenterY())
        }
        pause = System.currentTimeMillis() + 1800
    }

    private fun tap(x: Float, y: Float) {
        val path = Path().apply { moveTo(x, y) }
        dispatchGesture(GestureDescription.Builder().addStroke(GestureDescription.StrokeDescription(path, 0, 60)).build(), null, null)
    }
}

object ChromeLabel {
    const val CHROME = "com.android.chrome"
    var service: ChromeLabelService? = null
    var target: String? = null
    var until = 0L

    fun open(ctx: Context, article: String) {
        val s = service
        if (s == null) {
            Toast.makeText(ctx, "Включите службу «Warehouse: Etikett в Chrome», затем нажмите кнопку ещё раз", Toast.LENGTH_LONG).show()
            try {
                ctx.startActivity(
                    Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        .putExtra(":settings:fragment_args_key", ComponentName(ctx, ChromeLabelService::class.java).flattenToString())
                )
            } catch (e: Exception) { }
            return
        }
        try {
            ctx.startActivity(
                Intent(Intent.ACTION_VIEW, Uri.parse("https://stroeh.coglas.com/")).setPackage(CHROME)
                    .putExtra(Browser.EXTRA_APPLICATION_ID, ctx.packageName).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        } catch (e: Exception) {
            Toast.makeText(ctx, "Chrome на этом устройстве не найден", Toast.LENGTH_LONG).show()
            return
        }
        target = article
        until = System.currentTimeMillis() + 45_000
        s.begin()
    }
}
