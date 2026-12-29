package io.github.niwanowa.aiusage

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Duration
import java.time.Instant
import java.time.ZoneId

private val TOKYO: ZoneId = ZoneId.of("Asia/Tokyo")

/** 日本時間 1/10 9:00 */
internal val NOW: Instant = Instant.parse("2030-01-10T00:00:00Z")

private fun minutesAgo(minutes: Long): Instant = NOW - Duration.ofMinutes(minutes)

/** 承認済みのモックと同じ値 */
internal fun mockUsage() = Usage(
    serverNow = NOW,
    pcReceivedAt = minutesAgo(3),
    services = mapOf(
        "claude" to ServiceUsage(
            minutesAgo(3),
            listOf(
                UsageWindow("5h", 28.0, Instant.parse("2030-01-10T02:30:00Z")),
                UsageWindow("weekly", 42.0, Instant.parse("2030-01-14T05:00:00Z")),
            ),
        ),
        "grok" to ServiceUsage(minutesAgo(12), listOf(UsageWindow("weekly", 55.0, Instant.parse("2030-01-14T03:00:00Z")))),
        "neon" to ServiceUsage(
            minutesAgo(8),
            listOf(
                UsageWindow("5h", 12.0, Instant.parse("2030-01-10T03:15:00Z")),
                UsageWindow("weekly", 30.0, Instant.parse("2030-01-15T01:00:00Z")),
            ),
        ),
    ),
    muse = MuseUsage(minutesAgo(20), 20.0, Instant.parse("2030-01-12T20:00:00Z"), 500_000_000, 50.0),
)

internal fun screen(
    usage: Usage? = mockUsage(),
    now: Instant = NOW,
    result: FetchResult = FetchResult.OK,
    configured: Boolean = true,
    fetchedAt: Instant? = NOW,
    tap: Tap = Tap.IDLE,
) = buildScreen(configured, usage, fetchedAt, result, now, TOKYO, tap)

class ScreenTest {
    private fun card(service: Service, screen: Screen = screen()) = screen.cards.single { it.service == service }

    private fun claude(vararg windows: UsageWindow, checkedAt: Instant = NOW) =
        mockUsage().copy(services = mapOf("claude" to ServiceUsage(checkedAt, windows.toList())))

    private fun weekly(used: Double, resetsAt: Instant?) = card(Service.CLAUDE, screen(claude(UsageWindow("weekly", used, resetsAt)))).rows.single()

    @Test
    fun `モックと同じ値なら、モックと同じ文字になる`() {
        val screen = screen()
        assertEquals("最終更新 9:00", screen.header)
        val lines = screen.cards.flatMap { card ->
            listOf("${card.service.title} ${card.note}") + card.rows.map { "${it.label} ${it.value} ${it.bottomStart} ${it.bottomEnd}".trim() }
        }
        assertEquals(
            listOf(
                "Claude 3分前の値",
                "5時間 残り 72% あと 2時間30分(11:30) 余裕あり",
                "週間 残り 58% あと 4日5時間(1/14 14:00) ペースどおり",
                "Grok 12分前の値",
                "週間 残り 45% あと 4日3時間(1/14 12:00) 使いすぎ",
                "Gemini 8分前の値",
                "5時間 残り 88% あと 3時間15分(12:15) 余裕あり",
                "週間 残り 70% あと 5日1時間(1/15 10:00) ペースどおり",
                "muse 20分前の値",
                "週間 残り 80% あと 2日20時間(1/13 5:00) 余裕あり",
                "追加トークン 残り 5億 有効期限なし",
            ),
            lines,
        )
        assertTrue(screen.cards.none { it.dim || it.noteWarns })
    }

    @Test
    fun `目印は枠の残り時間の割合`() {
        val bar = card(Service.CLAUDE).rows.first().bar!!
        assertEquals(0.72f, bar.remaining, 0.001f)
        assertEquals(0.5f, bar.marker!!, 0.001f)
    }

