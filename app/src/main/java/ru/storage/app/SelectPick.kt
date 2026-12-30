package ru.storage.app

import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.view.inspector.WindowInspector
import android.widget.AbsListView
import android.widget.TextView

/**
 * Выбор в списке сайта «как пальцем»: список уже открыт касанием (это окно самого Android),
 * находим в нём строку с нужным названием и нажимаем её.
 */
object SelectPick {
    private val main = Handler(Looper.getMainLooper())

    fun choose(text: String, tries: Int = 0) {
        if (Build.VERSION.SDK_INT < 29) return
        main.postDelayed({
            val done = try {
                WindowInspector.getGlobalWindowViews().reversed().any { click(it, text) }
            } catch (e: Exception) { false }
            if (!done) {
                if (tries < 10) choose(text, tries + 1)
                else CoglasWeb.siteToast("Не нашёл «$text» в списке — выберите сами.")
            }
        }, 200L)
    }

    private fun click(v: View, text: String): Boolean {
        if (v is AbsListView) {
            val a = v.adapter ?: return false
            for (i in 0 until a.count) {
                val item = a.getView(i, null, v)
                if (has(item, text)) return v.performItemClick(item, i, a.getItemId(i))
            }
            return false
        }
        if (v is ViewGroup) for (i in 0 until v.childCount) if (click(v.getChildAt(i), text)) return true
        return false
    }

    private fun has(v: View, text: String): Boolean = when (v) {
        is TextView -> v.text.toString().trim().equals(text.trim(), ignoreCase = true)
        is ViewGroup -> (0 until v.childCount).any { has(v.getChildAt(it), text) }
        else -> false
    }
}
