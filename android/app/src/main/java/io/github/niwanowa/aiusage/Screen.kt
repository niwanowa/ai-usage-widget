package io.github.niwanowa.aiusage

import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.floor
import kotlin.math.roundToInt

enum class Service(val id: String, val title: String, val color: Int) {
    CLAUDE("claude", "Claude", 0xFFC96F50.toInt()),
    GROK("grok", "Grok", 0xFF9A9A9A.toInt()),
    NEON("neon", "Gemini", 0xFF8472C4.toInt()),
    MUSE("muse", "muse", 0xFF2F80ED.toInt()),
}

/** 直前の取得の結果。FAILED は圏外や Worker の不調で、前の値のまま見せる */
enum class FetchResult { OK, FAILED, BAD_KEY }

/** 更新ボタンの状態。DONE は終わったことを知らせる間だけ */
enum class Tap { IDLE, REFRESHING, DONE }

data class Screen(
    val header: String,
    val headerWarns: Boolean,
    val opensSettings: Boolean,
    val tap: Tap,
    val cards: List<Card>,
)

data class Card(
    val service: Service,
    val note: String,
    val noteWarns: Boolean = false,
    val dim: Boolean = false,
    val rows: List<Row> = emptyList(),
)

/** [bar] が null なら棒を描かない。[dim] は実測でない値 */
data class Row(
    val label: String,
    val value: String,
    val bar: Bar?,
    val bottomStart: String = "",
    val bottomEnd: String = "",
    val dim: Boolean = false,
)

/** どちらも 0〜1 */
data class Bar(val remaining: Float, val marker: Float? = null)

private val PC_STOPPED: Duration = Duration.ofMinutes(45)
private val PC_STALE: Duration = Duration.ofHours(1)
private val MUSE_STALE: Duration = Duration.ofHours(3)
private const val PACE_MARGIN = 5.0
private const val NOT_ARRIVED = "まだ届いていません"

private enum class WindowType(val id: String, val label: String, val length: Duration) {
    FIVE_HOURS("5h", "5時間", Duration.ofHours(5)),
    WEEKLY("weekly", "週間", Duration.ofDays(7)),
}

fun buildScreen(
    configured: Boolean,
    usage: Usage?,
    fetchedAt: Instant?,
    result: FetchResult,
    now: Instant,
    zone: ZoneId,
    tap: Tap = Tap.IDLE,
): Screen {
    val header = when {
        !configured -> "タップして設定"
        result == FetchResult.BAD_KEY -> "鍵が違います"
        tap == Tap.REFRESHING -> "更新中…"
        fetchedAt == null -> if (result == FetchResult.FAILED) "読み込めません" else "読み込み中"
        result == FetchResult.FAILED -> "更新失敗(最終 ${clock(fetchedAt, now, zone)})"
        tap == Tap.DONE -> "更新しました " + clock(fetchedAt, now, zone)
        else -> "最終更新 " + clock(fetchedAt, now, zone)
    }
    val needsSettings = !configured || result == FetchResult.BAD_KEY
    // 圏外の間に「PC 停止中」と誤らないよう、端末の今の時刻ではなく応答の時刻と比べる
    val pcStopped = usage?.pcReceivedAt?.let { Duration.between(it, usage.serverNow) > PC_STOPPED } ?: false
    return Screen(
        header = header,
        headerWarns = needsSettings || (result == FetchResult.FAILED && tap != Tap.REFRESHING),
        opensSettings = needsSettings,
        // 完了を知らせている間に自動の更新が失敗したら、失敗のほうを見せる
        tap = if (tap == Tap.DONE && result != FetchResult.OK) Tap.IDLE else tap,
        cards = if (usage == null) {
            emptyList()
        } else {
            Service.entries.map {
                if (it == Service.MUSE) museCard(usage.muse, now, zone) else pcCard(it, usage.services[it.id], pcStopped, now, zone)
            }
        },
    )
}

