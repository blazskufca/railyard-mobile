package dev.blazskufca.railyard

import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.webkit.WebView
import androidx.activity.compose.setContent
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.core.view.children
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import androidx.webkit.WebViewFeature
import dev.blazskufca.railyard.bridge.KernelSpec
import dev.blazskufca.railyard.bridge.NativeBridge
import dev.blazskufca.railyard.bridge.NativeBridge.DisplayEvent
import dev.blazskufca.railyard.bridge.ShareSpec
import dev.blazskufca.railyard.service.DisplaySession
import dev.blazskufca.railyard.service.RailyardEngine
import dev.blazskufca.railyard.ui.DisplayScreen
import dev.blazskufca.railyard.ui.theme.RailyardTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.util.concurrent.LinkedBlockingQueue

/**
 * The way of a graphical program's windows to the Display tab, from BusyBox and without a program:
 * TestDebianDisplay in Go is the one with those.
 */
class DisplayTest {
    @get:Rule
    val linux = Linux()

    @get:Rule
    val folder = TemporaryFolder()

    @Test
    fun recordsGoBothWays() {
        val id = start()
        val events = LinkedBlockingQueue<Pair<DisplayEvent, String?>>()
        val others = checkNotNull(NativeBridge.listener)
        NativeBridge.listener = object : NativeBridge.Listener by others {
            override fun onDisplayEvent(kernelId: String, event: DisplayEvent, record: ByteArray?) {
                assertEquals(id, kernelId)
                events += event to record?.decodeToString()
            }
        }
        NativeBridge.openDisplay(id)
        // A record has its length before it, in four bytes.
        askToShow(id)
        val relay = "printf '\\003\\000\\000\\000abc'; head -c 8 > /tmp/record"
        linux.must(id, "(until /usr/bin/kwbox vsock open 0,1=$PORT -- sh -c \"$relay\"; do sleep 0.1; done 2> /dev/null &)")
        assertEquals(DisplayEvent.Wanted to null, events.next())
        assertEquals(DisplayEvent.Connected to null, events.next())
        assertEquals(DisplayEvent.Record to "abc", events.next())
        NativeBridge.sendDisplay(id, "back".encodeToByteArray())
        assertEquals(DisplayEvent.Closed to null, events.next())
        assertEquals("04 00 00 00 62 61 63 6b", linux.must(id, "od -An -tx1 /tmp/record"))
        NativeBridge.closeDisplay(id)
    }

    /** wland's two halves over all that is between them. They only understand each other if they are of one release. */
    @Test
    fun thePageAndTheRelayUnderstandEachOther() {
        assumeTrue(
            "WebView is new enough",
            WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER) &&
                WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_ARRAY_BUFFER),
        )
        val relay = folder.newFile("wlandr")
        InstrumentationRegistry.getInstrumentation().context.assets.open("wlandr").use { from ->
            relay.outputStream().use(from::copyTo)
        }
        val id = start { it.copy(shares = listOf(ShareSpec(folder.root.path, "/mnt/relay"))) }
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity {
                it.setContent {
                    RailyardTheme {
                        DisplayScreen(
                            session = RailyardEngine.display(id),
                            isRunning = true,
                            isVisible = true,
                            isFullscreen = false,
                            onToggleFullscreen = {},
                        )
                    }
                }
            }
            askToShow(id)
            linux.must(id, "cp /mnt/relay/wlandr /tmp && chmod +x /tmp/wlandr && mkdir -m 700 /tmp/run")
            linux.must(
                id,
                "(XDG_RUNTIME_DIR=/tmp/run /tmp/wlandr --link vsock:2:$PORT --profile session > /tmp/log 2>&1 &)",
            )
            // What it logs once it has understood the page's first record, which answers its own.
            val (log, status) = linux.run(
                id,
                "i=0; until grep -q \"viewer init'ed\" /tmp/log; do sleep 0.1; i=\$((i + 1)); [ \$i -lt 300 ] || break; done; " +
                    "cat /tmp/log; [ \$i -lt 300 ]",
            )
            assertEquals(log, 0, status)
        }
    }

    @Test
    fun aPageThatEndedComesBackOnceSomeoneLooks() {
        var isVisible by mutableStateOf(true)
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            fun page(): WebView? {
                var page: WebView? = null
                scenario.onActivity { page = it.window.decorView.findWebView() }
                return page
            }
            fun awaitPage(isThere: Boolean, other: WebView? = null): WebView? {
                val deadline = SystemClock.elapsedRealtime() + TIMEOUT
                while (SystemClock.elapsedRealtime() < deadline) {
                    val page = page()
                    if ((page != null) == isThere && (page == null || page !== other)) return page
                    Thread.sleep(50)
                }
                throw AssertionError(if (isThere) "No new page" else "The page is still there")
            }
            scenario.onActivity {
                it.setContent {
                    RailyardTheme {
                        DisplayScreen(
                            session = remember { DisplaySession("none") },
                            isRunning = true,
                            isVisible = isVisible,
                            isFullscreen = false,
                            onToggleFullscreen = {},
                        )
                    }
                }
            }
            val first = awaitPage(isThere = true)
            scenario.onActivity { first?.loadUrl("chrome://crash") }
            val second = awaitPage(isThere = true, other = first)

            scenario.onActivity { isVisible = false }
            scenario.onActivity { second?.loadUrl("chrome://crash") }
            awaitPage(isThere = false)
            Thread.sleep(2500)
            assertNull("a page that nobody looks at", page())
            scenario.onActivity { isVisible = true }
            awaitPage(isThere = true)
        }
    }

    private fun View.findWebView(): WebView? = when (this) {
        is WebView -> this
        is ViewGroup -> children.firstNotNullOfOrNull { it.findWebView() }
        else -> null
    }

    private fun start(change: (KernelSpec) -> KernelSpec = { it }): String =
        linux.create("draws", change).id.also(linux::start)

    /** As the command `wland` does for the first program of a user. */
    private fun askToShow(id: String) {
        linux.must(id, "/usr/bin/kwbox vsock open 1=1027 -- echo $PORT")
    }

    private companion object {
        const val PORT = 65536
    }
}
