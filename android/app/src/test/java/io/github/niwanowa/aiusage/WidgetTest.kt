package io.github.niwanowa.aiusage

import android.annotation.SuppressLint
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProviderInfo
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.view.View
import androidx.work.Configuration
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.impl.WorkManagerImpl
import androidx.work.testing.TestListenableWorkerBuilder
import androidx.work.testing.WorkManagerTestInitHelper
import androidx.work.workDataOf
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLog
import org.robolectric.shadows.ShadowLooper

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class WidgetTest {
    private val context: Context = RuntimeEnvironment.getApplication()

    @Before
    fun setUp() = WorkManagerTestInitHelper.initializeTestWorkManager(context, Configuration.Builder().build())

    @After
    fun tearDown() {
        tap.value = Tap.IDLE
    }

    private fun send(action: String) {
        val ids = intArrayOf(1)
        context.sendBroadcast(Intent(context, UsageWidgetReceiver::class.java).setAction(action).putExtra(AppWidgetManager.EXTRA_APPWIDGET_IDS, ids))
        ShadowLooper.idleMainLooper()
    }

    private fun works(name: String) = WorkManager.getInstance(context).getWorkInfosForUniqueWork(name).get(5, TimeUnit.SECONDS)

    @Test
    fun `ウィジェットを置くと15分ごとの更新を1つだけ登録し、なくすと解除する`() {
        assertEquals(0, works("periodic").size)
        send(AppWidgetManager.ACTION_APPWIDGET_UPDATE)
        val id = works("periodic").single().also {
            assertEquals(WorkInfo.State.ENQUEUED, it.state)
            assertEquals(TimeUnit.MINUTES.toMillis(15), it.periodicityInfo!!.repeatIntervalMillis)
        }.id
        assertEquals("置いたらすぐに1回更新する", 1, works("once").size)

        send(AppWidgetManager.ACTION_APPWIDGET_UPDATE)
        assertEquals(id, works("periodic").single().id)

        send(AppWidgetManager.ACTION_APPWIDGET_DISABLED)
        assertEquals(WorkInfo.State.CANCELLED, works("periodic").single().state)
    }

    private fun tappedWorker() = TestListenableWorkerBuilder<RefreshWorker>(context, workDataOf("tapped" to true)).build()

    @Test
    fun `更新している間に押しても、新しく始めない`() = runBlocking {
        tap.value = Tap.REFRESHING
        repeat(3) { RefreshWorker.onTap(context) }
        assertEquals(0, works("tapped").size)

        tap.value = Tap.IDLE
        RefreshWorker.onTap(context)
        assertEquals(1, works("tapped").size)
    }

    @SuppressLint("RestrictedApi")
    @Test
    fun `更新を登録できなくても、更新中のまま残さない`() = runBlocking {
        WorkManagerImpl.setDelegate(null)
        assertTrue(runCatching { RefreshWorker.onTap(context) }.isFailure)
        assertEquals(Tap.IDLE, tap.value)
    }

    @Test
    fun `押されての更新が終わったら、更新中を消す`() = runBlocking {
        tap.value = Tap.REFRESHING
        tappedWorker().doWork()
        assertEquals(Tap.IDLE, tap.value)
    }

    @Test
    fun `更新できたら、しばらく知らせてから元に戻す`() = runBlocking {
        val seen = mutableListOf<Tap>()
        val watch = launch(start = CoroutineStart.UNDISPATCHED) { tap.collect { seen += it } }
        tap.value = Tap.REFRESHING
        val started = System.nanoTime()
        refreshByTap(context) { FetchResult.OK }
        assertTrue(TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started) >= 4_000)
        yield()
        watch.cancel()
        assertEquals(listOf(Tap.IDLE, Tap.REFRESHING, Tap.DONE, Tap.IDLE), seen)
    }

    @Test
    fun `失敗したら、更新しましたとは出さない`() = runBlocking {
        val seen = mutableListOf<Tap>()
        val watch = launch(start = CoroutineStart.UNDISPATCHED) { tap.collect { seen += it } }
        refreshByTap(context) { FetchResult.FAILED }
        yield()
        watch.cancel()
        assertEquals(listOf(Tap.IDLE, Tap.REFRESHING, Tap.IDLE), seen)
    }

    @Test
    fun `更新しましたと出ている間に押したら、次の更新中を消さない`() = runBlocking {
        val job = launch { refreshByTap(context) { FetchResult.OK } }
        withTimeout(5_000) { tap.first { it == Tap.DONE } }
        RefreshWorker.onTap(context)
        assertEquals(1, works("tapped").size)
        job.cancelAndJoin()
        assertEquals(Tap.REFRESHING, tap.value)
    }

    /** 情報の取れないウィジェットは、Glance が例外を投げる */
    @Test
    fun `描けないウィジェットがあっても、更新を最後まで進めて元に戻す`() = runBlocking {
        val shadow = shadowOf(AppWidgetManager.getInstance(context))
        shadow.createWidget(UsageWidgetReceiver::class.java, android.R.layout.simple_list_item_1)
        val good = 99
        shadow.addBoundWidget(good, AppWidgetProviderInfo().apply { provider = ComponentName(context, UsageWidgetReceiver::class.java) })
        var worked = false
        refreshByTap(context) { FetchResult.OK.also { worked = true } }
        assertTrue(worked)
        assertEquals(Tap.IDLE, tap.value)
        assertTrue(ShadowLog.getLogsForTag("UsageWidget").isNotEmpty())
        val texts = ArrayList<View>()
        shadow.getViewFor(good).findViewsWithText(texts, "タップして設定", View.FIND_VIEWS_WITH_TEXT)
        assertEquals("ほかのウィジェットは描く", 1, texts.size)
    }

    @Test
    fun `途中で止められても、更新中のまま残さない`() = runBlocking {
        tap.value = Tap.REFRESHING
        val job = launch { tappedWorker().doWork() }
        yield()
        assertEquals(Tap.REFRESHING, tap.value)
        job.cancel()
        withTimeout(5_000) { job.join() }
        assertEquals(Tap.IDLE, tap.value)
    }

    @Test
    fun `自動の更新は、更新中の表示に触らない`() = runBlocking {
        tap.value = Tap.REFRESHING
        TestListenableWorkerBuilder<RefreshWorker>(context).build().doWork()
        assertEquals(Tap.REFRESHING, tap.value)
    }
}
