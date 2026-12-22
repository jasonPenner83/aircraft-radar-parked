package com.jason.truckbrowser

import android.annotation.SuppressLint
import android.app.Activity
import android.app.ActivityOptions
import android.app.AlertDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.text.TextUtils
import android.util.TypedValue
import android.view.Display
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.webkit.CookieManager
import android.webkit.PermissionRequest
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.GridLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import org.json.JSONArray
import org.json.JSONObject
import rikka.shizuku.Shizuku
import java.util.concurrent.Executors

/**
 * Truck Browser. One activity that works the same on the phone and on the car screen (Android Auto
 * parked app). Pages run in Android System WebView, which is Chrome's engine, with the phone's own
 * Widevine. Sign in on the phone first: both screens share the same cookies.
 */
class MainActivity : Activity() {
    private val main = Handler(Looper.getMainLooper())
    private val background = Executors.newSingleThreadExecutor()
    private val speedThread = Executors.newSingleThreadExecutor()
    private val prefs by lazy { getSharedPreferences("browser", MODE_PRIVATE) }

    private lateinit var root: FrameLayout
    private lateinit var column: LinearLayout
    private lateinit var bar: LinearLayout
    private lateinit var address: EditText
    private lateinit var desktopButton: TextView
    private lateinit var starButton: TextView
    private lateinit var keyboardButton: TextView
    private lateinit var web: WebView
    private lateinit var home: ScrollView
    private lateinit var videoHolder: FrameLayout
    private lateinit var message: TextView
    private lateinit var cover: TextView
    private lateinit var keyboard: CarKeyboard

    private var videoCallback: WebChromeClient.CustomViewCallback? = null
    private var mobileAgent = ""
    private var clearHistoryOnLoad = false
    private var resumed = false
    private var speedBusy = false
    private var movingReadings = 0
    private var driving = false
    private var swipeStart = -1f

