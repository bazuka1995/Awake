package dev.awake

import android.app.Application
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.Signature
import android.content.pm.SigningInfo
import android.graphics.Bitmap
import android.os.Bundle
import android.os.Looper
import android.view.MotionEvent
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.sameerasw.island.sdk.*
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowBinder
import org.robolectric.shadows.ShadowSigningInfo

private const val ISLAND = "com.sameerasw.island"
private const val ESSENTIALS = "com.sameerasw.essentials"

/** The connection to the Island, with a pretend one on the other end. */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = Application::class)
class IslandServiceTest {
    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val published = mutableListOf<DecodedPayload>()
    private val requests = mutableListOf<Pair<String, String>>()
    private val island = object : IIslandHost.Stub() {
        override fun publish(schema: Int, json: String, assets: Bundle) { published += IslandCodec.decode(schema, json, assets)!! }
        override fun request(itemKey: String, type: String, args: Bundle) { requests += itemKey to type }
        override fun snapshot(itemKey: String, bitmap: Bitmap) {}
    }
    private val looking = Island.Content(R.drawable.ic_eye, "Looking", "Screen kept on", "Looking", keepOn = false, eyes = true, rotation = "Auto-rotate")

    private fun install(name: String, uid: Int) {
        val signing = Shadow.newInstanceOf(SigningInfo::class.java)
        Shadow.extract<ShadowSigningInfo>(signing).setSignatures(arrayOf(Signature("abcd")))
        shadowOf(context.packageManager).installPackage(PackageInfo().apply { packageName = name; signingInfo = signing })
        shadowOf(context.packageManager).setPackagesForUid(uid, name)
    }

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()
    private fun connect() = IIslandProvider.Stub.asInterface(Robolectric.buildService(IslandService::class.java).create().get().onBind(Intent()))
    private fun attach(p: IIslandProvider, host: String = ISLAND) { p.attach(island, HostInfo(host).toBundle()); idle() }
    private fun allowed(): IIslandProvider = connect().also { ShadowBinder.setCallingUid(20001); assertTrue(it.grantHost()); attach(it) }
    private fun set(change: (Settings) -> Settings) { SettingsStore.update(change); idle() }
    private val items get() = published.last().payload.items

    @Before fun start() {
        SettingsStore.init(context)
        SettingsStore.update { Settings(islandEnabled = true, automationToken = it.automationToken) }
        Island.clear()
    }
    @After fun reset() { ShadowBinder.reset(); Island.clear() }

    /** What Tasker Island Integration got wrong: the Island app has another name than Essentials. */
    @Test fun theIslandAppGetsThePillsOnceAllowed() {
        install(ISLAND, 20001)
        val provider = connect()
        ShadowBinder.setCallingUid(20001)
        Island.show(looking, null)
        attach(provider); assertTrue("nothing before it's allowed", published.isEmpty())
        assertTrue(provider.grantHost()); assertTrue(provider.isHostAuthorized)
        attach(provider)
        val pill = items.single()
        assertEquals(Island.MAIN, pill.key)
        assertNotNull(published.last().assets[pill.compact.single().iconId])
        assertNotNull("can be expanded", pill.expanded)
        // Every touch is answered, or the Island opens the app instead.
        provider.onSurfaceTouch(Island.MAIN, MotionEvent.obtain(0, 0, MotionEvent.ACTION_DOWN, 1f, 1f, 0))
        assertEquals(listOf(Island.MAIN to HostRequestType.KEEP_ALIVE), requests)
    }

    @Test fun essentialsWithTheIslandStillInItWorksToo() {
        install(ESSENTIALS, 20001)
        val provider = connect(); ShadowBinder.setCallingUid(20001)
        assertTrue(provider.grantHost()); Island.show(looking, null); attach(provider, ESSENTIALS)
        assertEquals(1, items.size)
    }

    @Test fun otherAppsGetNothing() {
        install("com.example.other", 20002)
        val provider = connect(); ShadowBinder.setCallingUid(20002)
        Island.show(looking, null)
        assertFalse(provider.grantHost()); attach(provider, "com.example.other")
        assertTrue(published.isEmpty())
    }

