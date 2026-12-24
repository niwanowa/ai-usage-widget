package io.github.niwanowa.aiusage

import android.annotation.SuppressLint
import android.appwidget.AppWidgetManager
import android.content.Context
import android.content.Intent
import androidx.work.Configuration
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.impl.WorkManagerImpl
import androidx.work.testing.TestListenableWorkerBuilder
import androidx.work.testing.WorkManagerTestInitHelper
import androidx.work.workDataOf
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
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class WidgetTest {
    private val context: Context = RuntimeEnvironment.getApplication()

    @Before
    fun setUp() = WorkManagerTestInitHelper.initializeTestWorkManager(context, Configuration.Builder().build())

    @After
    fun tearDown() {
        refreshing.value = false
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
        refreshing.value = true
        repeat(3) { RefreshWorker.onTap(context) }
        assertEquals(0, works("tapped").size)

        refreshing.value = false
        RefreshWorker.onTap(context)
        assertEquals(1, works("tapped").size)
    }

    @SuppressLint("RestrictedApi")
    @Test
    fun `更新を登録できなくても、更新中のまま残さない`() = runBlocking {
        WorkManagerImpl.setDelegate(null)
        assertTrue(runCatching { RefreshWorker.onTap(context) }.isFailure)
        assertFalse(refreshing.value)
    }

    @Test
    fun `押されての更新が終わったら、更新中を消す`() = runBlocking {
        refreshing.value = true
        tappedWorker().doWork()
        assertFalse(refreshing.value)
    }

    @Test
    fun `途中で止められても、更新中のまま残さない`() = runBlocking {
        refreshing.value = true
        val job = launch { tappedWorker().doWork() }
        yield()
        assertTrue(refreshing.value)
        job.cancel()
        withTimeout(5_000) { job.join() }
        assertFalse(refreshing.value)
    }

    @Test
    fun `自動の更新は、更新中の表示に触らない`() = runBlocking {
        refreshing.value = true
        TestListenableWorkerBuilder<RefreshWorker>(context).build().doWork()
        assertTrue(refreshing.value)
    }
}
