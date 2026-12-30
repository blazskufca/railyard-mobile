package dev.blazskufca.railyard.ui

import android.annotation.SuppressLint
import android.content.Context
import android.net.Uri
import android.text.InputType
import android.view.MotionEvent
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.net.toUri
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.webkit.JavaScriptReplyProxy
import androidx.webkit.WebMessageCompat
import androidx.webkit.WebViewAssetLoader
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import dev.blazskufca.railyard.R
import dev.blazskufca.railyard.service.DisplaySession
import kotlinx.coroutines.delay
import kotlin.time.Duration.Companion.seconds

private val PAGE_RETRY = 1.seconds

/**
 * The windows of a kernel's graphical programs. They are drawn by a page in the app's assets, with
 * wland (https://github.com/pithings/wland), which is a Wayland compositor for browsers.
 *
 * @param isVisible false while the screen stays ready beside another one
 */
@Composable
fun DisplayScreen(
    session: DisplaySession,
    isRunning: Boolean,
    isVisible: Boolean,
    isFullscreen: Boolean,
    onToggleFullscreen: () -> Unit,
) {
    // A WebView takes a while to make and much memory, so not before someone looks.
    var wasVisible by remember(isRunning) { mutableStateOf(false) }
    if (isVisible) wasVisible = true

    if (!isRunning || !wasVisible) {
        CenteredMessage("No display yet", "Start the kernel to run graphical programs.")
        return
    }
    if (!DisplayView.isSupported) {
        CenteredMessage(
            title = "WebView is too old",
            text = "Update “Android System WebView” in the Play Store to see graphical programs.",
        )
        return
    }

    val keyboard = rememberKeyboardInset()
    val settledKeyboard by rememberSettledHeight(keyboard, isVisible)
    var keyBarHeight by remember { mutableIntStateOf(0) }
    var view by remember { mutableStateOf<DisplayView?>(null) }
    LaunchedEffect(isVisible, view) {
        if (isVisible) view?.requestFocus() else view?.leave()
    }

    Box(Modifier.fillMaxSize()) {
        // Android may end the process that draws the page, to have its memory. A new view gets the
        // windows again, as the programs are not in there. It comes once someone looks, and not at
        // once, as Android would only end one after the other while there is no memory.
        var isGone by remember { mutableStateOf(false) }
        if (isGone) {
            LaunchedEffect(isVisible) {
                if (isVisible) {
                    delay(PAGE_RETRY)
                    isGone = false
                }
            }
        } else {
            AndroidView(
                factory = { context -> DisplayView(context, session, onGone = { isGone = true }).also { view = it } },
                onRelease = {
                    if (view === it) view = null
                    it.release()
                },
                modifier = Modifier
                    .fillMaxSize()
                    .padding(bottom = with(LocalDensity.current) { (keyBarHeight + settledKeyboard).toDp() }),
            )
        }
        KeyBar(
            keysPerRow = 9,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .onSizeChanged { keyBarHeight = it.height }
                .offset { IntOffset(0, -keyboard.value.height) },
        ) {
            TextKey("Esc") { view?.press("Escape") }
            TextKey("Tab") { view?.press("Tab") }
            val isCtrlOn = view?.isCtrlOn == true
            TextKey("Ctrl", isOn = isCtrlOn) { view?.isCtrlOn = !isCtrlOn }
            TextKey("←") { view?.press("ArrowLeft") }
            TextKey("↓") { view?.press("ArrowDown") }
            TextKey("↑") { view?.press("ArrowUp") }
            TextKey("→") { view?.press("ArrowRight") }
            val isKeyboardShown = settledKeyboard > 0
            IconKey(
                icon = R.drawable.ic_keyboard,
                description = if (isKeyboardShown) "Hide keyboard" else "Show keyboard",
                isOn = isKeyboardShown,
            ) {
                if (isKeyboardShown) view?.hideKeyboard() else view?.showKeyboard()
            }
            IconKey(
                icon = if (isFullscreen) R.drawable.ic_fullscreen_exit else R.drawable.ic_fullscreen,
                description = if (isFullscreen) "Leave fullscreen" else "Fullscreen",
                isOn = isFullscreen,
                onClick = onToggleFullscreen,
            )
        }
    }
}

