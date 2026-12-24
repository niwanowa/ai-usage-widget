package io.github.niwanowa.aiusage

import android.appwidget.AppWidgetManager
import android.content.Context
import android.content.Intent
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.glance.ColorFilter
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.Image
import androidx.glance.ImageProvider
import androidx.glance.LocalContext
import androidx.glance.LocalSize
import androidx.glance.action.Action
import androidx.glance.action.ActionParameters
import androidx.glance.action.clickable
import androidx.glance.appwidget.CircularProgressIndicator
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetReceiver
import androidx.glance.appwidget.SizeMode
import androidx.glance.appwidget.action.ActionCallback
import androidx.glance.appwidget.action.actionRunCallback
import androidx.glance.appwidget.action.actionStartActivity
import androidx.glance.appwidget.appWidgetBackground
import androidx.glance.appwidget.cornerRadius
import androidx.glance.appwidget.lazy.LazyColumn
import androidx.glance.appwidget.lazy.itemsIndexed
import androidx.glance.appwidget.provideContent
import androidx.glance.background
import androidx.glance.layout.Alignment
import androidx.glance.layout.Box
import androidx.glance.layout.Column
import androidx.glance.layout.ContentScale
import androidx.glance.layout.Row
import androidx.glance.layout.Spacer
import androidx.glance.layout.fillMaxSize
import androidx.glance.layout.fillMaxWidth
import androidx.glance.layout.height
import androidx.glance.layout.padding
import androidx.glance.layout.size
import androidx.glance.layout.width
import androidx.glance.semantics.contentDescription
import androidx.glance.semantics.semantics
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.text.TextAlign
import androidx.glance.text.TextStyle
import androidx.glance.unit.ColorProvider
import java.time.ZoneId

private val BACKGROUND = Color(0xFF0B0B0C)
private val CARD = Color(CARD_COLOR)
private val PRIMARY = Color(0xFFF2F2F2)
private val SECONDARY = Color(0xFFA3A3A8)
private val ACTIVE = Color(0xFF55555C)
private val SUCCESS = Color(0xFF7CC68D)
private val WARNING = Color(0xFFE8C35A)

private const val MUSE_PACKAGE = "com.facebook.aura"

class UsageWidgetReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget = UsageWidget()

    override fun onUpdate(context: Context, appWidgetManager: AppWidgetManager, appWidgetIds: IntArray) {
        super.onUpdate(context, appWidgetManager, appWidgetIds)
        RefreshWorker.schedule(context)
        RefreshWorker.runNow(context)
    }

    override fun onDisabled(context: Context) {
        super.onDisabled(context)
        RefreshWorker.cancel(context)
    }
}

class RefreshAction : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) =
        RefreshWorker.onTap(context)
}

class UsageWidget : GlanceAppWidget() {
    // 棒を実際の幅で描くので、置かれた大きさごとに作る
    override val sizeMode = SizeMode.Exact

    override suspend fun provideGlance(context: Context, id: GlanceId) = provideContent {
        val now by redrawnAt.collectAsState()
        val tap by tap.collectAsState()
        val store = Store(context)
        Content(
            buildScreen(store.settings != null, store.usage, store.fetchedAt, store.result, now, ZoneId.systemDefault(), tap),
        )
    }
}

@Composable
fun Content(screen: Screen) {
    val context = LocalContext.current
    val onTap = if (screen.opensSettings) {
        actionStartActivity(Intent(context, SettingsActivity::class.java))
    } else {
        actionRunCallback<RefreshAction>()
    }
    val size = LocalSize.current
    val measure = Measure(context)
    val fit = fit(screen, size.width.value, size.height.value, measure)
    Box(GlanceModifier.fillMaxSize().appWidgetBackground().background(BACKGROUND).cornerRadius(26.dp), Alignment.TopEnd) {
        Body(screen, fit, measure, onTap)
        if (!screen.opensSettings) RefreshButton(fit, screen.tap, onTap)
    }
}

/**
 * 見出しの右端の更新ボタン。押せる範囲は見た目より広く、下のカードに少し重なる。
 * 重なるカードも押せば更新なので、動きは変わらない
 */
@Composable
private fun RefreshButton(fit: Fit, tap: Tap, onTap: Action) {
    val top = (OUTER_PADDING + (fit.headerHeight - BUTTON_SIZE) / 2).coerceAtLeast(0f)
    // 文字がとても大きいと見出しが2段になってボタンも下がるので、欠けないところまで広げる
    val touchHeight = maxOf(BUTTON_TOUCH, top + BUTTON_SIZE + OUTER_PADDING)
    Box(GlanceModifier.padding(top = fit.margin.dp)) {
        Box(
            GlanceModifier.width(BUTTON_TOUCH.dp).height(touchHeight.dp).clickable(onTap).padding(top = top.dp, end = OUTER_PADDING.dp)
                .semantics { contentDescription = buttonName(tap) },
            Alignment.TopEnd,
        ) {
            Box(GlanceModifier.size(BUTTON_SIZE.dp).background(if (tap == Tap.REFRESHING) ACTIVE else CARD).cornerRadius((BUTTON_SIZE / 2).dp), Alignment.Center) {
                when (tap) {
                    Tap.IDLE -> ButtonIcon(R.drawable.ic_refresh, PRIMARY)
                    // ホーム画面の側で回り続けるので、描き直しは要らない
                    Tap.REFRESHING -> CircularProgressIndicator(GlanceModifier.size(20.dp), ColorProvider(PRIMARY))
                    Tap.DONE -> ButtonIcon(R.drawable.ic_check, SUCCESS)
                }
            }
        }
    }
}

