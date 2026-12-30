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
import android.widget.ImageView
import android.widget.ListView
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
import org.junit.Assert.assertNull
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
                    val button = findButton(view)!!
                    val icon = icon(button)
                    val visibleBottom = boundsIn(view, icon.parent as View).bottom
                    val label = "$name $width $scale ボタンが欠けない"
                    assertTrue(label, visibleBottom <= boundsIn(view, button).bottom)
                    assertEquals(label, (icon.parent as View).width, (icon.parent as View).height)
                }
            }
        }
    }

    /** 一覧の下端と、最後のカードの下端の差（dp） */
    private fun spaceBelow(view: View): Float {
        fun find(v: View): ListView? = v as? ListView ?: (v as? ViewGroup)?.let { g -> (0 until g.childCount).firstNotNullOfOrNull { find(g.getChildAt(it)) } }
        val list = find(view)!!
        assertEquals("最後のカードまで見えている", list.count, list.childCount)
        return (list.height - list.getChildAt(list.childCount - 1).bottom) / view.resources.displayMetrics.density
    }

    // Galaxy（One UI）は 401×707dp、文字 0.9倍で描かせ、0.83倍に縮めて表示する
    private val reset = screen(now = NOW + Duration.ofHours(4))
    private val states = listOf("normal" to screen(), "reset" to reset, "not-arrived" to screen(mockUsage().copy(muse = null)))

    @Test
    @Config(qualifiers = "ja-rJP-w420dp-h1600dp-300dpi")
    fun `高さが余れば、広げて下まで埋める`() {
        for (scale in listOf(0.9f, 1f, 1.15f)) {
            RuntimeEnvironment.setFontScale(scale)
            for (height in listOf(707, 760)) {
                for ((name, screen) in states) {
                    val view = show("fill-$name-h$height-x$scale", screen, height, 401)
                    val label = "$name $height $scale"
                    assertEquals(label, emptyList<String>(), cutTexts(view))
                    val below = spaceBelow(view)
                    // 「まだ届いていません」のカードは低いので、広げきっても余ることがある
                    if (name == "not-arrived") assertEquals("$label 上下に均等", fitOf(view, screen, height).margin, below, 4f)
                    else assertTrue("$label 下の余り $below", below in 0f..4f)
                }
            }
        }
    }

    private fun fitOf(view: View, screen: Screen, height: Int) = fit(screen, 401f, height.toFloat(), Measure(view.context))

    @Test
    fun `リセットの前後でカードの高さを変えない`() {
        fun heights(screen: Screen) = fit(screen, 401f, 707f, Measure(RuntimeEnvironment.getApplication())).cardHeights!!
        val before = heights(screen())
        heights(reset).forEachIndexed { i, height -> assertEquals(before[i], height, 1f) }
    }

    @Test
    fun `広げる大きさには上限がある`() {
        val fit = fit(screen(), 401f, 2000f, Measure(RuntimeEnvironment.getApplication()))
        assertEquals(Spec(1.3f, 1f), fit.spec)
        assertTrue(fit.margin > 100)
        assertNull(fit(screen(), 401f, 300f, Measure(RuntimeEnvironment.getApplication())).cardHeights)
    }

    @Test
    fun `残りの部分には、薄いときも斜線を入れない`() {
        for (dim in listOf(false, true)) {
            val bitmap = drawBar(Bar(0.5f, 0.25f), Service.CLAUDE.color, dim, 200f, 8f, 3f)
            fun colors(from: Int, to: Int) = (from until to).flatMap { x -> (6 until 18).map { bitmap.getPixel(x, it) } }.toSet()
            assertEquals("残り $dim", 1, colors(20, 130).size)
            assertEquals("目印の右の残り $dim", 1, colors(170, 295).size)
            assertTrue("使った分 $dim", colors(310, 580).size > 1)
        }
    }

    @Test
    fun `大きさが決まる前でも落ちない`() {
        val bar = Bar(0.5f, 0.5f)
        for (width in listOf(-52f, 0f, 5f, 6f)) assertTrue(drawBar(bar, 0, false, width, 8f, 3f).width >= 18)
        val views = runBlocking { ScreenWidget(screen()).compose(RuntimeEnvironment.getApplication(), size = DpSize(0.dp, 0.dp)) }
        assertNotNull(views)
    }

    /** 読み上げの名前は中の View に付くので、クリックを受ける親を返す */
    private fun findButton(view: View): View? =
        if (view.contentDescription in listOf("更新", "更新中", "更新しました")) generateSequence(view) { it.parent as? View }.first { it.hasOnClickListeners() }
        else (view as? ViewGroup)?.let { g -> (0 until g.childCount).firstNotNullOfOrNull { findButton(g.getChildAt(it)) } }

    private fun icon(view: View): ImageView =
        generateSequence(listOf(view)) { level -> level.filterIsInstance<ViewGroup>().flatMap { g -> (0 until g.childCount).map(g::getChildAt) }.ifEmpty { null } }
            .flatten().first { it is ImageView && it.width < 24 * it.resources.displayMetrics.density } as ImageView

    private fun boundsIn(root: View, view: View) = Rect(0, 0, view.width, view.height).also { (root as ViewGroup).offsetDescendantRectToMyCoords(view, it) }

    @Test
    @Config(qualifiers = "ja-rJP-w420dp-h1600dp-300dpi")
    fun `見出しに更新ボタンを出し、縮めて表示されても 48dp 以上を押せる`() {
        RuntimeEnvironment.setFontScale(0.9f)
        val states = listOf(
            "normal" to screen(now = NOW + Duration.ofMinutes(5)),
            "refreshing" to screen(now = NOW + Duration.ofMinutes(5), tap = Tap.REFRESHING),
            "done" to screen(now = NOW + Duration.ofMinutes(5), tap = Tap.DONE),
            "failed" to screen(now = NOW + Duration.ofMinutes(20), result = FetchResult.FAILED),
        )
        val cardHeights = states.map { (name, screen) ->
            val view = show("button-$name", screen, 707, 401)
            val button = findButton(view)!!
            val density = view.resources.displayMetrics.density
            assertTrue(name, minOf(button.width, button.height) / density * 0.8333f >= 48)
            assertTrue(name, button.hasOnClickListeners())
            val header = texts(view).single { it.text.toString() == screen.header }
            val visibleLeft = boundsIn(view, button).right - (OUTER_PADDING + BUTTON_SIZE) * density
            assertTrue("$name 文字とボタンが重ならない", boundsIn(view, header).right <= visibleLeft)
            assertEquals(name, emptyList<String>(), cutTexts(view))
            assertTrue(name, spaceBelow(view) in 0f..4f)
            fitOf(view, screen, 707).cardHeights
        }
        assertEquals("状態が変わってもカードの高さを変えない", 1, cardHeights.toSet().size)
    }

    /** ホーム画面は、作りの違う画面が来ても前の部品を使い回す（reapply）。それでも、新しく作った画面と同じになる */
    @Test
    @Config(qualifiers = "ja-rJP-w420dp-h1600dp-300dpi")
    fun `続けて描いても、前の画面が残らない`() {
        val notConfigured = screen(usage = null, configured = false, fetchedAt = null)
        val screens = listOf(
            "not-configured" to notConfigured, "normal" to screen(), "refreshing" to screen(tap = Tap.REFRESHING), "done" to screen(tap = Tap.DONE),
            "normal" to screen(), "not-arrived" to screen(mockUsage().copy(muse = null)), "bad-key" to screen(result = FetchResult.BAD_KEY),
            "reset" to reset, "not-configured" to notConfigured,
        )
        fun clickable(view: View): List<Boolean> =
            listOf(view.hasOnClickListeners()) + ((view as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { clickable(g.getChildAt(it)) } } ?: emptyList())
        fun image(name: String) = File("build/widget/$name.png").readBytes()

        val reused = show("reused", screens.first().second, 707, 401) as ViewGroup
        for ((name, screen) in screens.drop(1)) {
            val views = runBlocking { ScreenWidget(screen).compose(reused.context, size = DpSize(401.dp, 707.dp)) }
            views.reapply(reused.context, reused.getChildAt(0))
            capture("reused", reused.context as Activity, reused)
            val fresh = show("fresh", screen, 707, 401)
            assertEquals(name, texts(fresh).map { it.text.toString() }, texts(reused).map { it.text.toString() })
            assertEquals(name, clickable(fresh), clickable(reused))
            assertTrue("$name の見た目", image("fresh").contentEquals(image("reused")))
        }
    }

    @Test
    fun `更新ボタンを押すと更新する`() {
        val view = show("tap", screen())
        findButton(view)!!.performClick()
        shadowOf(view.context as Activity).lastIntentSenderRequest?.send()
        ShadowLooper.idleMainLooper()
        val sent = shadowOf(RuntimeEnvironment.getApplication()).broadcastIntents
        assertTrue("$sent", sent.any { intent -> intent.extras?.keySet().orEmpty().any { intent.getStringExtra(it) == RefreshAction::class.java.name } })
    }

    @Test
    fun `設定を開く状態では、更新ボタンを出さない`() {
        assertNull(findButton(show("bad-key", screen(result = FetchResult.BAD_KEY))))
        assertNull(findButton(show("not-configured", screen(usage = null, configured = false, fetchedAt = null))))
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