    @Test fun pillsFollowWhatHappensAndTheSettings() {
        install(ISLAND, 20001); allowed()
        assertTrue("Awake isn't running", items.isEmpty())
        Island.show(looking, null); idle()
        assertEquals(1, items.single().compact.size)
        set { it.copy(islandIconOnly = false) }
        assertEquals("Looking", items.single().compact.last().text)
        // Caffeinate's own pill in its place; with just icons it still says when it ends.
        set { it.copy(islandIconOnly = true) }
        Island.show(null, Island.Caffeinate(true, "4:52 pm", 30)); idle()
        assertEquals(Island.CAFFEINATE, items.single().key)
        assertEquals("4:52 pm", items.single().compact.last().text)
        set { it.copy(islandEnabled = false) }
        assertTrue("switched off", items.isEmpty())
        set { it.copy(islandEnabled = true) }
        assertEquals(1, items.size)
        Island.clear(); idle()
        assertTrue("Awake stopped", items.isEmpty())
    }

    @Test fun theChipGetsBlackIcons() {
        install(ISLAND, 20001); allowed()
        Island.show(looking, null); idle()
        fun colours() = published.last().assets.values.single().let { b -> (0 until 96 * 96).map { b.getPixel(it % 96, it / 96) }.filter { it ushr 24 == 255 }.toSet() }
        val before = published.size
        assertFalse(android.graphics.Color.BLACK in colours())
        set { it.copy(islandChip = true) }
        assertEquals("sent again", before + 1, published.size)
        assertFalse(android.graphics.Color.WHITE in colours())
    }

    @Test fun buttonsDoWhatTheySay() {
        assertEquals(listOf("keep_on", "eyes", "rotate", "all_off"), Island.page(Island.Shown(looking), Island.MAIN)!!.buttons.map { it.id })
        Island.press(context, "keep_on"); assertTrue(SettingsStore.value.keepOn)
        Island.press(context, "timer_30"); assertEquals(30, SettingsStore.value.timerMinutes); assertTrue(SettingsStore.value.timerEndsAt > 0)
        val on = Island.page(Island.Shown(caffeinate = Island.Caffeinate(true, "4:52 pm", 30)), Island.CAFFEINATE)!!
        assertEquals(listOf("timer_30"), on.buttons.filter { it.on }.map { it.id })
        Island.press(context, "caf_off"); assertFalse(SettingsStore.value.keepOn)
        val rotation = SettingsStore.value.rotation
        Island.press(context, "rotate"); assertNotEquals(rotation, SettingsStore.value.rotation)
        // Eyes without the camera: Awake opens to ask, and nothing is switched on yet.
        assertTrue(Island.press(context, "eyes")); assertFalse(SettingsStore.value.faceMode)
        assertEquals(MainActivity::class.java.name, shadowOf(context).nextStartedActivity.let { it.component!!.className })
        SettingsStore.update { it.copy(islandEnabled = false, keepOn = false) }
        Island.press(context, "keep_on"); assertFalse("not while it's off", SettingsStore.value.keepOn)
    }

    @Test fun theLinkGoesByTheIslandAppOnceItIsThere() {
        assertEquals(Island.Link.NOT_INSTALLED, Island.link(context))
        install(ESSENTIALS, 20002)
        connect().let { ShadowBinder.setCallingUid(20002); assertTrue(it.grantHost()) }
        assertEquals(Island.Link.CONNECTED, Island.link(context))
        // Essentials passed its Island on to an app of its own: what Essentials was allowed says nothing any more.
        install(ISLAND, 20001)
        assertEquals(Island.Link.NOT_ALLOWED, Island.link(context))
        connect().let { ShadowBinder.setCallingUid(20001); assertTrue(it.grantHost()) }
        assertEquals(Island.Link.CONNECTED, Island.link(context))
    }

    @Test fun whatTaskerNeededIsForgotten() {
        val sp = context.getSharedPreferences("awake", 0)
        val backup = org.json.JSONObject(SettingsStore.export()).apply {
            getJSONObject("settings").put("islandToken", org.json.JSONObject().put("t", "s").put("v", "secret"))
        }
        assertTrue(SettingsStore.import(context, backup.toString()))
        assertFalse(sp.contains("islandToken")); assertTrue(SettingsStore.value.islandEnabled)
    }
}
