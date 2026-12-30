package io.github.niwanowa.aiusage

import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Context
import android.net.ConnectivityManager
import android.os.Build
import android.util.Log
import androidx.glance.appwidget.GlanceAppWidgetManager
import androidx.glance.appwidget.compose
import androidx.glance.appwidget.updateAll
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.OutOfQuotaPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.getAndUpdate
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.time.Instant
import java.util.concurrent.TimeUnit

private const val PERIODIC = "periodic"
private const val ONCE = "once"
private const val TAPPED = "tapped"
private const val TIMEOUT_MS = 15_000
private const val MAX_BYTES = 64 * 1024

/** 通信がすぐ終わっても、押したことが分かるように「更新中」を見せる時間 */
private const val MIN_SHOWN_MS = 1_000L

/** 終わったことを知らせる時間。値が前と同じでも、更新できたと分かるようにする */
private const val DONE_SHOWN_MS = 3_000L

/** 描画が終わらないときに、更新ごと止まらないように打ち切る時間 */
private const val DRAW_TIMEOUT_MS = 10_000L

/** 描き直すたびに進める。表示中のウィジェットは、これを見て保存済みの値を読み直す */
val redrawnAt = MutableStateFlow(Instant.now())

/** 更新ボタンの状態。保存しないので、途中でアプリが止まっても残らない */
val tap = MutableStateFlow(Tap.IDLE)

/** 描いている途中で状態が変わっても、古い絵が後から出て残らないように、1つずつ描く */
private val drawing = Mutex()

/** 自動の更新と押されての更新が重なっても、通信は1つずつにする */
private val fetching = Mutex()

class RefreshWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        if (!inputData.getBoolean(TAPPED, false)) {
            refresh(applicationContext)
            return Result.success()
        }
        refreshByTap(applicationContext)
        return Result.success()
    }

    companion object {
        // 圏外でも「○分前」を進めるため、通信できることを条件にしない
        fun schedule(context: Context) {
            val request = PeriodicWorkRequestBuilder<RefreshWorker>(15, TimeUnit.MINUTES).build()
            WorkManager.getInstance(context).enqueueUniquePeriodicWork(PERIODIC, ExistingPeriodicWorkPolicy.KEEP, request)
        }

        fun cancel(context: Context) {
            WorkManager.getInstance(context).cancelUniqueWork(PERIODIC)
        }

        fun runNow(context: Context) {
            val request = OneTimeWorkRequestBuilder<RefreshWorker>().build()
            WorkManager.getInstance(context).enqueueUniqueWork(ONCE, ExistingWorkPolicy.KEEP, request)
        }

        /** 更新している間に押されても、何もしない */
        suspend fun onTap(context: Context) {
            val before = tap.getAndUpdate { Tap.REFRESHING }
            if (before == Tap.REFRESHING) return
            val request = OneTimeWorkRequestBuilder<RefreshWorker>()
                .setInputData(workDataOf(TAPPED to true))
                .setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
                .build()
            // 前の回の後片付け中でも捨てられないように、KEEP ではなく REPLACE にする
            try {
                WorkManager.getInstance(context).enqueueUniqueWork(TAPPED, ExistingWorkPolicy.REPLACE, request)
            } catch (e: RuntimeException) {
                tap.value = Tap.IDLE
                throw e
            }
            // 登録できていれば、ここで失敗しても RefreshWorker が「更新中…」を消す
            redraw(context)
        }
    }
}

/** 押されての更新。「更新中」から「更新しました」（失敗ならその表示）まで進め、終わったら普段の表示に戻す */
internal suspend fun refreshByTap(context: Context, work: suspend () -> FetchResult? = { refresh(context) }) {
    var done = false
    try {
        // 途中で止められてやり直すときは、IDLE に戻っている
        if (tap.getAndUpdate { Tap.REFRESHING } != Tap.REFRESHING) redraw(context)
        val result = coroutineScope {
            launch { delay(MIN_SHOWN_MS) }
            work()
        }
        if (result == FetchResult.OK) {
            done = true
            tap.value = Tap.DONE
            redraw(context)
            delay(DONE_SHOWN_MS)
        }
    } finally {
        // DONE の間にまた押されると、この回は止められ、次の回のために REFRESHING になっている。それは消さない
        if (done) tap.compareAndSet(Tap.DONE, Tap.IDLE) else tap.value = Tap.IDLE
        withContext(NonCancellable) { redraw(context) }
    }
}

