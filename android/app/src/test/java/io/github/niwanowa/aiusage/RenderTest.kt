package io.github.niwanowa.aiusage

import android.app.Activity
import android.appwidget.AppWidgetHostView
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Rect
import android.os.Handler
import android.os.Looper
import android.view.PixelCopy
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.glance.GlanceId
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.SizeMode
import androidx.glance.appwidget.compose
import androidx.glance.appwidget.provideContent
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper
import java.io.File
import java.time.Duration
import kotlin.math.roundToInt

private class ScreenWidget(private val screen: Screen) : GlanceAppWidget() {
    override val sizeMode = SizeMode.Exact

    override suspend fun provideGlance(context: Context, id: GlanceId) = provideContent { Content(screen) }
}

/** ウィジェットを実際の RemoteViews にしてから描く。画像は build/widget/ に出る */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "ja-rJP-w400dp-h900dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class RenderTest {
    private fun render(name: String, screen: Screen, height: Int = 607): List<String> {
        val activity = Robolectric.buildActivity(Activity::class.java).also { it.get().setTheme(android.R.style.Theme_Material_NoActionBar) }.setup().get()
        val views = runBlocking { ScreenWidget(screen).compose(activity, size = DpSize(348.dp, height.dp)) }
        // 一覧の中身は、親がホーム画面と同じ AppWidgetHostView のときだけ入る
        val parent = AppWidgetHostView(activity)
        parent.addView(views.apply(activity, parent))
        val density = activity.resources.displayMetrics.density
        val width = (348 * density).roundToInt()
        val pixels = (height * density).roundToInt()
        activity.setContentView(parent, ViewGroup.LayoutParams(width, pixels))
        capture(name, activity, parent)
        return texts(parent)
    }

    /** 角の丸みは View.draw では出ないので、画面に出る絵を写し取る */
    private fun capture(name: String, activity: Activity, view: View) {
        ShadowLooper.idleMainLooper()
        val at = IntArray(2).also(view::getLocationInWindow)
        val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
        var copied = -1
        PixelCopy.request(
            activity.window, Rect(at[0], at[1], at[0] + view.width, at[1] + view.height), bitmap, { copied = it }, Handler(Looper.getMainLooper()),
        )
        ShadowLooper.idleMainLooper()
        assertEquals(PixelCopy.SUCCESS, copied)
        val file = File("build/widget/$name.png").apply { parentFile!!.mkdirs() }
        file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun texts(view: View): List<String> = when (view) {
        is TextView -> listOf(view.text.toString())
        is ViewGroup -> (0 until view.childCount).flatMap { texts(view.getChildAt(it)) }
        else -> emptyList()
    }.filter { it.isNotEmpty() }

    @Test
    fun `モックと同じ値を描く`() {
        val screen = screen()
        val expected = listOf("AI 使用量", screen.header) + screen.cards.flatMap { card ->
            listOf(card.service.title, card.note) + card.rows.flatMap { listOf(it.label, it.value, it.bottomStart, it.bottomEnd) }
        }
        assertEquals(expected.filter { it.isNotEmpty() }, render("normal", screen))
    }

    @Test
    fun `低い枠でも描ける`() {
        assertEquals("AI 使用量", render("short", screen(), height = 300).first())
    }

    @Test
    fun `特別な状態を描く`() {
        val usage = mockUsage()
        render("stale", screen(now = NOW + Duration.ofHours(4)))
        render("pc-stopped", screen(usage.copy(pcReceivedAt = NOW - Duration.ofHours(2))))
        render("not-arrived", screen(usage.copy(muse = null)))
        render("bad-key", screen(result = FetchResult.BAD_KEY))
        render("not-configured", screen(usage = null, configured = false, fetchedAt = null))
    }

    @Test
    fun `設定画面を描く`() {
        val activity = Robolectric.buildActivity(SettingsActivity::class.java).setup().get()
        capture("settings", activity, activity.window.decorView)
        val intro = activity.findViewById<View>(R.id.settings_intro)
        val bar = activity.findViewById<View>(activity.resources.getIdentifier("action_bar_container", "id", "android"))
        val introTop = IntArray(2).also(intro::getLocationInWindow)[1]
        assertTrue("説明がタイトルバーに隠れている", introTop >= IntArray(2).also(bar::getLocationInWindow)[1] + bar.height)
    }
}