    @Test
    fun `ペースは目印から5ポイントまでをペースどおりとする`() {
        val half = NOW + Duration.ofHours(84)
        assertEquals("ペースどおり", weekly(45.0, half).bottomEnd)
        assertEquals("余裕あり", weekly(44.9, half).bottomEnd)
        assertEquals("ペースどおり", weekly(55.0, half).bottomEnd)
        assertEquals("使いすぎ", weekly(55.1, half).bottomEnd)
    }

    @Test
    fun `PC の値は1時間を超えたら古いとみなす`() {
        val window = UsageWindow("weekly", 10.0, NOW + Duration.ofDays(1))
        val fresh = card(Service.CLAUDE, screen(claude(window, checkedAt = minutesAgo(60))))
        assertFalse(fresh.dim)
        val stale = card(Service.CLAUDE, screen(claude(window, checkedAt = minutesAgo(61))))
        assertTrue(stale.dim && stale.noteWarns)
        assertEquals("1時間前の値", stale.note)
        assertEquals("", stale.rows.single().bottomEnd)
        assertEquals("残り 90%", stale.rows.single().value)
    }

    @Test
    fun `muse の値は3時間を超えたら古いとみなす`() {
        fun muse(minutes: Long) = card(Service.MUSE, screen(mockUsage().let { it.copy(muse = it.muse!!.copy(receivedAt = minutesAgo(minutes))) }))
        assertFalse(muse(180).dim)
        assertTrue(muse(181).dim)
        assertEquals("", muse(181).rows.first().bottomEnd)
    }

    @Test
    fun `リセットを過ぎて新しい値がなければ、薄い満タンの棒とリセット時刻を出す`() {
        for (resetsAt in listOf(NOW, minutesAgo(1))) {
            val row = weekly(30.0, resetsAt)
            assertEquals("残り 100%", row.value)
            assertEquals(Bar(1f), row.bar)
            assertTrue(row.dim)
            assertEquals("", row.bottomEnd)
        }
        fun after(resetsAt: Instant) = weekly(30.0, resetsAt).bottomStart
        assertEquals("8:40 にリセット", after(minutesAgo(20)))
        assertEquals("1/9 23:00 にリセット", after(minutesAgo(600)))
        assertEquals("次のリセットも過ぎている", "1/1 9:00 にリセット", after(NOW - Duration.ofDays(9)))
        assertFalse(weekly(30.0, NOW + Duration.ofMinutes(1)).dim)
    }

    @Test
    fun `リセット時刻がなければ割合と棒だけを出す`() {
        val row = weekly(0.0, null)
        assertEquals("残り 100%", row.value)
        assertEquals(Bar(1f), row.bar)
        assertEquals("", row.bottomStart + row.bottomEnd)
    }

    @Test
    fun `PC の送信が45分を超えてなければ、3サービスだけを停止中にして前の値を残す`() {
        assertFalse(card(Service.GROK, screen(mockUsage().copy(pcReceivedAt = minutesAgo(45)))).dim)
        val screen = screen(mockUsage().copy(pcReceivedAt = minutesAgo(46)))
        for (card in screen.cards.filter { it.service != Service.MUSE }) {
            assertEquals("PC 停止中", card.note)
            assertTrue(card.dim && card.noteWarns && card.rows.isNotEmpty())
            assertTrue(card.rows.all { it.bottomEnd.isEmpty() })
        }
        assertFalse(card(Service.MUSE, screen).dim)
    }

    @Test
    fun `圏外では前の値のままにし、PC 停止中とは言わず、最終更新も進めない`() {
        val screen = screen(now = NOW + Duration.ofMinutes(50), result = FetchResult.FAILED)
        assertEquals("更新失敗(最終 9:00)", screen.header)
        assertTrue(screen.headerWarns)
        assertFalse(screen.opensSettings)
        assertEquals("53分前の値", card(Service.CLAUDE, screen).note)
        assertEquals("残り 72%", card(Service.CLAUDE, screen).rows.first().value)
    }