private fun buttonName(tap: Tap) = when (tap) {
    Tap.IDLE -> "更新"
    Tap.REFRESHING -> "更新中"
    Tap.DONE -> "更新しました"
}

@Composable
private fun ButtonIcon(icon: Int, color: Color) =
    Image(ImageProvider(icon), contentDescription = null, GlanceModifier.size(17.dp), colorFilter = ColorFilter.tint(ColorProvider(color)))

@Composable
private fun Body(screen: Screen, fit: Fit, measure: Measure, onTap: Action) {
    val context = LocalContext.current
    val size = LocalSize.current
    val spec = fit.spec
    Column(
        GlanceModifier.fillMaxSize().clickable(onTap)
            .padding(horizontal = OUTER_PADDING.dp, vertical = (OUTER_PADDING + fit.margin).dp),
    ) {
        EndsView(
            header(screen), PRIMARY,
            when {
                screen.headerWarns -> WARNING
                screen.tap == Tap.REFRESHING -> PRIMARY
                screen.tap == Tap.DONE && !screen.opensSettings -> SUCCESS
                else -> SECONDARY
            },
            spec.text, headerWidth(screen, size.width.value), measure,
            GlanceModifier.padding(start = HEADER_PADDING.dp, end = headerEndPadding(screen).dp, bottom = spec.headerGap.dp),
        )
        LazyColumn(GlanceModifier.fillMaxWidth().defaultWeight()) {
            itemsIndexed(screen.cards, itemId = { _, card -> card.service.ordinal.toLong() }) { i, card ->
                val muse = if (card.service == Service.MUSE) context.packageManager.getLaunchIntentForPackage(MUSE_PACKAGE) else null
                // カードの間の余白もタップできるように、余白ごと1つの項目にする
                Box(
                    GlanceModifier.fillMaxWidth().clickable(if (muse != null) actionStartActivity(muse) else onTap)
                        .padding(bottom = if (i == screen.cards.lastIndex) 0.dp else spec.cardGap.dp),
                ) {
                    CardView(card, spec, fit.cardHeights?.get(i), measure)
                }
            }
        }
    }
}

/** [height] があれば、カードをその高さにする。測った高さとの小さなずれは、枠の間の余白で吸収する */
@Composable
private fun CardView(card: Card, spec: Spec, height: Float?, measure: Measure) {
    val width = LocalSize.current.width.value - (OUTER_PADDING + CARD_PADDING) * 2
    val dot = DOT_SIZE * spec.text
    Column(
        GlanceModifier.fillMaxWidth().run { if (height != null) height(height.dp) else this }
            .background(CARD).cornerRadius(18.dp)
            .padding(start = CARD_PADDING.dp, end = CARD_PADDING.dp, top = spec.cardTop.dp, bottom = spec.cardBottom.dp),
    ) {
        Row(GlanceModifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Spacer(GlanceModifier.size(dot.dp).background(Color(card.service.color)).cornerRadius((dot * 0.4f).dp))
            EndsView(
                title(card), PRIMARY, if (card.noteWarns) WARNING else SECONDARY,
                spec.text, width - dot - DOT_GAP, measure, GlanceModifier.padding(start = DOT_GAP.dp),
            )
        }
        card.rows.forEach { row ->
            Spacer(if (height != null) GlanceModifier.defaultWeight() else GlanceModifier.height(spec.sectionGap.dp))
            RowView(row, card, spec, width, measure)
        }
    }
}

@Composable
private fun RowView(row: io.github.niwanowa.aiusage.Row, card: Card, spec: Spec, width: Float, measure: Measure) {
    Column(GlanceModifier.fillMaxWidth()) {
        EndsView(top(row), PRIMARY, PRIMARY, spec.text, width, measure)
        if (row.bar != null) {
            val density = LocalContext.current.resources.displayMetrics.density
            Image(
                provider = ImageProvider(drawBar(row.bar, card.service.color, card.dim || row.dim, width, spec.bar, density)),
                contentDescription = null,
                contentScale = ContentScale.FillBounds,
                modifier = GlanceModifier.fillMaxWidth().padding(top = spec.barGap.dp).height((spec.bar + spec.barGap).dp),
            )
        }
        if (row.bottomStart.isNotEmpty()) {
            EndsView(bottom(row), SECONDARY, SECONDARY, spec.text, width, measure, GlanceModifier.padding(top = spec.barGap.dp))
        }
    }
}

/** 左右の端に文字を置く */
@Composable
private fun EndsView(
    ends: Ends, startColor: Color, endColor: Color, scale: Float, width: Float, measure: Measure, modifier: GlanceModifier = GlanceModifier,
) {
    if (measure.fitsInLine(ends, scale, width)) {
        Row(modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Label(ends.start, startColor, scale, GlanceModifier.defaultWeight())
            if (ends.end.text.isNotEmpty()) Label(ends.end, endColor, scale)
        }
    } else {
        Column(modifier.fillMaxWidth()) {
            Label(ends.start, startColor, scale, GlanceModifier.fillMaxWidth(), maxLines = MAX_LINES)
            if (ends.end.text.isNotEmpty()) Label(ends.end, endColor, scale, GlanceModifier.fillMaxWidth(), TextAlign.End, MAX_LINES)
        }
    }
}

@Composable
private fun Label(
    side: Side, color: Color, scale: Float, modifier: GlanceModifier = GlanceModifier, align: TextAlign = TextAlign.Start, maxLines: Int = 1,
) {
    Text(
        side.text,
        modifier,
        TextStyle(ColorProvider(color), (side.size * scale).sp, if (side.bold) FontWeight.Bold else FontWeight.Normal, textAlign = align),
        maxLines = maxLines,
    )
}
