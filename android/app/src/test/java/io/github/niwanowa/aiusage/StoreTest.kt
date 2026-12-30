package io.github.niwanowa.aiusage

import android.annotation.SuppressLint
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProviderInfo
import android.content.ComponentName
import android.content.Context
import android.net.ConnectivityManager
import android.os.Bundle
import android.util.SizeF
import android.view.View
import android.view.ViewGroup
import androidx.work.impl.WorkManagerImpl
import java.io.InputStream
import java.io.OutputStream
import java.security.Key
import java.security.KeyStoreSpi
import java.security.Provider
import java.security.SecureRandom
import java.security.Security
import java.security.cert.Certificate
import java.security.spec.AlgorithmParameterSpec
import java.time.Instant
import java.util.Collections
import java.util.Date
import java.util.Enumeration
import java.util.concurrent.atomic.AtomicInteger
import javax.crypto.KeyGeneratorSpi
import javax.crypto.SecretKey
import javax.crypto.spec.SecretKeySpec
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

private var storedKey: SecretKey? = null

/** PC のテストには Android Keystore がないので、鍵を1本だけ持つ代わりを置く */
private class FakeProvider : Provider("AndroidKeyStore", 1.0, "") {
    init {
        put("KeyStore.AndroidKeyStore", FakeKeyStore::class.java.name)
        put("KeyGenerator.AES", FakeKeyGenerator::class.java.name)
    }
}

class FakeKeyGenerator : KeyGeneratorSpi() {
    override fun engineInit(random: SecureRandom?) = Unit
    override fun engineInit(params: AlgorithmParameterSpec?, random: SecureRandom?) = Unit
    override fun engineInit(keysize: Int, random: SecureRandom?) = Unit
    override fun engineGenerateKey() = SecretKeySpec(ByteArray(32).also(SecureRandom()::nextBytes), "AES").also { storedKey = it }
}

