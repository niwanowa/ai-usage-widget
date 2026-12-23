package io.github.niwanowa.aiusage

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import kotlin.math.roundToInt

const val CARD_COLOR = 0xFF242426.toInt()
private const val TRACK_COLOR = 0xFF101011.toInt()
private const val STRIPE_COLOR = 0xFF343437.toInt()
private const val DIM = 0.55f
private const val MIN_WIDTH = 6f

private fun dimmed(color: Int): Int {
    fun mix(channel: (Int) -> Int) = (channel(TRACK_COLOR) + (channel(color) - channel(TRACK_COLOR)) * DIM).roundToInt()
    return Color.rgb(mix(Color::red), mix(Color::green), mix(Color::blue))
}

/** 残量の棒。残りは無地、使った分は斜線にする。長さの単位は dp。大きさが決まる前は幅が 0 以下で来ることもある */
fun drawBar(bar: Bar, color: Int, dim: Boolean, availableWidth: Float, height: Float, density: Float): Bitmap {
    val width = availableWidth.coerceAtLeast(MIN_WIDTH)
    fun pixels(dp: Float) = (dp * density).roundToInt().coerceAtLeast(1)
    val bitmap = Bitmap.createBitmap(pixels(width), pixels(height), Bitmap.Config.ARGB_8888)
    val canvas = Canvas(bitmap).apply { scale(density, density) }
    val paint = Paint(Paint.ANTI_ALIAS_FLAG)

    canvas.clipPath(Path().apply { addRoundRect(0f, 0f, width, height, height / 2, height / 2, Path.Direction.CW) })
    canvas.drawColor(TRACK_COLOR)

    paint.color = STRIPE_COLOR
    paint.strokeWidth = 1.5f
    var x = 0f
    while (x < width + height) {
        canvas.drawLine(x, 0f, x - height, height, paint)
        x += 6.4f
    }

    // 斜線は使った分だけに見せる。暗くするときも、透かさずに無地で塗る
    paint.color = if (dim) dimmed(color) else color
    canvas.drawRect(0f, 0f, width * bar.remaining, height, paint)

    if (bar.marker != null) {
        // 端でも目印が欠けないようにする
        val center = (width * bar.marker).coerceIn(3f, width - 3f)
        paint.color = CARD_COLOR
        canvas.drawRect(center - 3f, 0f, center + 3f, height, paint)
        paint.color = if (dim) dimmed(Color.WHITE) else Color.WHITE
        canvas.drawRoundRect(center - 1f, 1f, center + 1f, height - 1f, 1f, 1f, paint)
    }
    return bitmap
}