/**
 * いまの状態をその場で描く。updateAll は描画を WorkManager の別の仕事に任せるので、
 * その仕事がシステムに止められていると数秒から数分遅れ、「更新中…」が出ないまま終わる
 */
private suspend fun redraw(context: Context) = drawing.withLock {
    redrawnAt.value = Instant.now()
    // Android 12 の Glance は、作りの違う画面をレイアウトの番号でしか見分けない。compose では番号が重なることがあり、前の部品が残る
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return@withLock UsageWidget().updateAll(context)
    val manager = AppWidgetManager.getInstance(context)
    for (id in manager.getAppWidgetIds(ComponentName(context, UsageWidgetReceiver::class.java))) {
        try {
            val glanceId = GlanceAppWidgetManager(context).getGlanceIdBy(id)
            val views = withTimeoutOrNull(DRAW_TIMEOUT_MS) { UsageWidget().compose(context, glanceId, manager.getAppWidgetOptions(id)) }
            if (views != null) manager.updateAppWidget(id, views) else Log.w("UsageWidget", "描画が終わりません")
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // 直前に消されたウィジェットなど。描けなくても、更新とほかのウィジェットは続ける
            Log.w("UsageWidget", "描画できません", e)
        }
    }
}

suspend fun refresh(context: Context, open: (URL) -> HttpURLConnection = ::connect): FetchResult? = fetching.withLock {
    val store = Store(context)
    val settings = store.settings
    val result = settings?.let {
        withContext(Dispatchers.IO) {
            // 圏外なら通信を試さず、前の値のまま描き直す
            val (result, body) = if (isOnline(context)) fetch(it, open) else FetchResult.FAILED to null
            if (body != null) store.saveUsage(body, Instant.now()) else store.saveFailure(result)
            result
        }
    }
    redraw(context)
    result
}

private fun isOnline(context: Context) =
    context.getSystemService(ConnectivityManager::class.java).activeNetwork != null

private fun connect(url: URL) = url.openConnection() as HttpURLConnection

/** 成功したときだけ、形を確かめた本文を返す */
internal fun fetch(settings: Settings, open: (URL) -> HttpURLConnection = ::connect): Pair<FetchResult, String?> {
    try {
        val url = URL(settings.url + "/v1/usage")
        // 保存済みの設定が壊れていても、暗号化しない通信で鍵を送らない
        if (url.protocol != "https") return FetchResult.FAILED to null
        val connection = open(url)
        try {
            connection.connectTimeout = TIMEOUT_MS
            connection.readTimeout = TIMEOUT_MS
            // 鍵をほかの相手に送らない
            connection.instanceFollowRedirects = false
            connection.setRequestProperty("Authorization", "Bearer ${settings.key}")
            connection.setRequestProperty("User-Agent", "ai-usage-widget/1.0")
            return when (connection.responseCode) {
                200 -> {
                    val body = connection.inputStream.use(::readLimited)
                    if (body != null && runCatching { parseUsage(body) }.isSuccess) FetchResult.OK to body else FetchResult.FAILED to null
                }
                401 -> FetchResult.BAD_KEY to null
                else -> FetchResult.FAILED to null
            }
        } finally {
            connection.disconnect()
        }
    } catch (_: IOException) {
        return FetchResult.FAILED to null
    }
}

/** 応答は1KBほど。[MAX_BYTES] を超えたら読むのをやめて null を返す */
private fun readLimited(input: InputStream): String? {
    val output = ByteArrayOutputStream()
    val buffer = ByteArray(8 * 1024)
    while (true) {
        val count = input.read(buffer)
        if (count < 0) return output.toString("UTF-8")
        output.write(buffer, 0, count)
        if (output.size() > MAX_BYTES) return null
    }
}