/**
 * Runs assets/display/index.html. The page and the app talk through one channel: records of wland's
 * protocol are byte arrays, and everything else is a word or two.
 */
@SuppressLint("SetJavaScriptEnabled", "ViewConstructor", "RequiresFeature") // isSupported checks the features
private class DisplayView(context: Context, private val session: DisplaySession, onGone: () -> Unit) :
    WebView(context), DisplaySession.Viewer {

    private var page: JavaScriptReplyProxy? = null
    private var ctrl by mutableStateOf(false)

    init {
        layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        setBackgroundColor(android.graphics.Color.TRANSPARENT)
        settings.javaScriptEnabled = true
        settings.allowFileAccess = false
        settings.allowContentAccess = false
        webViewClient = PageClient(context, onGone)
        WebViewCompat.addWebMessageListener(this, "railyard", setOf(ORIGIN)) { _, message, _, _, reply ->
            page = reply
            onPageMessage(message)
        }
        loadUrl("$ORIGIN/assets/display/index.html")
    }

    private fun onPageMessage(message: WebMessageCompat) {
        if (message.type == WebMessageCompat.TYPE_ARRAY_BUFFER) {
            session.send(message.arrayBuffer)
            return
        }
        when (message.data) {
            "open" -> session.open(this)
            "ctrl-used" -> ctrl = false
            "typing" -> ViewCompat.getWindowInsetsController(this)?.show(WindowInsetsCompat.Type.ime())
        }
    }

    override fun onConnected() = tell("connected")
    override fun onClosed() = tell("closed")
    override fun onRecord(record: ByteArray) {
        page?.postMessage(record)
    }

    /** Presses a key, named as in KeyboardEvent.code. */
    fun press(code: String) = tell("press $code")

    /** Whether Ctrl is held for the next key. */
    var isCtrlOn: Boolean
        get() = ctrl
        set(value) {
            ctrl = value
            tell(if (value) "ctrl on" else "ctrl off")
        }

    /** The page answers with "typing" once it has something that takes text. */
    fun showKeyboard() {
        requestFocus()
        tell("type")
    }

    /** Lets another screen have the keys. */
    fun leave() {
        hideKeyboard()
        clearFocus()
    }

    fun hideKeyboard() {
        ViewCompat.getWindowInsetsController(this)?.hide(WindowInsetsCompat.Type.ime())
    }

    /** Drags belong to the programs. Without this they open the list of kernels. */
    @SuppressLint("ClickableViewAccessibility") // the page handles the clicks
    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_DOWN) parent.requestDisallowInterceptTouchEvent(true)
        return super.onTouchEvent(event)
    }

    /** Asks for a plain keyboard, whose every key counts at once: no suggestions, no capitals. */
    override fun onCreateInputConnection(outAttrs: EditorInfo): InputConnection? =
        super.onCreateInputConnection(outAttrs).also {
            outAttrs.inputType = InputType.TYPE_CLASS_TEXT or
                InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        }

    private fun tell(message: String) {
        page?.postMessage(message)
    }

    fun release() {
        session.close(this)
        page = null
        destroy()
    }

    /** Serves the app's assets and nothing else, so the page cannot reach the network. */
    private class PageClient(context: Context, private val onGone: () -> Unit) : WebViewClient() {
        private val assets = WebViewAssetLoader.Builder()
            .addPathHandler("/assets/", WebViewAssetLoader.AssetsPathHandler(context))
            .build()

        override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse =
            assets.shouldInterceptRequest(request.url) ?: WebResourceResponse(null, null, null)

        override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest) =
            !request.url.isPage()

        /** Without this the app would end too, and the kernels with it. */
        override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
            onGone()
            return true
        }

        private fun Uri.isPage() = host == ORIGIN.toUri().host
    }

    companion object {
        private const val ORIGIN = "https://${WebViewAssetLoader.DEFAULT_DOMAIN}"

        val isSupported
            get() = WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER) &&
                WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_ARRAY_BUFFER)
    }
}