    /** Read from WebView's network thread. */
    @Volatile private var screenInfo = "{}"

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        keyboard = CarKeyboard(this)
        buildViews()
        onBackInvokedDispatcher.registerOnBackInvokedCallback(0) { goBack() }
        val lastPage = savedInstanceState?.getString(LAST_PAGE)
        if (lastPage != null) open(lastPage) else if (!openShared(intent)) showHome()
    }

    /** Android can restart the activity, for example when it moves to another screen. */
    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        if (home.visibility != View.VISIBLE) outState.putString(LAST_PAGE, web.url)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        openShared(intent)
    }

    /** Opens a link shared from another app. */
    private fun openShared(intent: Intent?): Boolean {
        if (intent?.action != Intent.ACTION_SEND) return false
        val url = intent.getStringExtra(Intent.EXTRA_TEXT)?.split(Regex("\\s+"))
            ?.firstOrNull { it.startsWith("https://") || it.startsWith("http://") } ?: return false
        open(url)
        return true
    }

    override fun onResume() {
        super.onResume()
        resumed = true
        applyBars()
        main.post(speedTick)
        main.post(keyboardTick)
    }

    override fun onPause() {
        super.onPause()
        resumed = false
        main.removeCallbacks(speedTick)
        main.removeCallbacks(keyboardTick)
        CookieManager.getInstance().flush() // keep sign-ins if Android kills the app
    }

    override fun onDestroy() {
        super.onDestroy()
        main.removeCallbacksAndMessages(null)
        background.shutdownNow()
        speedThread.shutdownNow()
        root.removeAllViews()
        web.destroy()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        // The app moved between the phone and the truck, or the phone turned.
        applyBars()
        if (!onCarScreen()) keyboard.hide()
        if (home.visibility == View.VISIBLE) fillHome()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) applyBars()
    }

    private fun onCarScreen() = display?.let { it.displayId != Display.DEFAULT_DISPLAY } ?: false

    /** Hiding the system bars is what removes the Android Auto bar. The phone keeps its bars. */
    private fun applyBars() {
        keyboardButton.visibility = if (onCarScreen()) View.VISIBLE else View.GONE
        val c = window.insetsController ?: return
        if (onCarScreen() || videoCallback != null) {
            c.systemBarsBehavior = WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            c.hide(WindowInsets.Type.systemBars())
        } else {
            c.show(WindowInsets.Type.systemBars())
        }
    }

    // ---- Views -------------------------------------------------------------------------------

    private fun dp(v: Int) =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), resources.displayMetrics).toInt()

    private fun rounded(color: Int, radius: Int) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = dp(radius).toFloat()
    }

    private fun buildViews() {
        root = FrameLayout(this).apply { setBackgroundColor(BACKGROUND) }

        address = EditText(this).apply {
            setSingleLine()
            hint = "Search or type an address"
            setTextColor(Color.WHITE)
            setHintTextColor(0xFF8A9BB2.toInt())
            textSize = 16f
            background = rounded(0xFF1B2636.toInt(), 20)
            setPadding(dp(14), 0, dp(14), 0)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            imeOptions = EditorInfo.IME_ACTION_GO
            setSelectAllOnFocus(true)
            importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO // passwords are only for the page's own fields
            setOnEditorActionListener { _, _, event ->
                if (event == null || event.action == KeyEvent.ACTION_DOWN) go(text.toString())
                true
            }
        }
        desktopButton = barButton("Desktop") { toggleDesktop() }
        starButton = barButton("☆") { toggleBookmark() }
        keyboardButton = barButton("⌨") { keyboard.toggle() }
        bar = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(0xFF0E1622.toInt())
            setPadding(dp(4), dp(4), dp(12), dp(4))
            addView(barButton("‹") { goBack() })
            addView(barButton("⌂") { showHome() })
            addView(barButton("↻") { web.reload() })
            addView(address, LinearLayout.LayoutParams(0, dp(42), 1f))
            addView(starButton)
            addView(desktopButton)
            addView(keyboardButton)
            addView(barButton("⤢") { hideBar() })
        }

        web = WebView(this)
        setUpWeb()
        home = ScrollView(this).apply { setBackgroundColor(BACKGROUND) }
        val pages = FrameLayout(this).apply {
            addView(web, FrameLayout.LayoutParams(-1, -1))
            addView(home, FrameLayout.LayoutParams(-1, -1))
        }
        column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            isFocusableInTouchMode = true // takes focus instead of the address box, which would open the keyboard
            addView(bar, LinearLayout.LayoutParams(-1, -2))
            addView(pages, LinearLayout.LayoutParams(-1, 0, 1f))
        }
        videoHolder = FrameLayout(this).apply {
            setBackgroundColor(Color.BLACK)
            visibility = View.GONE
        }
        message = TextView(this).apply {
            setTextColor(Color.WHITE)
            textSize = 15f
            background = rounded(0xF0223148.toInt(), 18)
            setPadding(dp(16), dp(10), dp(16), dp(10))
            visibility = View.GONE
        }
        cover = TextView(this).apply {
            setBackgroundColor(Color.BLACK)
            setTextColor(Color.WHITE)
            textSize = 22f
            gravity = Gravity.CENTER
            isClickable = true // touches don't reach the page underneath
            visibility = View.GONE
        }
        root.addView(column, FrameLayout.LayoutParams(-1, -1))
        root.addView(videoHolder, FrameLayout.LayoutParams(-1, -1))
        root.addView(message, FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL)
            .apply { setMargins(dp(20), 0, dp(20), dp(20)) })
        root.addView(cover, FrameLayout.LayoutParams(-1, -1))
        root.setOnApplyWindowInsetsListener { v, insets ->
            val i = if (videoCallback != null) android.graphics.Insets.NONE else insets.getInsets(
                WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout() or WindowInsets.Type.ime())
            v.setPadding(i.left, i.top, i.right, i.bottom)
            WindowInsets.CONSUMED
        }
        setContentView(root)
    }

    private fun barButton(label: String, onClick: () -> Unit) = TextView(this).apply {
        text = label
        textSize = if (label.length > 1) 14f else 24f
        setTextColor(Color.WHITE)
        gravity = Gravity.CENTER
        minWidth = dp(46)
        setPadding(dp(6), 0, dp(6), 0)
        layoutParams = LinearLayout.LayoutParams(-2, dp(46))
        setOnClickListener { onClick() }
    }

    private fun hideBar() {
        bar.visibility = View.GONE
        say("Swipe down from the top edge to bring the bar back")
    }

    /** With the bar hidden, a swipe down from the top edge brings it back. */
    override fun dispatchTouchEvent(e: MotionEvent): Boolean {
        if (bar.visibility != View.VISIBLE && videoCallback == null) {
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> swipeStart = if (e.y < dp(32)) e.y else -1f
                MotionEvent.ACTION_MOVE -> if (swipeStart >= 0 && e.y - swipeStart > dp(40)) {
                    swipeStart = -1f
                    bar.visibility = View.VISIBLE
                }
            }
        }
        return super.dispatchTouchEvent(e)
    }

    // ---- Start page --------------------------------------------------------------------------

    private fun showHome() {
        leaveVideo()
        web.stopLoading()
        web.loadUrl("about:blank") // stops anything still playing
        clearHistoryOnLoad = true
        fillHome()
        home.visibility = View.VISIBLE
        bar.visibility = View.VISIBLE
        address.setText("")
        address.clearFocus()
        keyboard.hide()
        updateButtons(null)
    }

    private fun fillHome() {
        val grid = GridLayout(this).apply {
            columnCount = maxOf(2, resources.displayMetrics.widthPixels / dp(190))
            setPadding(dp(10), dp(10), dp(10), dp(10))
        }
        fun tile(title: String, detail: String, color: Int, onLong: (() -> Unit)? = null, onClick: () -> Unit) {
            grid.addView(LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_VERTICAL
                background = rounded(color, 12)
                setPadding(dp(14), dp(8), dp(14), dp(8))
                addView(TextView(context).apply {
                    text = title
                    textSize = 19f
                    setTextColor(Color.WHITE)
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                })
                addView(TextView(context).apply {
                    text = detail
                    textSize = 13f
                    setTextColor(0xCCFFFFFF.toInt())
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                })
                setOnClickListener { onClick() }
                if (onLong != null) setOnLongClickListener { onLong(); true }
            }, GridLayout.LayoutParams().apply {
                width = 0
                height = dp(84)
                columnSpec = GridLayout.spec(GridLayout.UNDEFINED, 1f)
                setMargins(dp(5), dp(5), dp(5), dp(5))
            })
        }
        tile("Netflix", "website", 0xFF8C1118.toInt()) { open("https://www.netflix.com/browse") }
        tile("TSN", "website", 0xFF1D3F7A.toInt()) { open("https://www.tsn.ca/") }
        for ((name, pkg) in APPS) {
            if (packageManager.getLaunchIntentForPackage(pkg) != null) {
                tile("$name app", "open on this screen", 0xFF2A3547.toInt()) { openApp(name, pkg) }
            }
        }
        val marks = bookmarks()
        for (i in 0 until marks.length()) {
            val mark = marks.getJSONObject(i)
            val url = mark.getString("url")
            tile(mark.getString("title"), hostOf(url), 0xFF1F4A45.toInt(), onLong = {
                removeBookmark(url)
                fillHome()
                say("Bookmark removed")
            }) { open(url) }
        }
        tile("Screen check", "will protected video show?", 0xFF4A3A1A.toInt()) { openCheck() }
        tile("Update", "you have 1.${Updater.installedVersion(this)}", 0xFF2A3547.toInt()) { checkForUpdate() }
        home.removeAllViews()
        home.addView(grid)
    }

    /**
     * Opens the real app on the screen this browser is on. Android and Android Auto decide whether
     * that's allowed, and the app decides what it shows there.
     */
    private fun openApp(name: String, pkg: String) {
        val intent = packageManager.getLaunchIntentForPackage(pkg) ?: return say("$name isn't installed")
        val options = ActivityOptions.makeBasic()
        display?.let { options.launchDisplayId = it.displayId }
        try {
            startActivity(intent, options.toBundle())
        } catch (e: Exception) {
            say("Android didn't allow $name on this screen: ${e.message}")
        }
    }

    private fun openCheck() {
        screenInfo = ScreenInfo.json(this, display)
        open(CHECK_PAGE)
    }

    // ---- Browsing ----------------------------------------------------------------------------

    private fun go(text: String) {
        val t = text.trim()
        if (t.isEmpty()) return
        val url = when {
            t.startsWith("http://") || t.startsWith("https://") -> t
            !t.contains(' ') && Regex("""^(localhost|[\w-]+(\.[\w-]+)+)(:\d+)?([/?#].*)?$""").matches(t) -> {
                // Bare IP addresses are nearly always home devices without https.
                val ip = Regex("""^\d{1,3}(\.\d{1,3}){3}([:/?#].*)?$""").matches(t)
                (if (ip) "http://" else "https://") + t
            }
            else -> "https://www.google.com/search?q=" + Uri.encode(t)
        }
        open(url)
    }

    private fun open(url: String) {
        home.visibility = View.GONE
        address.clearFocus()
        keyboard.hide()
        web.requestFocus()
        applyAgent(url)
        web.loadUrl(url)
    }

    private fun goBack() {
        when {
            videoCallback != null -> leaveVideo()
            keyboard.isShowing -> keyboard.hide()
            home.visibility == View.VISIBLE -> moveTaskToBack(true)
            hasPageBehind() -> web.goBack()
            else -> showHome()
        }
    }

    /** The start page leaves an empty page at the bottom of the history; don't go back to that. */
    private fun hasPageBehind(): Boolean {
        val history = web.copyBackForwardList()
        val previous = history.currentIndex - 1
        return previous >= 0 && history.getItemAtIndex(previous).url != "about:blank"
    }

    private fun hostOf(url: String?) = url?.let { Uri.parse(it).host }.orEmpty().removePrefix("www.")

    /** Desktop site is remembered per site, like Chrome does. */
    private fun wantsDesktop(url: String?) = prefs.getBoolean("desktop:" + hostOf(url), false)

    private fun applyAgent(url: String?) {
        val desktop = wantsDesktop(url)
        val chrome = Regex("""Chrome/[\d.]+""").find(mobileAgent)?.value ?: "Chrome/140.0.0.0"
        // The same string Chrome for Android sends when "Desktop site" is ticked.
        val agent = if (desktop) "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) $chrome Safari/537.36"
            else mobileAgent
        if (web.settings.userAgentString != agent) web.settings.userAgentString = agent
    }

    private fun toggleDesktop() {
        val url = web.url
        val host = hostOf(url)
        if (home.visibility == View.VISIBLE || host.isEmpty()) return say("Open a site first")
        val desktop = !wantsDesktop(url)
        prefs.edit().putBoolean("desktop:$host", desktop).apply()
        applyAgent(url)
        web.loadUrl(url!!)
        say(if (desktop) "Desktop site on for $host" else "Mobile site on for $host")
    }

    private fun updateButtons(url: String?) {
        desktopButton.setTextColor(if (wantsDesktop(url)) ACCENT else Color.WHITE)
        starButton.text = if (url != null && isBookmarked(url)) "★" else "☆"
    }

    private fun bookmarks() =
        runCatching { JSONArray(prefs.getString("bookmarks", "[]")) }.getOrDefault(JSONArray())

    private fun isBookmarked(url: String): Boolean {
        val marks = bookmarks()
        return (0 until marks.length()).any { marks.getJSONObject(it).getString("url") == url }
    }

    private fun removeBookmark(url: String) {
        val marks = bookmarks()
        val kept = JSONArray()
        for (i in 0 until marks.length()) {
            if (marks.getJSONObject(i).getString("url") != url) kept.put(marks.getJSONObject(i))
        }
        prefs.edit().putString("bookmarks", kept.toString()).apply()
    }

    private fun toggleBookmark() {
        val url = web.url
        if (home.visibility == View.VISIBLE || url == null || !url.startsWith("http")) return say("Open a site first")
        if (isBookmarked(url)) {
            removeBookmark(url)
            say("Bookmark removed")
        } else {
            val title = web.title?.takeIf { it.isNotBlank() } ?: hostOf(url)
            prefs.edit().putString("bookmarks",
                bookmarks().put(JSONObject().put("url", url).put("title", title)).toString()).apply()
            say("Added to the start page")
        }
        updateButtons(url)
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun setUpWeb() {
        web.setBackgroundColor(BACKGROUND)
        // The phone's password manager (Google's, if that's the one chosen) fills sign-in pages.
        web.importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_YES
        web.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            mediaPlaybackRequiresUserGesture = false
            useWideViewPort = true
            loadWithOverviewMode = true
            builtInZoomControls = true
            displayZoomControls = false
            allowFileAccess = false
            allowContentAccess = false
            mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
            mobileAgent = userAgentString
        }
        // Sign-in pages for streaming services run across several domains.
        CookieManager.getInstance().setAcceptThirdPartyCookies(web, true)
        web.webViewClient = Pages()
        web.webChromeClient = Chrome()
    }

    private inner class Pages : WebViewClient() {
        override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
            val uri = request.url
            if (uri.scheme == "http" || uri.scheme == "https") {
                if (request.isForMainFrame && !request.isRedirect) applyAgent(uri.toString())
                return false
            }
            if (!request.isForMainFrame) return true
            // "Open in app" links: stay in the browser when the page names a web address for that.
            val fallback = runCatching {
                Intent.parseUri(uri.toString(), Intent.URI_INTENT_SCHEME).getStringExtra("browser_fallback_url")
            }.getOrNull()
            if (fallback != null && fallback.startsWith("https://")) view.loadUrl(fallback)
            else say("This page wants to open an app. Use the app tile on the start page.")
            return true
        }

        override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
            if (request.url.host != CHECK_HOST) return null
            val name = request.url.lastPathSegment
            return when (name) {
                "info.json" -> WebResourceResponse("application/json", "utf-8", screenInfo.byteInputStream())
                "index.html" -> WebResourceResponse("text/html", "utf-8", assets.open("check/index.html"))
                "shaka-player.js" -> WebResourceResponse("text/javascript", "utf-8", assets.open("check/shaka-player.js"))
                else -> WebResourceResponse("text/plain", "utf-8", 404, "Not Found", null, "".byteInputStream())
            }
        }

        override fun onPageStarted(view: WebView, url: String, favicon: Bitmap?) = showAddress(url)

        override fun doUpdateVisitedHistory(view: WebView, url: String, isReload: Boolean) = showAddress(url)

        override fun onPageFinished(view: WebView, url: String) {
            if (clearHistoryOnLoad) {
                clearHistoryOnLoad = false
                view.clearHistory()
            }
        }

        override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
            if (request.isForMainFrame) say("Couldn't open the page: ${error.description}")
        }

        override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
            recreate() // the page crashed or ran out of memory: start clean instead of closing
            return true
        }
    }

    private fun showAddress(url: String) {
        if (home.visibility == View.VISIBLE || address.hasFocus()) return
        address.setText(when {
            url == "about:blank" -> ""
            url.startsWith(CHECK_PAGE) -> "Screen check"
            else -> url.removePrefix("https://") // plain http stays visible
        })
        updateButtons(url)
    }

    private inner class Chrome : WebChromeClient() {
        /** Sites may use the phone's Widevine. Camera, microphone and the rest stay off. */
        override fun onPermissionRequest(request: PermissionRequest) {
            val drm = PermissionRequest.RESOURCE_PROTECTED_MEDIA_ID
            if (request.origin.scheme == "https" && drm in request.resources) request.grant(arrayOf(drm))
            else request.deny()
        }

        override fun onShowCustomView(view: View, callback: CustomViewCallback) {
            if (videoCallback != null) return callback.onCustomViewHidden()
            videoCallback = callback
            videoHolder.addView(view, FrameLayout.LayoutParams(-1, -1))
            videoHolder.visibility = View.VISIBLE
            keyboard.hide()
            applyBars()
            root.requestApplyInsets()
        }

        override fun onHideCustomView() = leaveVideo()
    }

    private fun leaveVideo() {
        val callback = videoCallback ?: return
        videoCallback = null
        videoHolder.removeAllViews()
        videoHolder.visibility = View.GONE
        callback.onCustomViewHidden()
        applyBars()
        root.requestApplyInsets()
    }

    // ---- Car keyboard ------------------------------------------------------------------------

    private val keyboardTick = object : Runnable {
        override fun run() {
            if (!resumed) return
            if (onCarScreen() && !driving) keyboard.poll()
            // Shrink the page so the field being typed in stays above the keyboard.
            val covered = keyboard.coveredHeight
            if (column.paddingBottom != covered) column.setPadding(0, 0, 0, covered)
            main.postDelayed(this, 250)
        }
    }

    // ---- Driving cover -----------------------------------------------------------------------

    /**
     * Same rule as Nuvio and Aircraft Radar: only the truck's own speed (from aa-proxy on the Pi)
     * counts, and no reading means parked. The picture is covered; sound carries on.
     */
    private val speedTick = object : Runnable {
        override fun run() {
            if (!resumed) return
            if (!speedBusy) {
                speedBusy = true
                speedThread.execute {
                    val reading = TruckSpeed.read(applicationContext)
                    main.post {
                        speedBusy = false
                        onTruckSpeed(reading.kmh)
                    }
                }
            }
            main.postDelayed(this, 1000)
        }
    }

    private fun onTruckSpeed(kmh: Double) {
        if (kmh.isNaN() || kmh < STOPPED_KMH) movingReadings = 0
        else if (kmh > MOVING_KMH) movingReadings++
        val nowDriving = movingReadings >= 3
        if (nowDriving == driving) return
        driving = nowDriving
        if (driving) keyboard.hide()
        cover.text = "The truck is moving.\n\nThe picture comes back when you stop."
        cover.visibility = if (driving) View.VISIBLE else View.GONE
    }

    // ---- Messages and updates ----------------------------------------------------------------

    private val hideMessage = Runnable { message.visibility = View.GONE }

    private fun say(text: String) {
        message.text = text
        message.visibility = View.VISIBLE
        main.removeCallbacks(hideMessage)
        main.postDelayed(hideMessage, 3500)
    }

    private fun checkForUpdate() {
        say("Checking for updates…")
        val installed = Updater.installedVersion(this)
        background.execute {
            try {
                val release = Updater.latest()
                main.post {
                    if (isDestroyed) return@post
                    if (release.versionCode in 1..installed) return@post say("You have the latest build")
                    AlertDialog.Builder(this)
                        .setTitle("Update available")
                        .setMessage("Build 1.${release.versionCode} is ready (you have 1.$installed).")
                        .setPositiveButton("Install") { _, _ -> startInstall(release) }
                        .setNegativeButton("Later", null)
                        .show()
                }
            } catch (e: Exception) {
                main.post { say("Update check failed: ${e.message}") }
            }
        }
    }

    private fun startInstall(release: Updater.Release) {
        when (Updater.shizukuState()) {
            Updater.ShizukuState.NOT_RUNNING -> return say("Start Shizuku on the phone, then tap Update again")
            Updater.ShizukuState.NEEDS_PERMISSION -> {
                Shizuku.addRequestPermissionResultListener(object : Shizuku.OnRequestPermissionResultListener {
                    override fun onRequestPermissionResult(requestCode: Int, grantResult: Int) {
                        if (requestCode != Updater.SHIZUKU_REQUEST) return
                        Shizuku.removeRequestPermissionResultListener(this)
                        main.post {
                            if (grantResult == PackageManager.PERMISSION_GRANTED) startInstall(release)
                            else say("Shizuku permission denied")
                        }
                    }
                })
                runCatching { Shizuku.requestPermission(Updater.SHIZUKU_REQUEST) }
                    .onFailure { say("Couldn't ask Shizuku: ${it.message}") }
                return
            }
            Updater.ShizukuState.READY -> Unit
        }
        say("Downloading update…")
        background.execute {
            try {
                Updater.downloadAndInstall(this, release) { pct ->
                    if (pct % 10 == 0) main.post { say("Downloading $pct%") }
                }
                main.post { say("Installed. Reopen Truck Browser.") }
            } catch (e: Exception) {
                main.post { say("Update failed: ${e.message}") }
            }
        }
    }

    private companion object {
        const val BACKGROUND = 0xFF0B111B.toInt()
        const val ACCENT = 0xFF5BC0FF.toInt()
        const val LAST_PAGE = "lastPage"
        const val MOVING_KMH = 15.0
        const val STOPPED_KMH = 8.0

        /** Never leaves the phone: shouldInterceptRequest answers it. Google reserves it for this. */
        const val CHECK_HOST = "appassets.androidplatform.net"
        const val CHECK_PAGE = "https://$CHECK_HOST/check/index.html"

        val APPS = listOf("Netflix" to "com.netflix.mediaclient", "TSN" to "ca.tsn.mobile.android")
    }
}