private fun pcCard(service: Service, usage: ServiceUsage?, stopped: Boolean, now: Instant, zone: ZoneId): Card {
    if (usage == null) return Card(service, if (stopped) "PC 停止中" else NOT_ARRIVED, noteWarns = stopped)
    val age = Duration.between(usage.checkedAt, now)
    val dim = stopped || age > PC_STALE
    return Card(
        service = service,
        note = if (stopped) "PC 停止中" else ageText(age),
        noteWarns = dim,
        dim = dim,
        rows = WindowType.entries.mapNotNull { type ->
            usage.windows.find { it.id == type.id }?.let { windowRow(type, it.used, it.resetsAt, !dim, now, zone) }
        },
    )
}

private fun museCard(usage: MuseUsage?, now: Instant, zone: ZoneId): Card {
    if (usage == null) return Card(Service.MUSE, NOT_ARRIVED)
    val age = Duration.between(usage.receivedAt, now)
    val dim = age > MUSE_STALE
    return Card(
        service = Service.MUSE,
        note = ageText(age),
        noteWarns = dim,
        dim = dim,
        rows = listOfNotNull(
            windowRow(WindowType.WEEKLY, usage.used, usage.resetsAt, !dim, now, zone),
            usage.extraTokensLeft?.let { left ->
                Row(
                    label = "追加トークン",
                    value = "残り ${tokens(left)}",
                    bar = usage.extraUsed?.let { Bar(((100 - it) / 100).toFloat()) },
                    bottomStart = "有効期限なし",
                )
            },
        ),
    )
}

private fun windowRow(type: WindowType, used: Double, resetsAt: Instant?, showPace: Boolean, now: Instant, zone: ZoneId): Row {
    val left = resetsAt?.let { Duration.between(now, it) }
    if (left != null && (left.isZero || left.isNegative)) {
        return Row(type.label, "残り 100%", Bar(1f), bottomStart = "${clock(resetsAt, now, zone)} にリセット", dim = true)
    }

    val remaining = 100 - used
    val value = "残り ${remaining.roundToInt()}%"
    if (left == null) return Row(type.label, value, Bar((remaining / 100).toFloat()))

    val timeLeft = (left.toMillis() * 100.0 / type.length.toMillis()).coerceAtMost(100.0)
    return Row(
        label = type.label,
        value = value,
        bar = Bar((remaining / 100).toFloat(), (timeLeft / 100).toFloat()),
        bottomStart = "あと ${durationText(left)}(${clock(resetsAt, now, zone)})",
        bottomEnd = if (showPace) paceText(remaining, timeLeft) else "",
    )
}

private fun paceText(remaining: Double, timeLeft: Double) = when {
    remaining - timeLeft > PACE_MARGIN -> "余裕あり"
    remaining - timeLeft < -PACE_MARGIN -> "使いすぎ"
    else -> "ペースどおり"
}

private fun ageText(age: Duration) = when {
    age < Duration.ofMinutes(1) -> "1分以内の値"
    age < Duration.ofHours(1) -> "${age.toMinutes()}分前の値"
    age < Duration.ofDays(1) -> "${age.toHours()}時間前の値"
    else -> "${age.toDays()}日前の値"
}

private fun durationText(left: Duration): String {
    fun join(big: Long, bigUnit: String, small: Long, smallUnit: String) =
        "$big$bigUnit" + if (small > 0) "$small$smallUnit" else ""
    return when {
        left >= Duration.ofDays(1) -> join(left.toDays(), "日", left.toHours() % 24, "時間")
        left >= Duration.ofHours(1) -> join(left.toHours(), "時間", left.toMinutes() % 60, "分")
        left >= Duration.ofMinutes(1) -> "${left.toMinutes()}分"
        else -> "1分未満"
    }
}

/** 今日なら時刻だけ、違う日なら日付も出す */
private fun clock(time: Instant, now: Instant, zone: ZoneId): String {
    val local: ZonedDateTime = time.atZone(zone)
    val pattern = if (local.toLocalDate() == now.atZone(zone).toLocalDate()) "H:mm" else "M/d H:mm"
    return local.format(DateTimeFormatter.ofPattern(pattern, Locale.ROOT))
}

/** 実際より多く見せないよう、端数は切り捨てる */
private fun tokens(count: Long): String = when {
    count >= 100_000_000 -> "${oneDecimal(count / 1e8)}億"
    count >= 10_000 -> "${count / 10_000}万"
    else -> "$count"
}

private fun oneDecimal(value: Double) = String.format(Locale.ROOT, "%.1f", floor(value * 10) / 10).removeSuffix(".0")
