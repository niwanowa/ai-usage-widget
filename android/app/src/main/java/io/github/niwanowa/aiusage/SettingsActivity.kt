package io.github.niwanowa.aiusage

import android.app.Activity
import android.appwidget.AppWidgetManager
import android.content.ClipboardManager
import android.content.ComponentName
import android.os.Bundle
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.EditText
import android.widget.TextView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class SettingsActivity : Activity() {
    private val scope = MainScope()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // 鍵を画面の録画や履歴の縮小画像に残さない
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        setContentView(R.layout.settings)

        val url = findViewById<EditText>(R.id.url)
        val key = findViewById<EditText>(R.id.key)
        val save = findViewById<Button>(R.id.save)
        val result = findViewById<TextView>(R.id.result)
        val saved = Store(this).settings
        if (saved != null) {
            url.setText(saved.url)
            key.hint = "保存済み（変えるときだけ入力）"
        }
        findViewById<View>(R.id.paste_url).setOnClickListener { url.setText(clipboardText()) }
        findViewById<View>(R.id.paste_key).setOnClickListener { key.setText(clipboardText()) }
        findViewById<View>(R.id.add_widget).setOnClickListener {
            val manager = getSystemService(AppWidgetManager::class.java)
            if (!manager.requestPinAppWidget(ComponentName(this, UsageWidgetReceiver::class.java), null, null)) {
                result.text = "ホーム画面を長押しして、ウィジェットの一覧から追加してください"
            }
        }

        save.setOnClickListener {
            val urlText = url.text.toString()
            val keyText = key.text.toString()
            save.isEnabled = false
            result.text = "確認しています"
            scope.launch {
                val saved = withContext(Dispatchers.IO) {
                    val store = Store(applicationContext)
                    readSettings(urlText, keyText, store.settings)?.also { store.settings = it }
                }
                if (saved == null) {
                    result.text = "https:// で始まる URL と、鍵を入れてください"
                    save.isEnabled = true
                    return@launch
                }
                result.text = when (refresh(applicationContext)) {
                    FetchResult.OK -> "保存しました。使用量を読み取れました"
                    FetchResult.BAD_KEY -> "鍵が違います。読み取り用の鍵か確かめてください"
                    else -> "保存しましたが、読み取れません。URL と通信を確かめてください"
                }
                key.text.clear()
                key.hint = "保存済み（変えるときだけ入力）"
                save.isEnabled = true
            }
        }
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    private fun clipboardText(): String =
        getSystemService(ClipboardManager::class.java).primaryClip?.getItemAt(0)?.coerceToText(this)?.toString().orEmpty().trim()
}

/** 鍵の欄が空なら、同じ URL に限って保存済みの鍵を使う。使えない入力なら null */
fun readSettings(url: String, key: String, saved: Settings?): Settings? {
    val cleanUrl = url.trim().trimEnd('/')
    val cleanKey = key.trim().ifEmpty { saved?.takeIf { it.url == cleanUrl }?.key.orEmpty() }
    val validUrl = Regex("https://[A-Za-z0-9.-]+(:[0-9]+)?").matches(cleanUrl)
    return if (validUrl && cleanKey.isNotEmpty() && cleanKey.none { it.isWhitespace() || it.code !in 33..126 }) Settings(cleanUrl, cleanKey) else null
}
