package io.github.niwanowa.aiusage

import android.app.Activity
import android.appwidget.AppWidgetHostView
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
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
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper
import java.io.File
import java.time.Duration
import java.time.Instant
import kotlin.math.roundToInt

private class ScreenWidget(private val screen: Screen) : GlanceAppWidget() {
    override val sizeMode = SizeMode.Exact

    override suspend fun provideGlance(context: Context, id: GlanceId) = provideContent { Content(screen) }
}

/** ウィジェットを実際の RemoteViews にしてから描く。画像は build/widget/ に出る */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "ja-rJP-w400dp-h1600dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class RenderTest {
    private fun render(name: String, screen: Screen, height: Int = 607, width: Int = 348): List<String> = texts(show(name, screen, height, width)).map { it.text.toString() }

    private fun show(name: String, screen: Screen, height: Int = 607, width: Int = 348): View {
        val activity = Robolectric.buildActivity(Activity::class.java).also { it.get().setTheme(android.R.style.Theme_Material_NoActionBar) }.setup().get()
        val views = runBlocking { ScreenWidget(screen).compose(activity, size = DpSize(width.dp, height.dp)) }
        // 一覧の中身は、親がホーム画面と同じ AppWidgetHostView のときだけ入る
        val parent = AppWidgetHostView(activity)
        parent.addView(views.apply(activity, parent))
        val density = activity.resources.displayMetrics.density
        activity.setContentView(parent, ViewGroup.LayoutParams((width * density).roundToInt(), (height * density).roundToInt()))
        capture(name, activity, parent)
        return parent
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

    private fun texts(view: View): List<TextView> = when (view) {
        is TextView -> listOf(view)
        is ViewGroup -> (0 until view.childCount).flatMap { texts(view.getChildAt(it)) }
        else -> emptyList()
    }.filter { it.text.isNotEmpty() }

    /** 省略されたり、枠からはみ出したりした文字 */
    private fun cutTexts(view: View) = texts(view).filter { text ->
        val layout = text.layout
        layout.lineCount > text.maxLines || layout.height > text.height ||
            (0 until layout.lineCount).any { layout.getEllipsisCount(it) > 0 || layout.getLineMax(it) > text.width + 1 }
    }.map { it.text.toString() }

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
        assertEquals("AI 使用量", render("short", screen(), height = 180).first())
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
    fun `幅が狭くても文字が大きくても、文字を切らない`() {
        val usage = mockUsage()
        val longest = screen(
            usage.copy(
                services = usage.services + ("grok" to ServiceUsage(NOW, listOf(UsageWindow("weekly", 12.0, Instant.parse("2030-01-16T22:59:00Z"))))),
                muse = null,
            ),
        )
        for (scale in listOf(1f, 1.3f, 2f)) {
            RuntimeEnvironment.setFontScale(scale)
            for (width in listOf(250, 348)) {
                for ((name, screen) in listOf("normal" to screen(), "longest" to longest, "stale" to screen(now = NOW + Duration.ofHours(4)))) {
                    val view = show("$name-w$width-x$scale", screen, height = 1500, width = width)
                    assertEquals("$name $width $scale", emptyList<String>(), cutTexts(view))
                    assertTrue(texts(view).any { it.text.toString() == "muse" })
                }
            }
        }
    }

    @Test
    fun `大きさが決まる前でも落ちない`() {
        val bar = Bar(0.5f, 0.5f)
        for (width in listOf(-52f, 0f, 5f, 6f)) assertTrue(drawBar(bar, 0, false, width, 8f, 3f).width >= 18)
        val views = runBlocking { ScreenWidget(screen()).compose(RuntimeEnvironment.getApplication(), size = DpSize(0.dp, 0.dp)) }
        assertNotNull(views)
    }

    /** muse のカードを押したときに、ウィジェットが送る Intent */
    private fun tapMuse(): Intent {
        val view = show("tap", screen())
        var target: View = texts(view).single { it.text.toString() == "muse" }
        while (!target.hasOnClickListeners()) target = target.parent as View
        target.performClick()
        return shadowOf(view.context as Activity).lastIntentSenderRequest.fillInIntent!!
    }

    @Test
    fun `muse のカードを押すと Muse アプリを開く`() {
        val packages = shadowOf(RuntimeEnvironment.getApplication().packageManager)
        val muse = ComponentName("com.facebook.aura", "com.facebook.aura.Main")
        packages.addActivityIfNotPresent(muse)
        packages.addIntentFilterForActivity(muse, IntentFilter(Intent.ACTION_MAIN).apply { addCategory(Intent.CATEGORY_LAUNCHER) })
        assertEquals(muse, tapMuse().component)
    }

    @Test
    fun `Muse アプリがなければ、ほかのカードと同じく更新する`() {
        val action = tapMuse().getParcelableExtra("ACTION_INTENT", Intent::class.java)!!
        assertTrue(action.extras!!.keySet().any { action.getStringExtra(it) == RefreshAction::class.java.name })
    }

    @Test
    @Config(qualifiers = "ja-rJP-w400dp-h900dp-xxhdpi")
    fun `設定画面を描く`() {
        val activity = Robolectric.buildActivity(SettingsActivity::class.java).setup().get()
        capture("settings", activity, activity.window.decorView)
        val intro = activity.findViewById<View>(R.id.settings_intro)
        val bar = activity.findViewById<View>(activity.resources.getIdentifier("action_bar_container", "id", "android"))
        val introTop = IntArray(2).also(intro::getLocationInWindow)[1]
        assertTrue("説明がタイトルバーに隠れている", introTop >= IntArray(2).also(bar::getLocationInWindow)[1] + bar.height)
    }
}
