package io.github.niwanowa.aiusage

import android.appwidget.AppWidgetManager
import android.content.Context
import android.content.Intent
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.Image
import androidx.glance.ImageProvider
import androidx.glance.LocalContext
import androidx.glance.LocalSize
import androidx.glance.action.Action
import androidx.glance.action.ActionParameters
import androidx.glance.action.clickable
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetReceiver
import androidx.glance.appwidget.SizeMode
import androidx.glance.appwidget.action.ActionCallback
import androidx.glance.appwidget.action.actionRunCallback
import androidx.glance.appwidget.action.actionStartActivity
import androidx.glance.appwidget.appWidgetBackground
import androidx.glance.appwidget.cornerRadius
import androidx.glance.appwidget.lazy.LazyColumn
import androidx.glance.appwidget.lazy.items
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
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.text.TextStyle
import androidx.glance.unit.ColorProvider
import java.time.ZoneId

private val BACKGROUND = Color(0xFF0B0B0C)
private val CARD = Color(CARD_COLOR)
private val PRIMARY = Color(0xFFF2F2F2)
private val SECONDARY = Color(0xFFA3A3A8)
private val WARNING = Color(0xFFE8C35A)
private val OUTER_PADDING = 12.dp
private val CARD_PADDING = 14.dp
private val BAR_HEIGHT = 8.dp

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
        RefreshWorker.runNow(context)
}

class UsageWidget : GlanceAppWidget() {
    // 棒を実際の幅で描くので、置かれた大きさごとに作る
    override val sizeMode = SizeMode.Exact

    override suspend fun provideGlance(context: Context, id: GlanceId) = provideContent {
        val now by redrawnAt.collectAsState()
        val store = Store(context)
        Content(
            buildScreen(store.settings != null, store.usage, store.fetchedAt, store.result, now, ZoneId.systemDefault()),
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
    Column(
        GlanceModifier.fillMaxSize().appWidgetBackground().background(BACKGROUND).cornerRadius(26.dp)
            .clickable(onTap).padding(OUTER_PADDING),
    ) {
        Row(GlanceModifier.fillMaxWidth().padding(start = 6.dp, end = 6.dp, bottom = 8.dp), verticalAlignment = Alignment.Bottom) {
            Label("AI 使用量", 13.sp, bold = true, modifier = GlanceModifier.defaultWeight())
            Label(screen.header, 11.sp, if (screen.headerWarns) WARNING else SECONDARY)
        }
        LazyColumn(GlanceModifier.fillMaxWidth().defaultWeight()) {
            items(screen.cards, itemId = { it.service.ordinal.toLong() }) { card ->
                // カードの間の余白もタップできるように、余白ごと1つの項目にする
                val muse = if (card.service == Service.MUSE) context.packageManager.getLaunchIntentForPackage(MUSE_PACKAGE) else null
                Box(GlanceModifier.fillMaxWidth().padding(bottom = if (card == screen.cards.last()) 0.dp else 7.dp)) {
                    CardView(card, if (muse != null) actionStartActivity(muse) else onTap)
                }
            }
        }
    }
}

@Composable
private fun CardView(card: Card, onTap: Action) {
    Column(
        GlanceModifier.fillMaxWidth().background(CARD).cornerRadius(18.dp).clickable(onTap)
            .padding(start = CARD_PADDING, end = CARD_PADDING, top = 10.dp, bottom = 11.dp),
    ) {
        Row(GlanceModifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Spacer(GlanceModifier.size(10.dp).background(Color(card.service.color)).cornerRadius(4.dp))
            Label(card.service.title, 14.5.sp, bold = true, modifier = GlanceModifier.defaultWeight().padding(start = 8.dp))
            Label(card.note, 11.sp, if (card.noteWarns) WARNING else SECONDARY)
        }
        card.rows.forEach { RowView(it, card) }
    }
}

@Composable
private fun RowView(row: io.github.niwanowa.aiusage.Row, card: Card) {
    Pair(row.label, row.value, 13.sp, PRIMARY, top = 4.5.dp, boldEnd = row.bar != null)
    if (row.bar != null) {
        val width = LocalSize.current.width - (OUTER_PADDING + CARD_PADDING) * 2
        val density = LocalContext.current.resources.displayMetrics.density
        Image(
            provider = ImageProvider(drawBar(row.bar, card.service.color, card.dim, width.value, BAR_HEIGHT.value, density)),
            contentDescription = null,
            contentScale = ContentScale.FillBounds,
            modifier = GlanceModifier.fillMaxWidth().padding(top = 2.dp).height(BAR_HEIGHT + 2.dp),
        )
    }
    if (row.bottomStart.isNotEmpty()) Pair(row.bottomStart, row.bottomEnd, 11.sp, SECONDARY, top = 2.dp)
}

@Composable
private fun Pair(start: String, end: String, size: TextUnit, color: Color, top: Dp, boldEnd: Boolean = false) {
    Row(GlanceModifier.fillMaxWidth().padding(top = top)) {
        Label(start, size, color, modifier = GlanceModifier.defaultWeight())
        Label(end, size, color, bold = boldEnd)
    }
}

@Composable
private fun Label(text: String, size: TextUnit, color: Color = PRIMARY, bold: Boolean = false, modifier: GlanceModifier = GlanceModifier) {
    Text(
        text,
        modifier,
        TextStyle(ColorProvider(color), size, if (bold) FontWeight.Bold else FontWeight.Normal),
        maxLines = 1,
    )
}
