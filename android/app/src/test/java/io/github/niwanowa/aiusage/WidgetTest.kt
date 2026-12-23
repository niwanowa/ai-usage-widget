package io.github.niwanowa.aiusage

import android.appwidget.AppWidgetManager
import android.content.Context
import android.content.Intent
import androidx.work.Configuration
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.testing.WorkManagerTestInitHelper
import org.junit.Assert.assertEquals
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
}
