package io.github.niwanowa.aiusage

import android.content.Context
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.text.LineBreaker
import android.text.StaticLayout
import android.text.TextPaint
import android.util.TypedValue
import kotlin.math.ceil

/** 長さの単位は dp、文字の大きさは sp */
const val OUTER_PADDING = 12f
const val HEADER_PADDING = 6f
const val CARD_PADDING = 14f

/** 更新ボタンの見える大きさと、押せる大きさ。One UI は 0.83倍に縮めて表示するので、縮んでも 48dp を下回らないようにする */
const val BUTTON_SIZE = 28f
const val BUTTON_TOUCH = 60f
private const val BUTTON_GAP = 8f

const val DOT_SIZE = 10f
const val DOT_GAP = 8f
const val MAX_LINES = 3

/** 左右の文字の間に空ける幅。端末の字体と測った幅の小さなずれもここで吸収する */
private const val MIN_GAP = 10f

/** 余白や文字ごとの px への丸めが重なっても、いちばん下の文字が欠けないように、カードごとに足す高さ */
private const val ROUNDING = 1f

private const val MAX_TEXT_SCALE = 1.3f
private const val STEPS = 20

data class Side(val text: String, val size: Float, val bold: Boolean = false)

data class Ends(val start: Side, val end: Side)

fun header(screen: Screen) = Ends(Side("AI 使用量", 13f, bold = true), Side(screen.header, 11f))

/** 右端は更新ボタンのために空ける。設定を開く状態ではボタンを出さない */
fun headerEndPadding(screen: Screen) = if (screen.opensSettings) HEADER_PADDING else BUTTON_SIZE + BUTTON_GAP

fun headerWidth(screen: Screen, width: Float) = width - OUTER_PADDING * 2 - HEADER_PADDING - headerEndPadding(screen)

fun title(card: Card) = Ends(Side(card.service.title, 14.5f, bold = true), Side(card.note, 11f))

fun top(row: Row) = Ends(Side(row.label, 13f), Side(row.value, 13f, bold = row.bar != null))

fun bottom(row: Row) = Ends(Side(row.bottomStart, 11f), Side(row.bottomEnd, 11f))

/** 文字の倍率 [text] と、余白と棒の広げ具合 [spread]（0〜1） */
data class Spec(val text: Float, val spread: Float) {
    private fun grow(from: Float, to: Float) = from + (to - from) * spread

    val headerGap = grow(8f, 14f)
    val cardGap = grow(7f, 14f)
    val cardTop = grow(10f, 18f)
    val cardBottom = grow(11f, 19f)
    val sectionGap = grow(4.5f, 18f)
    val bar = grow(8f, 14f)
    val barGap = grow(2f, 6f)
}

/**
 * 高さに合わせた配置。[cardHeights] が null なら入りきらないので、いちばん詰めた配置のままスクロールさせる。
 * [headerHeight] は見出しの文字の高さ。[margin] は、広げきっても余ったときに上下に同じだけ空ける幅
 */
data class Fit(val spec: Spec, val cardHeights: List<Float>?, val headerHeight: Float, val margin: Float)

/** 描く前に文字の大きさを測る */
class Measure(context: Context) {
    private val metrics = context.resources.displayMetrics

    private fun paint(side: Side, scale: Float) = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, side.size * scale, metrics)
        typeface = if (side.bold) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
    }

    private fun height(side: Side, scale: Float, width: Float): Float {
        if (side.text.isEmpty()) return 0f
        val layout = StaticLayout.Builder.obtain(side.text, 0, side.text.length, paint(side, scale), (width * metrics.density).toInt().coerceAtLeast(1))
            .setIncludePad(true).setUseLineSpacingFromFallbacks(true).setBreakStrategy(LineBreaker.BREAK_STRATEGY_HIGH_QUALITY)
            .setMaxLines(MAX_LINES).build()
        return layout.height / metrics.density
    }

    /** [width] に並びきらなければ、切らずに2段にする */
    fun fitsInLine(ends: Ends, scale: Float, width: Float): Boolean {
        if (ends.end.text.isEmpty()) return paint(ends.start, scale).measureText(ends.start.text) <= width * metrics.density
        val texts = listOf(ends.start, ends.end).sumOf { ceil(paint(it, scale).measureText(it.text)).toDouble() } / metrics.density
        return texts + MIN_GAP <= width
    }

    fun height(ends: Ends, scale: Float, width: Float): Float {
        val start = height(ends.start, scale, width)
        val end = height(ends.end, scale, width)
        return if (fitsInLine(ends, scale, width)) maxOf(start, end) else start + end
    }
}

fun fit(screen: Screen, width: Float, height: Float, measure: Measure): Fit {
    val headerWidth = headerWidth(screen, width)
    val cardWidth = width - (OUTER_PADDING + CARD_PADDING) * 2

    fun titleWidth(text: Float) = cardWidth - DOT_SIZE * text - DOT_GAP

    // 文字の高さは余白を変えても同じなので、倍率ごとに1回だけ測る
    class Texts(val scale: Float) {
        val header = measure.height(header(screen), scale, headerWidth)
        val cards = screen.cards.map { card ->
            measure.height(title(card), scale, titleWidth(scale)) +
                card.rows.sumOf { (measure.height(top(it), scale, cardWidth) + measure.height(bottom(it), scale, cardWidth)).toDouble() }.toFloat()
        }
        val twoLines = screen.cards.sumOf { card ->
            card.rows.sumOf { row -> listOf(top(row), bottom(row)).count { !measure.fitsInLine(it, scale, cardWidth) } } +
                if (measure.fitsInLine(title(card), scale, titleWidth(scale))) 0 else 1
        } + if (measure.fitsInLine(header(screen), scale, headerWidth)) 0 else 1

        fun cardHeights(spec: Spec) = screen.cards.mapIndexed { i, card ->
            spec.cardTop + cards[i] + ROUNDING + spec.cardBottom + card.rows.sumOf { row ->
                (spec.sectionGap + (if (row.bar != null) spec.barGap + spec.bar else 0f) + if (row.bottomStart.isNotEmpty()) spec.barGap else 0f).toDouble()
            }.toFloat()
        }

        fun total(spec: Spec) = header + spec.headerGap + cardHeights(spec).sum() + spec.cardGap * (screen.cards.size - 1)
    }

    // 端数の丸めで、1px だけスクロールする状態にしない
    val available = height - OUTER_PADDING * 2 - 1
    val base = Texts(1f)
    if (screen.cards.isEmpty() || base.total(Spec(1f, 0f)) > available) return Fit(Spec(1f, 0f), null, base.header, 0f)

    // 文字と余白を同じ割合で広げる。文字を大きくしたせいで2段になるなら、そこまでは広げない
    val step = (STEPS downTo 1).firstOrNull { step ->
        val spread = step.toFloat() / STEPS
        val texts = Texts(1 + (MAX_TEXT_SCALE - 1) * spread)
        texts.twoLines <= base.twoLines && texts.total(Spec(texts.scale, spread)) <= available
    } ?: 0
    val texts = Texts(1 + (MAX_TEXT_SCALE - 1) * step / STEPS)

    // 残りは余白と棒だけを広げて埋める
    var low = step.toFloat() / STEPS
    var high = 1f
    repeat(12) {
        val middle = (low + high) / 2
        if (texts.total(Spec(texts.scale, middle)) <= available) low = middle else high = middle
    }
    if (texts.total(Spec(texts.scale, 1f)) <= available) low = 1f
    val spec = Spec(texts.scale, low)
    return Fit(spec, texts.cardHeights(spec), texts.header, (available - texts.total(spec)) / 2)
}
