package io.github.niwanowa.aiusage

import android.content.Context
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
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.time.Instant
import java.util.concurrent.TimeUnit

private const val PERIODIC = "periodic"
private const val ONCE = "once"
private const val TIMEOUT_MS = 15_000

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
            val (result, body) = fetch(it)
            if (body != null) store.saveUsage(body, Instant.now()) else store.saveFailure(result)
            result
        }
    }
    redrawnAt.value = Instant.now()
    UsageWidget().updateAll(context)
    return result
}

/** 成功したときだけ、形を確かめた本文を返す */
internal fun fetch(settings: Settings, open: (URL) -> HttpURLConnection = { it.openConnection() as HttpURLConnection }): Pair<FetchResult, String?> {
    try {
        val connection = open(URL(settings.url + "/v1/usage"))
        try {
            connection.connectTimeout = TIMEOUT_MS
            connection.readTimeout = TIMEOUT_MS
            // 鍵をほかの相手に送らない
            connection.instanceFollowRedirects = false
            connection.setRequestProperty("Authorization", "Bearer ${settings.key}")
            connection.setRequestProperty("User-Agent", "ai-usage-widget/1.0")
            return when (connection.responseCode) {
                200 -> {
                    val body = connection.inputStream.bufferedReader().use { it.readText() }
                    if (runCatching { parseUsage(body) }.isSuccess) FetchResult.OK to body else FetchResult.FAILED to null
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