    @Test
    fun `更新が終わったら、値が同じでも終わったと分かるようにする`() {
        assertEquals("更新しました 9:00", screen(tap = Tap.DONE).header)
        assertEquals(screen().cards, screen(tap = Tap.DONE).cards)
        val failed = screen(result = FetchResult.FAILED, tap = Tap.DONE)
        assertEquals("更新失敗(最終 9:00)", failed.header)
        assertTrue(failed.headerWarns)
        assertEquals("失敗と ✓ を一緒に出さない", Tap.IDLE, failed.tap)
    }

    @Test
    fun `更新中は見出しだけを変え、値の古さはそのまま出す`() {
        val later = NOW + Duration.ofMinutes(10)
        for (result in listOf(FetchResult.OK, FetchResult.FAILED)) {
            val screen = screen(now = later, result = result, tap = Tap.REFRESHING)
            assertEquals("更新中…", screen.header)
            assertFalse(screen.headerWarns)
            assertEquals(screen(now = later).cards, screen.cards)
        }
        assertEquals("タップして設定", screen(usage = null, configured = false, fetchedAt = null, tap = Tap.REFRESHING).header)
        assertEquals("鍵が違います", screen(result = FetchResult.BAD_KEY, tap = Tap.REFRESHING).header)
    }

    @Test
    fun `最終更新が今日でなければ日付も出す`() {
        assertEquals("最終更新 1/10 9:00", screen(now = NOW + Duration.ofDays(1)).header)
    }

    @Test
    fun `届いていないサービスはそう出す`() {
        val screen = screen(Usage(NOW, null, emptyMap(), null))
        assertEquals(4, screen.cards.size)
        assertTrue(screen.cards.all { it.note == "まだ届いていません" && it.rows.isEmpty() && !it.noteWarns })
    }

    @Test
    fun `追加トークンは使用率がなければ棒を出さず、残りがなければ行ごと出さない`() {
        fun rows(left: Long?, used: Double?) =
            card(Service.MUSE, screen(mockUsage().let { it.copy(muse = it.muse!!.copy(extraTokensLeft = left, extraUsed = used)) })).rows
        assertNull(rows(2_000_000_000, null)[1].bar)
        assertEquals("残り 20億", rows(2_000_000_000, 0.0)[1].value)
        assertEquals("残り 1.9億", rows(199_999_999, 0.0)[1].value)
        assertEquals("残り 9999万", rows(99_999_999, 0.0)[1].value)
        assertEquals(1, rows(null, 0.0).size)
    }

    @Test
    fun `鍵違いと未設定は、設定を開かせる`() {
        val badKey = screen(result = FetchResult.BAD_KEY)
        assertEquals("鍵が違います", badKey.header)
        assertTrue(badKey.opensSettings && badKey.headerWarns && badKey.cards.isNotEmpty())
        val empty = screen(usage = null, configured = false, fetchedAt = null)
        assertEquals("タップして設定", empty.header)
        assertTrue(empty.opensSettings && empty.cards.isEmpty())
        assertEquals("読み込めません", screen(usage = null, fetchedAt = null, result = FetchResult.FAILED).header)
    }

    @Test
    fun `残り時間の端数`() {
        fun left(duration: Duration) = weekly(0.0, NOW + duration).bottomStart
        assertEquals("あと 1分未満(9:00)", left(Duration.ofSeconds(59)))
        assertEquals("あと 5分(9:05)", left(Duration.ofMinutes(5)))
        assertEquals("あと 3時間(12:00)", left(Duration.ofHours(3)))
        assertEquals("あと 15時間(1/11 0:00)", left(Duration.ofHours(15)))
        assertEquals("あと 2日(1/12 9:00)", left(Duration.ofDays(2)))
    }
}
