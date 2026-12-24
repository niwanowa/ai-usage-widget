package io.github.niwanowa.aiusage

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.time.Instant

internal const val FULL = """{"v":1,"now":"2030-01-10T00:00:00.000Z",
"pc":{"receivedAt":"2030-01-09T23:57:00.000Z","services":{
"claude":{"checkedAt":"2030-01-09T23:50:00.000Z","windows":[{"id":"5h","used":6.77,"resetsAt":null},{"id":"weekly","used":42,"resetsAt":"2030-01-14T05:00:00.000Z"}]}}},
"muse":{"receivedAt":"2030-01-09T23:00:00.000Z","used":4,"resetsAt":"2030-01-12T20:00:00.000Z","extraTokensLeft":2000000000,"extraUsed":null}}"""

internal class FakeConnection(url: URL, val status: Int, val body: String) : HttpURLConnection(url) {
    override fun connect() = Unit
    override fun disconnect() = Unit
    override fun usingProxy() = false
    override fun getResponseCode() = status
    override fun getInputStream() = body.byteInputStream()

    // 本物は、鍵のヘッダーを getRequestProperty で返さない
    val headers = mutableMapOf<String, String>()
    override fun setRequestProperty(key: String, value: String) {
        headers[key] = value
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class FetchTest {
    private val settings = Settings("https://example.com", "k".repeat(40))

    @Test
    fun `応答を読む`() {
        val usage = parseUsage(FULL)
        assertEquals(Instant.parse("2030-01-09T23:57:00Z"), usage.pcReceivedAt)
        assertEquals(setOf("claude"), usage.services.keys)
        assertEquals(UsageWindow("5h", 6.77, null), usage.services["claude"]!!.windows[0])
        assertEquals(2_000_000_000L, usage.muse!!.extraTokensLeft)
        assertNull(usage.muse.extraUsed)
    }

    @Test
    fun `まだ何も届いていない応答を読む`() {
        assertEquals(Usage(NOW, null, emptyMap(), null), parseUsage("""{"v":1,"now":"2030-01-10T00:00:00Z","pc":null,"muse":null}"""))
    }

    @Test
    fun `知らない版は読まない`() {
        assertThrows(IllegalArgumentException::class.java) { parseUsage(FULL.replace("\"v\":1", "\"v\":2")) }
    }

    @Test
    fun `鍵はヘッダーだけに入れ、転送先には送らない`() {
        lateinit var connection: FakeConnection
        val result = fetch(settings) { url -> FakeConnection(url, 200, FULL).also { connection = it } }
        assertEquals(FetchResult.OK to FULL, result)
        assertEquals("https://example.com/v1/usage", connection.url.toString())
        assertEquals(
            mapOf("Authorization" to "Bearer ${settings.key}", "User-Agent" to "ai-usage-widget/1.0"),
            connection.headers,
        )
        assertFalse(connection.instanceFollowRedirects)
    }

    @Test
    fun `失敗の種類を分ける`() {
        fun resultOf(status: Int, body: String = "") = fetch(settings) { FakeConnection(it, status, body) }
        assertEquals(FetchResult.BAD_KEY to null, resultOf(401))
        assertEquals(FetchResult.FAILED to null, resultOf(503))
        assertEquals(FetchResult.FAILED to null, resultOf(302))
        assertEquals(FetchResult.FAILED to null, resultOf(200, "<html>"))
        assertEquals(FetchResult.FAILED to null, fetch(settings) { throw IOException() })
    }

    @Test
    fun `https でなければ、つながずにやめる`() {
        val result = fetch(settings.copy(url = "http://example.com")) { throw AssertionError("つなごうとした") }
        assertEquals(FetchResult.FAILED to null, result)
    }

    @Test
    fun `大きすぎる応答は読まない`() {
        fun fetchPadded(length: Int) = fetch(settings) { FakeConnection(it, 200, FULL.padEnd(length)) }.first
        assertEquals(FetchResult.OK, fetchPadded(64 * 1024))
        assertEquals(FetchResult.FAILED, fetchPadded(64 * 1024 + 1))
    }

    @Test
    fun `設定の入力を確かめる`() {
        val key = "a".repeat(40)
        assertEquals(Settings("https://example.com", key), readSettings(" https://example.com/ ", " $key\n", null))
        assertNull(readSettings("http://example.com", key, null))
        assertNull(readSettings("https://example.com/path?key=1", key, null))
        assertNull(readSettings("https://example.com", "", null))
        assertNull(readSettings("https://example.com", "a b", null))
        assertNull(readSettings("https://example.com", "鍵", null))
        // 保存済みの鍵を、違う送信先に送らない
        val saved = Settings("https://example.com", key)
        assertEquals(saved, readSettings("https://example.com", "", saved))
        assertNull(readSettings("https://other.example", "", saved))
    }
}
