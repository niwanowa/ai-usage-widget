package io.github.niwanowa.aiusage

import android.content.Context
import android.net.ConnectivityManager
import androidx.glance.appwidget.updateAll
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.time.Instant
import java.util.concurrent.TimeUnit

private const val PERIODIC = "periodic"
private const val ONCE = "once"
private const val TIMEOUT_MS = 15_000
private const val MAX_BYTES = 64 * 1024

/** 描き直すたびに進める。表示中のウィジェットは、これを見て保存済みの値を読み直す */
val redrawnAt = MutableStateFlow(Instant.now())

class RefreshWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        refresh(applicationContext)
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
    }
}

suspend fun refresh(context: Context): FetchResult? {
    val store = Store(context)
    val settings = store.settings
    val result = settings?.let {
        withContext(Dispatchers.IO) {
            // 圏外なら通信を試さず、前の値のまま描き直す
            val (result, body) = if (isOnline(context)) fetch(it) else FetchResult.FAILED to null
            if (body != null) store.saveUsage(body, Instant.now()) else store.saveFailure(result)
            result
        }
    }
    redrawnAt.value = Instant.now()
    UsageWidget().updateAll(context)
    return result
}

private fun isOnline(context: Context) =
    context.getSystemService(ConnectivityManager::class.java).activeNetwork != null

/** 成功したときだけ、形を確かめた本文を返す */
internal fun fetch(settings: Settings, open: (URL) -> HttpURLConnection = { it.openConnection() as HttpURLConnection }): Pair<FetchResult, String?> {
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