class FakeKeyStore : KeyStoreSpi() {
    override fun engineGetKey(alias: String?, password: CharArray?): Key? = storedKey
    override fun engineLoad(stream: InputStream?, password: CharArray?) = Unit
    override fun engineStore(stream: OutputStream?, password: CharArray?) = Unit
    override fun engineGetCertificateChain(alias: String?): Array<Certificate>? = null
    override fun engineGetCertificate(alias: String?): Certificate? = null
    override fun engineGetCreationDate(alias: String?): Date? = null
    override fun engineSetKeyEntry(alias: String?, key: Key?, password: CharArray?, chain: Array<out Certificate>?) = Unit
    override fun engineSetKeyEntry(alias: String?, key: ByteArray?, chain: Array<out Certificate>?) = Unit
    override fun engineSetCertificateEntry(alias: String?, cert: Certificate?) = Unit
    override fun engineDeleteEntry(alias: String?) = Unit
    override fun engineAliases(): Enumeration<String> = Collections.emptyEnumeration()
    override fun engineContainsAlias(alias: String?) = storedKey != null
    override fun engineSize() = 1
    override fun engineIsKeyEntry(alias: String?) = true
    override fun engineIsCertificateEntry(alias: String?) = false
    override fun engineGetCertificateAlias(cert: Certificate?): String? = null
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class StoreTest {
    private val context: Context = RuntimeEnvironment.getApplication()
    private val prefs = context.getSharedPreferences("store", Context.MODE_PRIVATE)
    private val settings = Settings("https://example.com", "secret-key")

    @Before
    fun setUp() {
        storedKey = null
        Security.addProvider(FakeProvider())
    }

    @After
    fun tearDown() {
        Security.removeProvider("AndroidKeyStore")
        tap.value = Tap.IDLE
    }

    /** WorkManager がないので、描画を WorkManager に任せていると失敗する */
    @SuppressLint("RestrictedApi")
    @Test
    fun `押されての更新の経過を、その場でホーム画面に描く`() = runBlocking {
        WorkManagerImpl.setDelegate(null)
        Store(context).settings = settings
        Store(context).saveUsage(FULL, Instant.now())
        val manager = AppWidgetManager.getInstance(context)
        val id = 1
        shadowOf(manager).addBoundWidget(id, AppWidgetProviderInfo().apply { provider = ComponentName(context, UsageWidgetReceiver::class.java) })
        manager.updateAppWidgetOptions(id, Bundle().apply {
            putParcelableArrayList(AppWidgetManager.OPTION_APPWIDGET_SIZES, arrayListOf(SizeF(401f, 707f)))
        })
        fun names(view: View): List<String> = listOfNotNull(view.contentDescription?.toString()) +
            ((view as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { names(g.getChildAt(it)) } } ?: emptyList())
        fun shown() = names(shadowOf(manager).getViewFor(id)).single { it.startsWith("更新") }

        val seen = mutableListOf<String>()
        val job = launch { refreshByTap(context) { FetchResult.OK.also { seen += shown() } } }
        withTimeout(10_000) {
            tap.first { it == Tap.DONE }
            while (shown() == "更新中") delay(20)
        }
        seen += shown()
        job.join()
        seen += shown()
        assertEquals(listOf("更新中", "更新しました", "更新"), seen)
    }

    @Test
    fun `設定を暗号化して保存し、読み戻す`() {
        Store(context).settings = settings
        assertEquals(settings, Store(context).settings)
        val saved = prefs.all.values.joinToString()
        assertFalse(saved.contains("example.com") || saved.contains("secret-key"))
    }

    @Test
    fun `保存した設定が壊れていたら、未設定として扱う`() {
        Store(context).settings = settings
        val good = prefs.getString("key", null)!!
        for (broken in listOf("", "AAAA", "base64 ではない", good.dropLast(8), good.reversed())) {
            prefs.edit().putString("key", broken).commit()
            assertNull(broken, Store(context).settings)
        }
    }

    @Test
    fun `Keystore の鍵がなくなったら、未設定として扱う`() {
        Store(context).settings = settings
        storedKey = null
        assertNull(Store(context).settings)
    }

    @Test
    fun `設定を変えたら、前の使用量を消す`() {
        val store = Store(context)
        val json = """{"v":1,"now":"2030-01-10T00:00:00Z","pc":null,"muse":null}"""
        store.saveUsage(json, NOW)
        assertEquals(NOW, store.fetchedAt)
        store.saveFailure(FetchResult.FAILED)
        assertEquals("失敗しても前の値を残す", Usage(NOW, null, emptyMap(), null), store.usage)
        store.settings = settings
        assertNull(store.usage)
        assertNull(store.fetchedAt)
        assertEquals(FetchResult.OK, store.result)
    }

    @Test
    fun `更新が重なっても、通信は1つずつ行う`() {
        Store(context).settings = settings
        val running = AtomicInteger()
        val calls = AtomicInteger()
        val results = runBlocking {
            List(3) {
                async(Dispatchers.Default) {
                    refresh(context) { url ->
                        calls.incrementAndGet()
                        assertEquals("同時に通信している数", 1, running.incrementAndGet())
                        Thread.sleep(100)
                        running.decrementAndGet()
                        FakeConnection(url, 200, FULL)
                    }
                }
            }.awaitAll()
        }
        assertEquals(List(3) { FetchResult.OK }, results)
        assertEquals(3, calls.get())
    }

    @Test
    fun `圏外なら通信せず、前の値を残す`() {
        val store = Store(context)
        store.settings = settings
        store.saveUsage("""{"v":1,"now":"2030-01-10T00:00:00Z","pc":null,"muse":null}""", NOW)
        shadowOf(context.getSystemService(ConnectivityManager::class.java)).setDefaultNetworkActive(false)
        shadowOf(context.getSystemService(ConnectivityManager::class.java)).setActiveNetworkInfo(null)
        val before = Instant.now()
        assertEquals(FetchResult.FAILED, runBlocking { refresh(context) })
        assertEquals(NOW, store.fetchedAt)
        assertEquals(FetchResult.FAILED, store.result)
        assertFalse("描き直しの合図を出す", redrawnAt.value < before)
    }
}
