package ru.vladimirvovi.openwrtapp

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.GradientDrawable
import android.net.http.SslError
import android.os.Bundle
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.SslErrorHandler
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.Uri
import android.provider.Settings
import android.webkit.ValueCallback
import androidx.activity.result.contract.ActivityResultContracts
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.app.AppCompatDelegate
import androidx.webkit.WebSettingsCompat
import androidx.webkit.WebViewFeature
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.io.OutputStreamWriter
import java.net.CookieHandler
import java.net.CookieManager as NetCookieManager
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.cert.X509Certificate
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManager
import javax.net.ssl.X509TrustManager

class MainActivity : AppCompatActivity() {
    private var filePathCallback: ValueCallback<Array<Uri>>? = null
    private val fileChooserLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val cb = filePathCallback
        filePathCallback = null
        if (cb == null) return@registerForActivityResult
        if (result.resultCode == RESULT_OK) {
            val data = result.data
            val clipData = data?.clipData
            val singleUri = data?.data
            val uris: Array<Uri>? = when {
                clipData != null && clipData.itemCount > 0 -> {
                    Array(clipData.itemCount) { idx -> clipData.getItemAt(idx).uri }
                }
                singleUri != null -> arrayOf(singleUri)
                else -> WebChromeClient.FileChooserParams.parseResult(result.resultCode, data)
            }
            cb.onReceiveValue(uris)
        } else {
            cb.onReceiveValue(null)
        }
    }


    private lateinit var rootContainer: FrameLayout
    private lateinit var mainWebView: WebView
    private lateinit var luciOverlay: LinearLayout
    private lateinit var luciTitleView: TextView
    private lateinit var luciHostView: TextView
    private lateinit var luciWebView: WebView
    private var overlayModemNavContainer: LinearLayout? = null
    private var overlayBottomBar: LinearLayout? = null
    private var connectivityManager: ConnectivityManager? = null
    private var networkCallback: ConnectivityManager.NetworkCallback? = null
    private val overlayNavItems = mutableMapOf<String, Pair<ImageView, TextView>>()

    private val sshManager = SshManager()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    private var luciUser: String = "root"
    private var luciPass: String = ""
    private var luciEntryUrl: String = ""

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        AppCompatDelegate.setDefaultNightMode(AppCompatDelegate.MODE_NIGHT_YES)
        super.onCreate(savedInstanceState)
        trustAllCertificates()

        window.addFlags(WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS)
        window.statusBarColor = Color.BLACK
        window.navigationBarColor = Color.parseColor("#080B0F")

        rootContainer = FrameLayout(this)
        rootContainer.setBackgroundColor(Color.BLACK)
        setContentView(rootContainer)

        val cookieManager = CookieManager.getInstance()
        cookieManager.setAcceptCookie(true)

        mainWebView = WebView(this)
        mainWebView.setBackgroundColor(Color.BLACK)
        configureWebView(mainWebView, forceDarkPage = false)
        mainWebView.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean = false

            override fun onPageFinished(view: WebView?, url: String?) {
                super.onPageFinished(view, url)
                val ok = isWifiNetworkConnected()
                view?.evaluateJavascript(
                    "if(typeof window.onNativeWifiStateChanged==='function'){window.onNativeWifiStateChanged($ok);}else{var s=document.getElementById('wifi-offline-stub');if(s){if($ok)s.classList.add('hidden');else s.classList.remove('hidden');}}",
                    null
                )
            }

            @SuppressLint("WebViewClientOnReceivedSslError")
            override fun onReceivedSslError(view: WebView?, handler: SslErrorHandler?, error: SslError?) {
                handler?.proceed()
            }
        }
        mainWebView.addJavascriptInterface(RouterBridge(), "AndroidBridge")
        rootContainer.addView(
            mainWebView,
            FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        )

        setupLuciOverlay()
        registerWifiMonitor()

        mainWebView.loadUrl("file:///android_asset/index.html")

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (!isWifiNetworkConnected()) {
                    finish()
                    return
                }
                if (luciOverlay.visibility == View.VISIBLE) {
                    handleLuciOverlayBack()
                } else {
                    mainWebView.evaluateJavascript("if(window.handleAppBack){window.handleAppBack();}", null)
                }
            }
        })
    }

    @Suppress("DEPRECATION")
    private fun getDefaultGatewayIp(): String {
        val cm = connectivityManager ?: (getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager)?.also {
            connectivityManager = it
        } ?: return ""

        val candidateNetworks = mutableListOf<Network>()
        cm.activeNetwork?.let { candidateNetworks.add(it) }
        try {
            cm.allNetworks.forEach { net ->
                if (net !in candidateNetworks) {
                    val caps = cm.getNetworkCapabilities(net)
                    if (caps != null && (caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
                            caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET))
                    ) {
                        candidateNetworks.add(0, net)
                    } else {
                        candidateNetworks.add(net)
                    }
                }
            }
        } catch (_: Exception) {}

        for (net in candidateNetworks) {
            try {
                val lp = cm.getLinkProperties(net) ?: continue
                for (route in lp.routes) {
                    val gw = route.gateway?.hostAddress?.trim().orEmpty()
                    if (gw.isEmpty() || gw == "0.0.0.0" || gw == "::" || gw.startsWith("fe80:")) continue
                    val isDefault = try {
                        route.isDefaultRoute
                    } catch (_: Throwable) {
                        val dest = route.destination?.address?.hostAddress.orEmpty()
                        dest == "0.0.0.0" || dest == "::"
                    }
                    if (isDefault && !gw.contains(":")) {
                        return gw
                    }
                }
            } catch (_: Exception) {}
        }

        for (net in candidateNetworks) {
            try {
                val lp = cm.getLinkProperties(net) ?: continue
                for (la in lp.linkAddresses) {
                    val addr = la.address?.hostAddress?.trim().orEmpty()
                    if (addr.contains(".") && !addr.startsWith("127.") && !addr.startsWith("169.254.")) {
                        val parts = addr.split(".")
                        if (parts.size == 4) {
                            return "${parts[0]}.${parts[1]}.${parts[2]}.1"
                        }
                    }
                }
            } catch (_: Exception) {}
        }
        return ""
    }

    @Suppress("DEPRECATION")
    private fun isWifiNetworkConnected(): Boolean {
        val cm = connectivityManager ?: (getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager)?.also {
            connectivityManager = it
        } ?: return true
        val activeNetwork = cm.activeNetwork
        if (activeNetwork != null) {
            val caps = cm.getNetworkCapabilities(activeNetwork)
            if (caps != null && (caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
                    caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET))
            ) {
                return true
            }
        }
        return try {
            cm.allNetworks.any { net ->
                val c = cm.getNetworkCapabilities(net)
                val info = cm.getNetworkInfo(net)
                c != null && info != null && info.isConnected &&
                    (c.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
                        c.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET))
            }
        } catch (_: Exception) {
            false
        }
    }

    private fun notifyWebWifiState(connected: Boolean) {
        scope.launch(Dispatchers.Main) {
            if (!connected && ::luciOverlay.isInitialized && luciOverlay.visibility == View.VISIBLE) {
                closeLuciOverlay()
            }
            if (::mainWebView.isInitialized) {
                mainWebView.evaluateJavascript(
                    "if(typeof window.onNativeWifiStateChanged==='function'){window.onNativeWifiStateChanged($connected);}",
                    null
                )
            }
        }
    }

    private fun registerWifiMonitor() {
        val cm = (getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager) ?: return
        connectivityManager = cm
        val cb = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                notifyWebWifiState(isWifiNetworkConnected())
            }

            override fun onLost(network: Network) {
                notifyWebWifiState(isWifiNetworkConnected())
            }

            override fun onCapabilitiesChanged(network: Network, networkCapabilities: NetworkCapabilities) {
                val ok = networkCapabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
                    networkCapabilities.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)
                notifyWebWifiState(ok)
            }
        }
        networkCallback = cb
        try {
            cm.registerDefaultNetworkCallback(cb)
        } catch (_: Exception) {
            try {
                val req = NetworkRequest.Builder()
                    .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                    .build()
                cm.registerNetworkCallback(req, cb)
            } catch (_: Exception) {}
        }
    }

    override fun onResume() {
        super.onResume()
        mainWebView.onResume()
        if (luciOverlay.visibility == View.VISIBLE) {
            luciWebView.onResume()
        }
        val wifiOk = isWifiNetworkConnected()
        if (!wifiOk && luciOverlay.visibility == View.VISIBLE) {
            closeLuciOverlay()
        }
        mainWebView.evaluateJavascript(
            """(function(){
                if (typeof window.onNativeWifiStateChanged === 'function') {
                    try { window.onNativeWifiStateChanged($wifiOk); } catch(_){}
                }
                if ($wifiOk) {
                    if (typeof applyModemNavVisibility === 'function') { try { applyModemNavVisibility(); } catch(_){} }
                    if (typeof refreshCurrentTab === 'function') { try { refreshCurrentTab(); } catch(_){} }
                }
            })();""".trimIndent(),
            null
        )
    }

    override fun onDestroy() {
        try {
            networkCallback?.let { connectivityManager?.unregisterNetworkCallback(it) }
        } catch (_: Exception) {}
        super.onDestroy()
    }

    private fun handleLuciOverlayBack() {
        val currentUrl = (luciWebView.url ?: "").trimEnd('/')
        if (currentUrl.isEmpty() || currentUrl == "about:blank") {
            closeLuciOverlay()
            return
        }
        val stepBackJs = """
            (function(){
                window.__owrtSuppressNavRecord = true;
                setTimeout(function(){ window.__owrtSuppressNavRecord = false; }, 350);
                if (!window.__owrtNavStack) window.__owrtNavStack = [];
                var curKey = location.pathname + location.search + location.hash;
                var curTabIdx = (typeof getActiveLuciTabIndex === 'function') ? getActiveLuciTabIndex() : -1;
                while (window.__owrtNavStack.length > 0) {
                    var last = window.__owrtNavStack[window.__owrtNavStack.length - 1];
                    if (!last || (last.key === curKey && last.tabIdx === curTabIdx)) {
                        window.__owrtNavStack.pop();
                        continue;
                    }
                    if (last.tabIdx >= 0) {
                        var tabs = document.querySelectorAll('.tabs > li, .cbi-tabmenu > li, ul.tabs > li, ul.cbi-tabmenu > li');
                        if (last.tabIdx < tabs.length) {
                            var targetLi = tabs[last.tabIdx];
                            if (targetLi && document.contains(targetLi)) {
                                window.__owrtNavStack.pop();
                                var link = targetLi.querySelector('a,button') || targetLi;
                                link.click();
                                return 'STEP_TAB';
                            }
                        }
                    }
                    if (last.href && last.href !== location.href) {
                        window.__owrtNavStack.pop();
                        location.href = last.href;
                        return 'STEP_URL';
                    }
                    window.__owrtNavStack.pop();
                }
                return 'NONE';
            })();
        """.trimIndent()

        luciWebView.evaluateJavascript(stepBackJs) { result ->
            val cleanRes = result?.trim()?.trim('"') ?: "NONE"
            if (cleanRes == "STEP_TAB" || cleanRes == "STEP_URL") {
                luciWebView.postDelayed({ applyLuciDarkTheme(luciWebView) }, 180)
                return@evaluateJavascript
            }
            val entryClean = luciEntryUrl.trimEnd('/')
            if (currentUrl == entryClean) {
                closeLuciOverlay()
                return@evaluateJavascript
            }
            val list = luciWebView.copyBackForwardList()
            if (list.currentIndex > 0) {
                val prevUrl = list.getItemAtIndex(list.currentIndex - 1)?.url ?: ""
                if (prevUrl.isEmpty() || prevUrl == "about:blank") {
                    closeLuciOverlay()
                    return@evaluateJavascript
                }
                luciWebView.goBack()
            } else {
                closeLuciOverlay()
            }
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    @Suppress("DEPRECATION")
    private fun configureWebView(wv: WebView, forceDarkPage: Boolean) {
        CookieManager.getInstance().setAcceptThirdPartyCookies(wv, true)
        val s = wv.settings
        s.javaScriptEnabled = true
        s.domStorageEnabled = true
        s.databaseEnabled = true
        s.mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
        s.useWideViewPort = true
        s.loadWithOverviewMode = true
        s.builtInZoomControls = true
        s.displayZoomControls = false

        if (forceDarkPage) {
            if (WebViewFeature.isFeatureSupported(WebViewFeature.ALGORITHMIC_DARKENING)) {
                WebSettingsCompat.setAlgorithmicDarkeningAllowed(s, true)
            }
            if (WebViewFeature.isFeatureSupported(WebViewFeature.FORCE_DARK)) {
                WebSettingsCompat.setForceDark(s, WebSettings.FORCE_DARK_ON)
            }
            if (WebViewFeature.isFeatureSupported(WebViewFeature.FORCE_DARK_STRATEGY)) {
                WebSettingsCompat.setForceDarkStrategy(
                    s,
                    WebSettingsCompat.DARK_STRATEGY_PREFER_WEB_THEME_OVER_USER_AGENT_DARKENING
                )
            }
        }
        wv.webChromeClient = object : WebChromeClient() {
            override fun onShowFileChooser(
                webView: WebView?,
                callback: ValueCallback<Array<Uri>>?,
                fileChooserParams: FileChooserParams?
            ): Boolean {
                filePathCallback?.onReceiveValue(null)
                filePathCallback = callback
                val intent = try {
                    fileChooserParams?.createIntent()
                } catch (_: Exception) {
                    null
                } ?: Intent(Intent.ACTION_GET_CONTENT).apply {
                    addCategory(Intent.CATEGORY_OPENABLE)
                    type = "*/*"
                }
                val chooser = Intent.createChooser(intent, "Выберите файл")
                return try {
                    fileChooserLauncher.launch(chooser)
                    true
                } catch (_: Exception) {
                    filePathCallback = null
                    false
                }
            }
        }
    }

    private fun dp(value: Int): Int {
        return TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            value.toFloat(),
            resources.displayMetrics
        ).toInt()
    }

    private fun createTopBarIconDrawable(kind: String, colorInt: Int): BitmapDrawable {
        val sizePx = dp(24)
        val bmp = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        val scale = sizePx / 24f
        canvas.scale(scale, scale)

        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = colorInt
            style = Paint.Style.STROKE
            strokeWidth = 2.2f
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }

        when (kind) {
            "back" -> {
                val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = colorInt
                    style = Paint.Style.FILL
                }
                val p = Path().apply {
                    moveTo(20f, 11f)
                    lineTo(7.83f, 11f)
                    lineTo(13.42f, 5.41f)
                    lineTo(12f, 4f)
                    lineTo(4f, 12f)
                    lineTo(12f, 20f)
                    lineTo(13.41f, 18.59f)
                    lineTo(7.83f, 13f)
                    lineTo(20f, 13f)
                    close()
                }
                canvas.drawPath(p, fillPaint)
            }
            "settings" -> {
                val thinPaint = Paint(paint).apply {
                    strokeWidth = 1.5f
                }
                canvas.drawCircle(12f, 12f, 3.1f, thinPaint)
                val gearPaint = Paint(thinPaint).apply {
                    pathEffect = android.graphics.CornerPathEffect(1.8f)
                }
                val gearPath = Path()
                val teeth = 6
                val rOuter = 9.6f
                val rInner = 6.9f
                for (i in 0 until teeth) {
                    val baseDeg = i * 60f - 90f
                    val pts = arrayOf(
                        Pair(baseDeg - 16f, rInner),
                        Pair(baseDeg - 10f, rOuter),
                        Pair(baseDeg + 10f, rOuter),
                        Pair(baseDeg + 16f, rInner)
                    )
                    for ((deg, rad) in pts) {
                        val a = Math.toRadians(deg.toDouble())
                        val x = (12.0 + rad * Math.cos(a)).toFloat()
                        val y = (12.0 + rad * Math.sin(a)).toFloat()
                        if (i == 0 && deg == baseDeg - 16f) gearPath.moveTo(x, y) else gearPath.lineTo(x, y)
                    }
                }
                gearPath.close()
                canvas.drawPath(gearPath, gearPaint)
            }
            "logout" -> {
                val p1 = Path().apply {
                    moveTo(9f, 21f); lineTo(5f, 21f)
                    arcTo(RectF(3f, 17f, 7f, 21f), 90f, 90f, false)
                    lineTo(3f, 5f)
                    arcTo(RectF(3f, 3f, 7f, 7f), 180f, 90f, false)
                    lineTo(9f, 3f)
                }
                val p2 = Path().apply {
                    moveTo(16f, 17f); lineTo(21f, 12f); lineTo(16f, 7f)
                }
                canvas.drawPath(p1, paint)
                canvas.drawPath(p2, paint)
                canvas.drawLine(21f, 12f, 9f, 12f, paint)
            }
        }
        return BitmapDrawable(resources, bmp)
    }

    private fun createTabIconDrawable(tabKey: String, colorInt: Int): BitmapDrawable {
        val sizePx = dp(21)
        val bmp = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        val scale = sizePx / 24f
        canvas.scale(scale, scale)

        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = colorInt
            style = Paint.Style.STROKE
            strokeWidth = 2f
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }

        when (tabKey) {
            "overview" -> {
                canvas.drawRoundRect(RectF(3f, 3f, 10f, 10f), 1.5f, 1.5f, paint)
                canvas.drawRoundRect(RectF(14f, 3f, 21f, 10f), 1.5f, 1.5f, paint)
                canvas.drawRoundRect(RectF(3f, 14f, 10f, 21f), 1.5f, 1.5f, paint)
                canvas.drawRoundRect(RectF(14f, 14f, 21f, 21f), 1.5f, 1.5f, paint)
            }
            "services" -> {
                val p1 = Path().apply {
                    moveTo(12f, 2f); lineTo(2f, 7f); lineTo(12f, 12f); lineTo(22f, 7f); close()
                }
                val p2 = Path().apply {
                    moveTo(2f, 12f); lineTo(12f, 17f); lineTo(22f, 12f)
                }
                val p3 = Path().apply {
                    moveTo(2f, 17f); lineTo(12f, 22f); lineTo(22f, 17f)
                }
                canvas.drawPath(p1, paint)
                canvas.drawPath(p2, paint)
                canvas.drawPath(p3, paint)
            }
            "monitoring" -> {
                val p = Path().apply {
                    moveTo(3f, 12f); lineTo(7f, 12f); lineTo(10f, 5f); lineTo(14f, 19f); lineTo(17f, 12f); lineTo(21f, 12f)
                }
                canvas.drawPath(p, paint)
            }
            "clients" -> {
                val p1 = Path().apply {
                    moveTo(17f, 21f); lineTo(17f, 19f)
                    arcTo(RectF(9f, 15f, 17f, 23f), 0f, -90f, false)
                    lineTo(5f, 15f)
                    arcTo(RectF(1f, 15f, 9f, 23f), -90f, -90f, false)
                    lineTo(1f, 21f)
                }
                canvas.drawPath(p1, paint)
                canvas.drawCircle(9f, 7f, 4f, paint)
                val p2 = Path().apply {
                    moveTo(23f, 21f); lineTo(23f, 19f)
                    arcTo(RectF(15f, 15f, 23f, 23f), 0f, -65f, false)
                }
                val p3 = Path().apply {
                    arcTo(RectF(12f, 3f, 20f, 11f), -65f, 130f, false)
                }
                canvas.drawPath(p2, paint)
                canvas.drawPath(p3, paint)
            }
            "modem" -> {
                canvas.drawLine(4f, 20f, 4f, 15f, paint)
                canvas.drawLine(9f, 20f, 9f, 11f, paint)
                canvas.drawLine(14f, 20f, 14f, 7f, paint)
                canvas.drawLine(19f, 20f, 19f, 4f, paint)
            }
            "test" -> {
                val arcRect = RectF(3f, 3f, 21f, 21f)
                canvas.drawArc(arcRect, 140f, 260f, false, paint)
                canvas.drawLine(12f, 13f, 16.2f, 8.8f, paint)
                canvas.drawCircle(12f, 13f, 1.6f, paint)
            }
            "test" -> {
                canvas.drawLine(6f, 20f, 6f, 10f, paint)
                canvas.drawLine(12f, 20f, 12f, 14f, paint)
                canvas.drawLine(18f, 20f, 18f, 4f, paint)
            }
            "more" -> {
                canvas.drawCircle(12f, 5f, 1.5f, paint)
                canvas.drawCircle(12f, 12f, 1.5f, paint)
                canvas.drawCircle(12f, 19f, 1.5f, paint)
            }
        }
        return BitmapDrawable(resources, bmp)
    }

    private fun applyLuciDarkTheme(view: WebView?) {
        val js = """
            (function(){
                if(document.documentElement&&document.documentElement.hasAttribute('data-darkmode')){
                    document.documentElement.removeAttribute('data-darkmode');
                }
                var css = [
                    ':root{--background-color-delta-l-sign:1;--background-color-h:215;--background-color-s:28%;--background-color-l:8%;--text-color-delta-l-sign:-1;--text-color-h:0;--text-color-s:0%;--text-color-l:100%;--border-color-delta-l-sign:1;--primary-color-high:#4ce5b6;--primary-color-medium:#38b890;--primary-color-low:#268f6f;--on-primary-color:#000000;color-scheme:dark!important;}',
                    'html,body{background:#000000!important;background-color:#000000!important;background-image:none!important;color:#ffffff!important;color-scheme:dark!important;margin:0!important;padding:0!important;}',
                    'header,.navbar,#modemenu,.nav,.cbi-navigation,.cbi-navigation-step,footer,.footer{display:none!important;height:0!important;overflow:hidden!important;}',
                    '#maincontent,.main,.main-right,.container,#view{background:#000000!important;background-color:#000000!important;background-image:none!important;padding:14px 12px 28px!important;margin:0!important;max-width:100%!important;}',
                                        '.cbi-map,.cbi-section,.cbi-section-node,.cbi-value,fieldset,.panel,.card,.alert-message,[data-tab]{background:#0d1117!important;background-color:#0d1117!important;background-image:none!important;color:#ffffff!important;border:none!important;box-shadow:none!important;border-radius:14px!important;}',
                                                                                                    '.ifacebox,.ifacebox-head,.ifacebox-body,.ifacebadge,span.ifacebadge,div.ifacebadge,.td .ifacebadge,.tr .ifacebadge,.table .td .ifacebadge,.cbi-value-field .ifacebadge,.port,.network-status-table,.wifi-status-table,[data-widget],.cbi-value-field>div,.cbi-section-table-cell>div{background:#151c26!important;background-color:#151c26!important;background-image:none!important;color:#ffffff!important;border:none!important;box-shadow:none!important;border-radius:12px!important;}',
                    '.ifacebox-head{background:#1c2533!important;background-color:#1c2533!important;background-image:none!important;padding:6px 8px!important;margin-bottom:6px!important;}',
                    '.ifacebox-head.active{background:#4ce5b6!important;background-color:#4ce5b6!important;color:#000000!important;}',
                    '.ifacebox-head.active *{color:#000000!important;}',
                    'h1,h2,h3,h4,legend{color:#4ce5b6!important;font-weight:800!important;border:none!important;}',
                    'label,.cbi-value-title,.cbi-value-description,.cbi-section-descr,p,span,div,td,th,.td,.th,li,strong,small{color:#ffffff!important;border-color:transparent!important;}',
                    'a{color:#4ce5b6!important;text-decoration:none!important;}',
                    '.tabs,.cbi-tabmenu,ul.tabs,ul.cbi-tabmenu{background:#0d1117!important;background-color:#0d1117!important;background-image:none!important;border:none!important;border-radius:14px!important;padding:6px!important;display:flex!important;flex-wrap:wrap!important;gap:6px!important;margin:0 0 12px 0!important;}',
                    '.tabs>li,.cbi-tabmenu>li,.cbi-tab,.cbi-tab-disabled{background:#151c26!important;background-color:#151c26!important;background-image:none!important;border:none!important;border-radius:10px!important;margin:0!important;padding:0!important;}',
                    '.tabs>li>a,.cbi-tabmenu>li>a,.cbi-tab>a,.cbi-tab-disabled>a{background:transparent!important;color:#ffffff!important;border:none!important;padding:8px 12px!important;display:block!important;font-weight:700!important;}',
                    '.tabs>li.active,.cbi-tabmenu>li.cbi-tab,li.cbi-tab{background:#4ce5b6!important;background-color:#4ce5b6!important;}',
                    '.tabs>li.active>a,.cbi-tabmenu>li.cbi-tab>a,li.cbi-tab>a{color:#000000!important;font-weight:800!important;}',
                    '.cbi-dynlist,.cbi-dynlist>.item,.cbi-dynlist>.add-item,.cbi-dynlist>.add-item>input,.cbi-dynlist>.add-item>span,.cbi-dynlist>.add-item>div{background:#151c26!important;background-color:#151c26!important;background-image:none!important;color:#ffffff!important;border:none!important;box-shadow:none!important;}',
                    'input,select,textarea,.cbi-input-text,.cbi-input-select{background:#151c26!important;background-color:#151c26!important;background-image:none!important;color:#ffffff!important;color-scheme:dark!important;border:none!important;border-radius:10px!important;padding:10px 12px!important;min-height:44px!important;height:auto!important;}',
                    'select option{background:#0d1117!important;background-color:#0d1117!important;color:#ffffff!important;}',
                    '.cbi-page-actions{padding:12px!important;margin-top:12px!important;background:#0d1117!important;border-radius:14px!important;display:flex!important;flex-wrap:wrap!important;gap:8px!important;align-items:center!important;}',
                    '.cbi-page-actions .cbi-button-apply,.cbi-page-actions button.important{flex:1 1 100%!important;height:42px!important;min-height:42px!important;max-height:42px!important;}',
                    '.cbi-page-actions .cbi-button-save,.cbi-page-actions .cbi-button-reset{flex:1 1 calc(50% - 4px)!important;height:42px!important;min-height:42px!important;max-height:42px!important;}',
                    '.cbi-page-actions .cbi-dropdown{flex:1 1 100%!important;height:42px!important;min-height:42px!important;}',
                    '.cbi-dropdown{background:#151c26!important;background-color:#151c26!important;background-image:none!important;color:#ffffff!important;color-scheme:dark!important;border:none!important;border-radius:10px!important;box-shadow:none!important;}',
                    '.cbi-dropdown>ul,.cbi-dropdown>ul>li{background:#151c26!important;background-color:#151c26!important;background-image:none!important;color:#ffffff!important;border:none!important;box-shadow:none!important;}',
                    '.cbi-dropdown[open]>ul.dropdown{background:#0d1117!important;background-color:#0d1117!important;background-image:none!important;color:#ffffff!important;border:none!important;box-shadow:0 8px 24px rgba(0,0,0,0.85)!important;border-radius:10px!important;padding:4px!important;z-index:1100!important;}',
                    '.cbi-dropdown[open]>ul.dropdown>li{background:#151c26!important;background-color:#151c26!important;color:#ffffff!important;border-radius:8px!important;margin:2px 0!important;padding:8px 10px!important;}',
                    '.cbi-dropdown[open]>ul.dropdown>li:hover,.cbi-dropdown[open]>ul.dropdown>li.focus{background:#4ce5b6!important;background-color:#4ce5b6!important;color:#000000!important;}',
                    '.btn,button,input[type=button],input[type=submit],input[type=reset],.cbi-button,.cbi-button-add,.cbi-button-edit,.cbi-button-action,.cbi-button-neutral,.cbi-button-reload,.drag-handle{background:#151c26!important;background-color:#151c26!important;color:#ffffff!important;border:none!important;border-radius:10px!important;padding:9px 14px!important;font-weight:700!important;background-image:none!important;box-shadow:none!important;text-shadow:none!important;}',
                    '.cbi-button-add,.cbi-button-positive{background:rgba(76,229,182,0.18)!important;background-color:rgba(76,229,182,0.18)!important;color:#4ce5b6!important;}',
                    '.cbi-button-save{background:#1c2533!important;background-color:#1c2533!important;color:#4ce5b6!important;font-weight:800!important;}',
                    '.cbi-button-apply,button.important{background:#4ce5b6!important;background-color:#4ce5b6!important;color:#ffffff!important;font-weight:800!important;position:relative!important;overflow:visible!important;}',
                    '.cbi-button-apply *,.cbi-button-apply button,.cbi-button-apply .btn,.cbi-button-apply .cbi-button,button.important *,button.important button,button.important .btn{background:transparent!important;background-color:transparent!important;background-image:none!important;color:#ffffff!important;border:none!important;box-shadow:none!important;text-shadow:none!important;}',
                    'div.cbi-button-apply[open]>ul,div.cbi-button-apply[open]>ul.dropdown,.cbi-button-apply[open]>ul,.cbi-button-apply[open]>ul.dropdown,button.important[open]>ul{background:#151c26!important;background-color:#151c26!important;background-image:none!important;color:#ffffff!important;border:1px solid rgba(255,255,255,0.12)!important;border-radius:12px!important;padding:6px!important;box-shadow:0 12px 28px rgba(0,0,0,0.9)!important;z-index:2000!important;}',
                    'div.cbi-button-apply[open]>ul>li,div.cbi-button-apply[open]>ul.dropdown>li,.cbi-button-apply[open]>ul>li,.cbi-button-apply[open]>ul.dropdown>li,button.important[open]>ul>li{background:#1c2533!important;background-color:#1c2533!important;color:#ffffff!important;border:none!important;border-radius:8px!important;margin:3px 0!important;padding:11px 14px!important;font-size:14px!important;font-weight:700!important;}',
                    'div.cbi-button-apply[open]>ul>li *,.cbi-button-apply[open]>ul>li *,.cbi-button-apply[open]>ul.dropdown>li *,button.important[open]>ul>li *{color:#ffffff!important;background:transparent!important;}',
                    'div.cbi-button-apply[open]>ul>li:hover,div.cbi-button-apply[open]>ul>li.focus,.cbi-button-apply[open]>ul>li:hover,.cbi-button-apply[open]>ul>li.focus,.cbi-button-apply[open]>ul.dropdown>li:hover,.cbi-button-apply[open]>ul.dropdown>li.focus{background:#4ce5b6!important;background-color:#4ce5b6!important;color:#000000!important;}',
                    'div.cbi-button-apply[open]>ul>li:hover *,.cbi-button-apply[open]>ul>li:hover *,.cbi-button-apply[open]>ul>li.focus *,.cbi-button-apply[open]>ul.dropdown>li:hover *{color:#000000!important;}',
                    '.cbi-button-reset,.cbi-button-negative,.cbi-button-remove{background:rgba(255,92,92,0.2)!important;background-color:rgba(255,92,92,0.2)!important;color:#ff6b6b!important;}',
                    'ul.dropdown-menu,.dropdown-menu,.open>.dropdown-menu,.alert-message,.alert,#modal_overlay,.modal,.modal-dialog,.modal-content{background:#151c26!important;background-color:#151c26!important;background-image:none!important;color:#ffffff!important;border:none!important;border-radius:12px!important;}'
                ].join('');
                var st = document.getElementById('__owrt_force_dark');
                if(!st){
                    st = document.createElement('style');
                    st.id = '__owrt_force_dark';
                    (document.head || document.documentElement).appendChild(st);
                }
                if(st.textContent !== css){ st.textContent = css; }
                var hdrs = document.querySelectorAll('header,.navbar,footer,.footer');
                for(var h = 0; h < hdrs.length; h++){
                    hdrs[h].style.setProperty('display', 'none', 'important');
                }
                var allUls = document.querySelectorAll('ul');
                for(var u = 0; u < allUls.length; u++){
                    var txt = allUls[u].textContent || '';
                    if(txt.indexOf('Статус') !== -1 && txt.indexOf('Система') !== -1 && txt.indexOf('Службы') !== -1){
                        allUls[u].style.setProperty('display', 'none', 'important');
                        if(allUls[u].parentElement && allUls[u].parentElement.tagName !== 'BODY'){
                            allUls[u].parentElement.style.setProperty('display', 'none', 'important');
                        }
                    }
                }
                var divs = document.querySelectorAll('div,p,span,a');
                for(var d = 0; d < divs.length; d++){
                    var t = (divs[d].textContent || '').trim();
                    if((t.indexOf('Powered by LuCI') !== -1 && divs[d].children.length <= 3) || (t === 'Выйти' && divs[d].children.length === 0)){
                        divs[d].style.setProperty('display', 'none', 'important');
                    }
                }
                var applyEls = document.querySelectorAll('.cbi-page-actions .cbi-button-apply, .cbi-page-actions button.important');
                for(var a = 0; a < applyEls.length; a++){
                    var orig = applyEls[a];
                    if(orig.getAttribute('data-owrt-done') === '1') continue;
                    orig.setAttribute('data-owrt-done', '1');
                    var parentAct = orig.parentNode;
                    if(!parentAct) continue;
                    orig.style.setProperty('display', 'none', 'important');
                    var lis = orig.querySelectorAll('ul > li');

                    var wrap = document.createElement('div');
                    wrap.className = 'owrt-apply-wrap';
                    wrap.style.setProperty('display', 'flex', 'important');
                    wrap.style.setProperty('flex-direction', 'column', 'important');
                    wrap.style.setProperty('gap', '8px', 'important');
                    wrap.style.setProperty('width', '100%', 'important');
                    wrap.style.setProperty('flex', '1 1 100%', 'important');

                    var mainBtn = document.createElement('button');
                    mainBtn.type = 'button';
                    mainBtn.textContent = 'Сохранить и применить';
                    mainBtn.style.setProperty('background', '#4ce5b6', 'important');
                    mainBtn.style.setProperty('background-color', '#4ce5b6', 'important');
                    mainBtn.style.setProperty('color', '#ffffff', 'important');
                    mainBtn.style.setProperty('border', 'none', 'important');
                    mainBtn.style.setProperty('border-radius', '10px', 'important');
                    mainBtn.style.setProperty('height', '42px', 'important');
                    mainBtn.style.setProperty('width', '100%', 'important');
                    mainBtn.style.setProperty('font-weight', '800', 'important');
                    mainBtn.style.setProperty('font-size', '14px', 'important');
                    mainBtn.style.setProperty('padding', '0 14px', 'important');
                    (function(srcEl, firstLi){
                        mainBtn.addEventListener('click', function(ev){
                            ev.preventDefault();
                            ev.stopPropagation();
                            if(firstLi){ firstLi.click(); } else { srcEl.click(); }
                        });
                    })(orig, lis.length > 0 ? lis[0] : null);
                    wrap.appendChild(mainBtn);

                    var secBtn = document.createElement('button');
                    secBtn.type = 'button';
                    secBtn.textContent = 'Сохранить без проверки';
                    secBtn.style.setProperty('background', '#1c2533', 'important');
                    secBtn.style.setProperty('background-color', '#1c2533', 'important');
                    secBtn.style.setProperty('color', '#ffffff', 'important');
                    secBtn.style.setProperty('border', 'none', 'important');
                    secBtn.style.setProperty('border-radius', '10px', 'important');
                    secBtn.style.setProperty('height', '40px', 'important');
                    secBtn.style.setProperty('width', '100%', 'important');
                    secBtn.style.setProperty('font-weight', '700', 'important');
                    secBtn.style.setProperty('font-size', '13.5px', 'important');
                    secBtn.style.setProperty('padding', '0 14px', 'important');
                    (function(srcEl, secondLi){
                        secBtn.addEventListener('click', function(ev){
                            ev.preventDefault();
                            ev.stopPropagation();
                            if(secondLi){ secondLi.click(); } else { srcEl.click(); }
                        });
                    })(orig, lis.length > 1 ? lis[1] : null);
                    wrap.appendChild(secBtn);

                    var bottomRow = document.createElement('div');
                    bottomRow.style.setProperty('display', 'flex', 'important');
                    bottomRow.style.setProperty('flex-direction', 'row', 'important');
                    bottomRow.style.setProperty('gap', '8px', 'important');
                    bottomRow.style.setProperty('width', '100%', 'important');

                    var origSave = parentAct.querySelector('.cbi-button-save');
                    var origReset = parentAct.querySelector('.cbi-button-reset');

                    var saveBtn = document.createElement('button');
                    saveBtn.type = 'button';
                    saveBtn.textContent = 'Сохранить';
                    saveBtn.style.setProperty('background', '#151c26', 'important');
                    saveBtn.style.setProperty('background-color', '#151c26', 'important');
                    saveBtn.style.setProperty('color', '#ffffff', 'important');
                    saveBtn.style.setProperty('border', 'none', 'important');
                    saveBtn.style.setProperty('border-radius', '10px', 'important');
                    saveBtn.style.setProperty('height', '40px', 'important');
                    saveBtn.style.setProperty('flex', '1 1 0', 'important');
                    saveBtn.style.setProperty('width', '50%', 'important');
                    saveBtn.style.setProperty('font-weight', '700', 'important');
                    saveBtn.style.setProperty('font-size', '13.5px', 'important');
                    saveBtn.style.setProperty('padding', '0 10px', 'important');
                    saveBtn.addEventListener('click', function(ev){
                        ev.preventDefault();
                        ev.stopPropagation();
                        if(origSave){ origSave.click(); }
                    });

                    var resetBtn = document.createElement('button');
                    resetBtn.type = 'button';
                    resetBtn.textContent = 'Сбросить';
                    resetBtn.style.setProperty('background', 'rgba(255,92,92,0.2)', 'important');
                    resetBtn.style.setProperty('background-color', 'rgba(255,92,92,0.2)', 'important');
                    resetBtn.style.setProperty('color', '#ff6b6b', 'important');
                    resetBtn.style.setProperty('border', 'none', 'important');
                    resetBtn.style.setProperty('border-radius', '10px', 'important');
                    resetBtn.style.setProperty('height', '40px', 'important');
                    resetBtn.style.setProperty('flex', '1 1 0', 'important');
                    resetBtn.style.setProperty('width', '50%', 'important');
                    resetBtn.style.setProperty('font-weight', '700', 'important');
                    resetBtn.style.setProperty('font-size', '13.5px', 'important');
                    resetBtn.style.setProperty('padding', '0 10px', 'important');
                    resetBtn.addEventListener('click', function(ev){
                        ev.preventDefault();
                        ev.stopPropagation();
                        if(origReset){ origReset.click(); }
                    });

                    bottomRow.appendChild(saveBtn);
                    bottomRow.appendChild(resetBtn);
                    wrap.appendChild(bottomRow);

                    var otherBtns = parentAct.querySelectorAll('button,input[type=button],input[type=submit],input[type=reset],.cbi-button,.cbi-dropdown');
                    for(var k = 0; k < otherBtns.length; k++){
                        if(otherBtns[k].closest('.owrt-apply-wrap')) continue;
                        otherBtns[k].style.setProperty('display', 'none', 'important');
                    }

                    parentAct.appendChild(wrap);
                }
                if(!window.showCenterNotice){
                    window.showCenterNotice = function(msg, isErr){
                        var old = document.getElementById('__owrt_luci_center_notice');
                        if(old) old.remove();
                        var wrap = document.createElement('div');
                        wrap.id = '__owrt_luci_center_notice';
                        wrap.style.cssText = 'position:fixed;inset:0;z-index:99999;display:flex;align-items:center;justify-content:center;padding:24px;pointer-events:none;';
                        var col = isErr ? '#ff5c5c' : '#4ce5b6';
                        var ico = isErr
                            ? '<svg width="26" height="26" viewBox="0 0 24 24" fill="none" stroke="#ffffff" stroke-width="2.6" stroke-linecap="round" stroke-linejoin="round"><line x1="18" y1="6" x2="6" y2="18"/><line x1="6" y1="6" x2="18" y2="18"/></svg>'
                            : '<svg width="26" height="26" viewBox="0 0 24 24" fill="none" stroke="#ffffff" stroke-width="2.6" stroke-linecap="round" stroke-linejoin="round"><polyline points="20 6 9 17 4 12"/></svg>';
                        wrap.innerHTML = '<div style="pointer-events:auto;background:#1c1d20;border-radius:20px;padding:20px 22px;max-width:300px;width:100%;text-align:center;box-shadow:0 16px 40px rgba(0,0,0,0.85);display:flex;flex-direction:column;align-items:center;gap:12px;">'
                            + '<div style="width:46px;height:46px;border-radius:14px;background:' + col + ';display:flex;align-items:center;justify-content:center;">' + ico + '</div>'
                            + '<div style="color:#ffffff;font-size:15px;font-weight:700;line-height:1.35;">' + String(msg || '') + '</div>'
                            + '</div>';
                        document.body.appendChild(wrap);
                        clearTimeout(window.__luciNoticeTimer);
                        window.__luciNoticeTimer = setTimeout(function(){
                            var el = document.getElementById('__owrt_luci_center_notice');
                            if(el) el.remove();
                        }, 1600);
                    };
                }
                if(!window.__owrtNavHooked){
                    window.__owrtNavHooked = true;
                    window.__owrtNavStack = window.__owrtNavStack || [];
                    window.getActiveLuciTabIndex = function(){
                        var tabs = document.querySelectorAll('.tabs > li, .cbi-tabmenu > li, ul.tabs > li, ul.cbi-tabmenu > li');
                        for(var i = 0; i < tabs.length; i++){
                            if(tabs[i].classList.contains('active') || tabs[i].classList.contains('cbi-tab')){
                                return i;
                            }
                        }
                        return -1;
                    };
                    var recordCurrentNavState = function(){
                        if(window.__owrtSuppressNavRecord) return;
                        var curKey = location.pathname + location.search + location.hash;
                        var idx = window.getActiveLuciTabIndex();
                        var activeLi = null;
                        var tabs = document.querySelectorAll('.tabs > li, .cbi-tabmenu > li, ul.tabs > li, ul.cbi-tabmenu > li');
                        if(idx >= 0 && idx < tabs.length) activeLi = tabs[idx];
                        var last = window.__owrtNavStack.length > 0 ? window.__owrtNavStack[window.__owrtNavStack.length - 1] : null;
                        if(!last || last.key !== curKey || last.tabIdx !== idx){
                            window.__owrtNavStack.push({ key: curKey, href: location.href, tabIdx: idx, tabEl: activeLi });
                            if(window.__owrtNavStack.length > 40) window.__owrtNavStack.shift();
                        }
                    };
                    recordCurrentNavState();
                    document.addEventListener('click', function(ev){
                        if(window.__owrtSuppressNavRecord) return;
                        var t = ev.target && ev.target.closest ? ev.target.closest('.tabs > li, .cbi-tabmenu > li, ul.tabs > li, ul.cbi-tabmenu > li, a[href]') : null;
                        if(!t) return;
                        recordCurrentNavState();
                        setTimeout(function(){
                            if(!window.__owrtSuppressNavRecord) recordCurrentNavState();
                            if(typeof applyLuciDarkTheme === 'function') applyLuciDarkTheme(document.defaultView);
                        }, 140);
                    }, true);
                    window.addEventListener('hashchange', function(){ recordCurrentNavState(); });
                    window.addEventListener('popstate', function(){ recordCurrentNavState(); });
                }
            })();
        """.trimIndent()
        view?.evaluateJavascript(js, null)
    }

    private fun updateOverlayNavHighlight(activeTab: String) {
        val activeColor = Color.parseColor("#4CE5B6")
        val inactiveColor = Color.parseColor("#CBD5E1")
        overlayNavItems.forEach { (key, pair) ->
            val color = if (key == activeTab) activeColor else inactiveColor
            pair.first.setImageDrawable(createTabIconDrawable(key, color))
            pair.second.setTextColor(color)
        }
    }

    private fun switchToTabFromOverlay(tabName: String) {
        closeLuciOverlay()
        if (tabName == "monitoring") {
            mainWebView.evaluateJavascript("if(window.openLuciPage){window.openLuciPage('/cgi-bin/luci/admin/status/realtime', 'Мониторинг');}", null)
        } else {
            mainWebView.evaluateJavascript("if(window.switchTab){window.switchTab('$tabName');}", null)
        }
    }

    private fun setupLuciOverlay() {
        luciOverlay = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.BLACK)
            visibility = View.GONE
        }

        val topBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setBackgroundColor(Color.BLACK)
            setPadding(dp(16), dp(12), dp(16), dp(12))
            gravity = Gravity.CENTER_VERTICAL
        }

        val darkBtnBg = {
            GradientDrawable().apply {
                setColor(Color.parseColor("#151C26"))
                cornerRadius = dp(11).toFloat()
            }
        }

        val backBtn = ImageView(this).apply {
            setImageDrawable(createTopBarIconDrawable("back", Color.WHITE))
            scaleType = ImageView.ScaleType.CENTER
            background = null
            layoutParams = LinearLayout.LayoutParams(dp(38), dp(38)).apply {
                marginEnd = dp(8)
            }
            setOnClickListener { handleLuciOverlayBack() }
        }

        val titleWrap = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = dp(10)
            }
        }

        luciTitleView = TextView(this).apply {
            text = "Панель LuCI"
            setTextColor(Color.WHITE)
            textSize = 16f
            setTypeface(null, Typeface.BOLD)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }

        luciHostView = TextView(this).apply {
            text = "http://192.168.1.1"
            setTextColor(Color.parseColor("#4CE5B6"))
            textSize = 12f
            setTypeface(null, Typeface.BOLD)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }

        titleWrap.addView(luciTitleView)
        titleWrap.addView(luciHostView)

        val settingsBtn = ImageView(this).apply {
            setImageDrawable(createTopBarIconDrawable("settings", Color.WHITE))
            scaleType = ImageView.ScaleType.CENTER
            background = null
            layoutParams = LinearLayout.LayoutParams(dp(38), dp(38)).apply {
                marginEnd = dp(6)
            }
            setOnClickListener {
                closeLuciOverlay()
                mainWebView.evaluateJavascript("if(window.openAppSettings){window.openAppSettings();}", null)
            }
        }

        val logoutBtn = ImageView(this).apply {
            setImageDrawable(createTopBarIconDrawable("logout", Color.parseColor("#FF5C5C")))
            scaleType = ImageView.ScaleType.CENTER
            background = null
            layoutParams = LinearLayout.LayoutParams(dp(38), dp(38))
            setOnClickListener {
                closeLuciOverlay()
                mainWebView.evaluateJavascript("if(window.logout){window.logout();}", null)
            }
        }

        topBar.addView(backBtn)
        topBar.addView(titleWrap)

        luciWebView = WebView(this)
        luciWebView.setBackgroundColor(Color.BLACK)
        configureWebView(luciWebView, forceDarkPage = true)
        luciWebView.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean = false

            @SuppressLint("WebViewClientOnReceivedSslError")
            override fun onReceivedSslError(view: WebView?, handler: SslErrorHandler?, error: SslError?) {
                handler?.proceed()
            }

            override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                super.onPageStarted(view, url, favicon)
                applyLuciDarkTheme(view)
            }

            override fun onPageCommitVisible(view: WebView?, url: String?) {
                super.onPageCommitVisible(view, url)
                applyLuciDarkTheme(view)
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                super.onPageFinished(view, url)
                applyLuciDarkTheme(view)
                view?.postDelayed({ applyLuciDarkTheme(view) }, 300)
                view?.postDelayed({ applyLuciDarkTheme(view) }, 900)

                val uEsc = JSONObject.quote(luciUser)
                val pEsc = JSONObject.quote(luciPass)
                val autoLoginJs = """
                    (function() {
                        var inputs = document.getElementsByTagName('input');
                        var u = null, p = null;
                        for (var i = 0; i < inputs.length; i++) {
                            if (inputs[i].name === 'luci_username') u = inputs[i];
                            if (inputs[i].name === 'luci_password') p = inputs[i];
                        }
                        if (u && p && !window.__luciSubmitted) {
                            window.__luciSubmitted = true;
                            u.value = $uEsc;
                            p.value = $pEsc;
                            var f = p.closest('form');
                            if (f) f.submit();
                        }
                    })();
                """.trimIndent()
                view?.evaluateJavascript(autoLoginJs, null)
            }
        }

        val bottomBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setBackgroundColor(Color.parseColor("#080B0F"))
            setPadding(dp(4), dp(8), dp(4), dp(12))
            weightSum = 5f
        }
        overlayBottomBar = bottomBar

        val tabs = listOf(
            "Обзор" to "overview",
            "Сервисы" to "services",
            "Мониторинг" to "monitoring",
            "Тест" to "test",
            "Модем" to "modem"
        )

        overlayNavItems.clear()
        val defaultColor = Color.parseColor("#CBD5E1")
        tabs.forEach { (label, tabKey) ->
            val itemContainer = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                setPadding(dp(1), dp(4), dp(1), dp(4))
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                setOnClickListener { switchToTabFromOverlay(tabKey) }
            }

            val iconView = ImageView(this).apply {
                setImageDrawable(createTabIconDrawable(tabKey, defaultColor))
                layoutParams = LinearLayout.LayoutParams(dp(21), dp(21)).apply {
                    bottomMargin = dp(4)
                }
            }

            val labelView = TextView(this).apply {
                text = label
                gravity = Gravity.CENTER
                textSize = 11f
                setTypeface(null, Typeface.BOLD)
                setTextColor(defaultColor)
                maxLines = 1
            }

            itemContainer.addView(iconView)
            itemContainer.addView(labelView)
            overlayNavItems[tabKey] = Pair(iconView, labelView)
            if (tabKey == "modem") {
                overlayModemNavContainer = itemContainer
            }
            bottomBar.addView(itemContainer)
        }

        luciOverlay.addView(
            topBar,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        )
        luciOverlay.addView(
            luciWebView,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
        )
        luciOverlay.addView(
            bottomBar,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        )

        rootContainer.addView(
            luciOverlay,
            FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        )
    }

    private fun closeLuciOverlay() {
        luciEntryUrl = ""
        luciOverlay.visibility = View.GONE
        luciWebView.stopLoading()
        luciWebView.clearHistory()
        luciWebView.loadUrl("about:blank")
    }

    private fun trustAllCertificates() {
        try {
            val trustAllCerts = arrayOf<TrustManager>(object : X509TrustManager {
                override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String) {}
                override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String) {}
                override fun getAcceptedIssuers(): Array<X509Certificate> = arrayOf()
            })
            val sc = SSLContext.getInstance("TLS")
            sc.init(null, trustAllCerts, SecureRandom())
            HttpsURLConnection.setDefaultSSLSocketFactory(sc.socketFactory)
            HttpsURLConnection.setDefaultHostnameVerifier { _, _ -> true }
        } catch (_: Exception) {
        }
    }

    private data class RawHttpResp(
        val code: Int,
        val body: String,
        val setCookies: List<String>,
        val tokenHeader: String
    )

    inner class RouterBridge {

        @JavascriptInterface
        fun getDefaultGatewayUrl(): String {
            val gw = getDefaultGatewayIp()
            return if (gw.isNotEmpty()) "http://$gw" else ""
        }

        @JavascriptInterface
        fun isWifiConnected(): Boolean {
            return isWifiNetworkConnected()
        }

        @JavascriptInterface
        fun openWifiSettings() {
            scope.launch(Dispatchers.Main) {
                try {
                    startActivity(Intent(Settings.ACTION_WIFI_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                } catch (_: Exception) {
                    try {
                        startActivity(Intent(Settings.ACTION_WIRELESS_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                    } catch (_: Exception) {}
                }
            }
        }

        
        @JavascriptInterface
        fun openExternalUrl(rawUrl: String) {
            scope.launch(Dispatchers.Main) {
                val clean = rawUrl.trim()
                if (clean.isEmpty()) return@launch
                try {
                    val intent = Intent(Intent.ACTION_VIEW, Uri.parse(clean)).apply {
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                    startActivity(intent)
                } catch (_: Exception) {}
            }
        }

        @JavascriptInterface
        fun exitApp() {
            scope.launch(Dispatchers.Main) {
                finish()
            }
        }

        @JavascriptInterface
        fun setModemTabVisible(visible: Boolean) {
            scope.launch(Dispatchers.Main) {
                overlayModemNavContainer?.visibility = if (visible) View.VISIBLE else View.GONE
                overlayBottomBar?.weightSum = if (visible) 5f else 4f
                overlayBottomBar?.requestLayout()
            }
        }

        @JavascriptInterface
        fun openLuci(fullUrl: String, title: String, user: String, pass: String, sourceTab: String) {
            scope.launch(Dispatchers.Main) {
                luciUser = user
                luciPass = pass
                luciEntryUrl = fullUrl
                luciTitleView.text = title
                try {
                    val uri = URI(fullUrl)
                    val base = if (uri.port != -1) "${uri.scheme}://${uri.host}:${uri.port}" else "${uri.scheme}://${uri.host}"
                    luciHostView.text = base
                } catch (_: Exception) {
                    luciHostView.text = fullUrl.substringBefore("/cgi-bin")
                }
                updateOverlayNavHighlight(sourceTab)
                luciWebView.evaluateJavascript("window.__owrtNavStack = []; window.__owrtNavHooked = false;", null)
                luciWebView.clearHistory()
                luciOverlay.visibility = View.VISIBLE
                luciWebView.loadUrl(fullUrl)
            }
        }

        @JavascriptInterface
        fun ubusCall(callbackId: String, routerUrl: String, payloadJson: String) {
            scope.launch(Dispatchers.IO) {
                val responseJson = JSONObject()
                try {
                    val cleanBase = routerUrl.trim().trimEnd('/')
                    val endpoint = "$cleanBase/ubus"
                    val url = URL(endpoint)
                    val conn = url.openConnection() as HttpURLConnection
                    conn.requestMethod = "POST"
                    conn.connectTimeout = 7000
                    conn.readTimeout = 10000
                    conn.doOutput = true
                    conn.setRequestProperty("Content-Type", "application/json; charset=utf-8")

                    OutputStreamWriter(conn.outputStream, Charsets.UTF_8).use { writer ->
                        writer.write(payloadJson)
                    }

                    val code = conn.responseCode
                    val stream = if (code in 200..299) conn.inputStream else conn.errorStream
                    val body = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() } ?: ""

                    responseJson.put("ok", code in 200..299)
                    responseJson.put("code", code)
                    responseJson.put("body", body)
                } catch (e: Exception) {
                    responseJson.put("ok", false)
                    responseJson.put("error", e.message ?: "Ошибка сети")
                }

                val js = "window.__onNativeCallback('$callbackId', ${JSONObject.quote(responseJson.toString())});"
                scope.launch(Dispatchers.Main) {
                    mainWebView.evaluateJavascript(js, null)
                }
            }
        }


        private fun sha256Bytes(input: ByteArray): ByteArray {
            return MessageDigest.getInstance("SHA-256").digest(input)
        }

        private fun sha256Hex(input: String): String {
            return sha256Bytes(input.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
        }

        private fun sha256Base64(input: String): String {
            // Huawei HiLink password_type=4 encodes Base64 of the 64-char ASCII hex SHA-256 string
            val hexStr = sha256Hex(input)
            return android.util.Base64.encodeToString(hexStr.toByteArray(Charsets.UTF_8), android.util.Base64.NO_WRAP)
        }

        private fun hmacSha256(key: ByteArray, data: ByteArray): ByteArray {
            val mac = javax.crypto.Mac.getInstance("HmacSHA256")
            mac.init(javax.crypto.spec.SecretKeySpec(key, "HmacSHA256"))
            return mac.doFinal(data)
        }

        private fun pbkdf2Sha256(password: String, salt: ByteArray, iterations: Int): ByteArray {
            val spec = javax.crypto.spec.PBEKeySpec(password.toCharArray(), salt, iterations, 256)
            val skf = javax.crypto.SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
            return skf.generateSecret(spec).encoded
        }

        private fun hexToBytes(hex: String): ByteArray {
            val clean = hex.trim()
            val len = clean.length
            val out = ByteArray(len / 2)
            var i = 0
            while (i + 1 < len) {
                out[i / 2] = clean.substring(i, i + 2).toInt(16).toByte()
                i += 2
            }
            return out
        }

        private fun bytesToHex(bytes: ByteArray): String {
            return bytes.joinToString("") { "%02x".format(it) }
        }

        private fun xorBytes(a: ByteArray, b: ByteArray): ByteArray {
            val len = minOf(a.size, b.size)
            val out = ByteArray(len)
            for (i in 0 until len) {
                out[i] = (a[i].toInt() xor b[i].toInt()).toByte()
            }
            return out
        }

        private fun decodeXmlEntities(raw: String): String {
            if (!raw.contains('&')) return raw.trim()
            return raw
                .replace("&#x2F;", "/", ignoreCase = true)
                .replace("&#47;", "/")
                .replace("&#x2B;", "+", ignoreCase = true)
                .replace("&#43;", "+")
                .replace("&#x3D;", "=", ignoreCase = true)
                .replace("&#61;", "=")
                .replace("&quot;", "\"")
                .replace("&apos;", "'")
                .replace("&lt;", "<")
                .replace("&gt;", ">")
                .replace("&amp;", "&")
                .trim()
        }

        private fun extractXmlTag(xml: String, tag: String): String {
            val regex = Regex("<$tag>(.*?)</$tag>", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
            return decodeXmlEntities(regex.find(xml)?.groupValues?.get(1) ?: "")
        }

        private fun mergeCookies(existingCookie: String, setCookieHeaders: List<String>?): String {
            val jar = LinkedHashMap<String, String>()
            if (existingCookie.isNotEmpty()) {
                existingCookie.split(";").forEach { part ->
                    val kv = part.trim()
                    val eq = kv.indexOf('=')
                    if (eq > 0) jar[kv.substring(0, eq).trim()] = kv.substring(eq + 1).trim()
                }
            }
            setCookieHeaders?.forEach { raw ->
                val firstPart = raw.split(";")[0].trim()
                val eq = firstPart.indexOf('=')
                if (eq > 0) jar[firstPart.substring(0, eq).trim()] = firstPart.substring(eq + 1).trim()
            }
            return jar.entries.joinToString("; ") { "${it.key}=${it.value}" }
        }

        private fun httpRawRequest(
            fullUrl: String,
            method: String,
            body: String?,
            headers: Map<String, String>,
            connectTimeoutMs: Int = 5000,
            readTimeoutMs: Int = 7000
        ): RawHttpResp {
            val url = URL(fullUrl)
            val conn = url.openConnection() as HttpURLConnection
            conn.requestMethod = method
            conn.connectTimeout = connectTimeoutMs
            conn.readTimeout = readTimeoutMs
            conn.instanceFollowRedirects = true
            headers.forEach { (k, v) -> conn.setRequestProperty(k, v) }
            if (body != null && (method == "POST" || method == "PUT")) {
                conn.doOutput = true
                OutputStreamWriter(conn.outputStream, Charsets.UTF_8).use { it.write(body) }
            }
            val code = conn.responseCode
            val stream = if (code in 200..399) conn.inputStream else conn.errorStream
            val text = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() } ?: ""
            val cookies = conn.headerFields["Set-Cookie"] ?: conn.headerFields["set-cookie"] ?: emptyList()
            val tokHdr = conn.getHeaderField("__RequestVerificationToken")
                ?: conn.getHeaderField("__RequestVerificationTokenone")
                ?: conn.getHeaderField("__RequestVerificationTokenTwo")
                ?: ""
            return RawHttpResp(code, text, cookies, tokHdr)
        }

        private val huaweiSessionStore = java.util.concurrent.ConcurrentHashMap<String, Pair<String, String>>()

        private fun refreshHuaweiSessionAndToken(
            baseUrl: String,
            cookieRef: MutableList<String>,
            tokenRef: MutableList<String>
        ): RawHttpResp {
            val baseHeaders = mutableMapOf(
                "Accept" to "*/*",
                "X-Requested-With" to "XMLHttpRequest"
            )
            if (cookieRef[0].isNotEmpty()) baseHeaders["Cookie"] = cookieRef[0]

            var tokResp = httpRawRequest(
                "$baseUrl/api/webserver/SesTokInfo",
                "GET",
                null,
                baseHeaders
            )
            cookieRef[0] = mergeCookies(cookieRef[0], tokResp.setCookies)
            if (tokResp.tokenHeader.isNotEmpty()) tokenRef[0] = decodeXmlEntities(tokResp.tokenHeader)
            if (tokResp.code in 200..299 && tokResp.body.isNotEmpty()) {
                val t = extractXmlTag(tokResp.body, "TokInfo")
                val s = extractXmlTag(tokResp.body, "SesInfo")
                if (t.isNotEmpty()) tokenRef[0] = t
                if (s.isNotEmpty() && !cookieRef[0].contains("SessionID=", ignoreCase = true)) {
                    cookieRef[0] = mergeCookies(cookieRef[0], listOf(if (s.startsWith("SessionID=")) s else "SessionID=$s"))
                }
            } else {
                tokResp = httpRawRequest(
                    "$baseUrl/api/webserver/token",
                    "GET",
                    null,
                    mapOf("Accept" to "*/*", "X-Requested-With" to "XMLHttpRequest")
                )
                cookieRef[0] = mergeCookies(cookieRef[0], tokResp.setCookies)
                val t = extractXmlTag(tokResp.body, "token")
                if (t.isNotEmpty()) tokenRef[0] = t
            }
            if (tokenRef[0].isEmpty()) {
                val homeResp = httpRawRequest("$baseUrl/", "GET", null, mapOf("Accept" to "text/html,*/*"))
                cookieRef[0] = mergeCookies(cookieRef[0], homeResp.setCookies)
                val metaMatch = Regex("<meta[^>]+(?:name=[\"']csrf_token[\"'][^>]+content=[\"']([^\"']+)[\"']|content=[\"']([^\"']+)[\"'][^>]+name=[\"']csrf_token[\"'])", RegexOption.IGNORE_CASE).find(homeResp.body)
                if (metaMatch != null) {
                    tokenRef[0] = metaMatch.groupValues[1].ifEmpty { metaMatch.groupValues[2] }.trim()
                }
            }
            return tokResp
        }

        private fun scramRound(
            baseUrl: String,
            password: String,
            cookieRef: MutableList<String>,
            tokenRef: MutableList<String>,
            hmacKeyFirst: Boolean
        ): String {
            fun scramHeaders(): MutableMap<String, String> {
                val h = mutableMapOf(
                    "Accept" to "*/*",
                    "X-Requested-With" to "XMLHttpRequest",
                    "Content-Type" to "application/x-www-form-urlencoded; charset=UTF-8"
                )
                if (cookieRef[0].isNotEmpty()) h["Cookie"] = cookieRef[0]
                if (tokenRef[0].isNotEmpty()) h["__RequestVerificationToken"] = tokenRef[0]
                return h
            }

            val nonceBytes = ByteArray(32)
            SecureRandom().nextBytes(nonceBytes)
            val firstNonce = bytesToHex(nonceBytes)

            val challengeXml = "<?xml version=\"1.0\" encoding=\"UTF-8\"?><request><username>admin</username><firstnonce>$firstNonce</firstnonce><mode>1</mode></request>"
            val chResp = httpRawRequest("$baseUrl/api/user/challenge_login", "POST", challengeXml, scramHeaders())
            cookieRef[0] = mergeCookies(cookieRef[0], chResp.setCookies)
            val chBodyTok = extractXmlTag(chResp.body, "TokInfo").ifEmpty { extractXmlTag(chResp.body, "token") }
            if (chResp.tokenHeader.isNotEmpty()) tokenRef[0] = chResp.tokenHeader else if (chBodyTok.isNotEmpty()) tokenRef[0] = chBodyTok

            val chErr = extractXmlTag(chResp.body, "code")
            if (chResp.code !in 200..299 || chErr.isNotEmpty()) {
                return "CHALLENGE_UNSUPPORTED:${chErr.ifEmpty { chResp.code.toString() }}"
            }

            val saltHex = extractXmlTag(chResp.body, "salt")
            val serverNonce = extractXmlTag(chResp.body, "servernonce")
            val iterStr = extractXmlTag(chResp.body, "iterations")
            val iterations = iterStr.toIntOrNull() ?: 100

            if (saltHex.isEmpty() || serverNonce.isEmpty()) {
                return "CHALLENGE_EMPTY"
            }

            val saltBytes = try {
                val cleanSalt = saltHex.trim()
                if (cleanSalt.length % 2 == 0 && cleanSalt.matches(Regex("[0-9a-fA-F]+"))) {
                    hexToBytes(cleanSalt)
                } else {
                    android.util.Base64.decode(cleanSalt, android.util.Base64.DEFAULT)
                }
            } catch (_: Exception) {
                saltHex.toByteArray(Charsets.UTF_8)
            }

            val saltedPassword = pbkdf2Sha256(password, saltBytes, iterations)
            val clientKey = if (hmacKeyFirst) {
                hmacSha256(saltedPassword, "Client Key".toByteArray(Charsets.UTF_8))
            } else {
                hmacSha256("Client Key".toByteArray(Charsets.UTF_8), saltedPassword)
            }
            val storedKey = sha256Bytes(clientKey)
            val authMsg = "$firstNonce,$serverNonce,$serverNonce"
            val clientSignature = hmacSha256(storedKey, authMsg.toByteArray(Charsets.UTF_8))
            val clientProof = bytesToHex(xorBytes(clientKey, clientSignature))

            val authXml = "<?xml version=\"1.0\" encoding=\"UTF-8\"?><request><clientproof>$clientProof</clientproof><finalnonce>$serverNonce</finalnonce></request>"
            val authResp = httpRawRequest("$baseUrl/api/user/authentication_login", "POST", authXml, scramHeaders())
            cookieRef[0] = mergeCookies(cookieRef[0], authResp.setCookies)
            if (authResp.tokenHeader.isNotEmpty()) tokenRef[0] = authResp.tokenHeader

            val authErr = extractXmlTag(authResp.body, "code")
            return if (authErr.isNotEmpty() && authErr != "0") {
                "AUTH_ERR:$authErr"
            } else {
                "OK"
            }
        }

        private fun performHuaweiScramLogin(
            baseUrl: String,
            password: String,
            cookieRef: MutableList<String>,
            tokenRef: MutableList<String>
        ): String {
            val firstTry = scramRound(baseUrl, password, cookieRef, tokenRef, hmacKeyFirst = true)
            if (firstTry == "OK" || firstTry != "AUTH_ERR:108006") {
                return firstTry
            }
            refreshHuaweiSessionAndToken(baseUrl, cookieRef, tokenRef)
            return scramRound(baseUrl, password, cookieRef, tokenRef, hmacKeyFirst = false)
        }

        private fun rsaPkcs1EncryptHex(modulusHex: String, exponentHex: String, plainBytes: ByteArray): String? {
            return try {
                val n = java.math.BigInteger(modulusHex.trim(), 16)
                val e = java.math.BigInteger(exponentHex.trim(), 16)
                val keyLen = (n.bitLength() + 7) / 8
                if (keyLen < plainBytes.size + 11) return null
                val psLen = keyLen - plainBytes.size - 3
                val ps = ByteArray(psLen)
                val rng = SecureRandom()
                var i = 0
                while (i < ps.size) {
                    val b = rng.nextInt(255) + 1
                    ps[i] = b.toByte()
                    i += 1
                }
                val em = ByteArray(keyLen)
                em[0] = 0x00.toByte()
                em[1] = 0x02.toByte()
                System.arraycopy(ps, 0, em, 2, ps.size)
                em[2 + ps.size] = 0x00.toByte()
                System.arraycopy(plainBytes, 0, em, 3 + ps.size, plainBytes.size)
                val m = java.math.BigInteger(1, em)
                val c = m.modPow(e, n)
                val cBytes = c.toByteArray()
                val out = ByteArray(keyLen)
                val srcOffset = if (cBytes.size > keyLen) cBytes.size - keyLen else 0
                val dstOffset = if (cBytes.size < keyLen) keyLen - cBytes.size else 0
                val copyLen = minOf(keyLen, cBytes.size - srcOffset)
                System.arraycopy(cBytes, srcOffset, out, dstOffset, copyLen)
                bytesToHex(out)
            } catch (_: Exception) {
                null
            }
        }

        private fun sendStandardLoginAttempt(
            baseUrl: String,
            authDigest: String,
            cookieRef: MutableList<String>,
            tokenRef: MutableList<String>
        ): String {
            val h = mutableMapOf(
                "Accept" to "*/*",
                "X-Requested-With" to "XMLHttpRequest",
                "Content-Type" to "application/x-www-form-urlencoded; charset=UTF-8"
            )
            if (cookieRef[0].isNotEmpty()) h["Cookie"] = cookieRef[0]
            if (tokenRef[0].isNotEmpty()) h["__RequestVerificationToken"] = tokenRef[0]

            val loginXml = "<?xml version=\"1.0\" encoding=\"UTF-8\"?><request><Username>admin</Username><Password>$authDigest</Password><password_type>4</password_type></request>"
            val loginResp = httpRawRequest("$baseUrl/api/user/login", "POST", loginXml, h)
            cookieRef[0] = mergeCookies(cookieRef[0], loginResp.setCookies)
            if (loginResp.tokenHeader.isNotEmpty()) {
                tokenRef[0] = loginResp.tokenHeader
            } else {
                val bodyTok = extractXmlTag(loginResp.body, "TokInfo").ifEmpty { extractXmlTag(loginResp.body, "token") }
                if (bodyTok.isNotEmpty()) tokenRef[0] = bodyTok
            }

            val loginErr = extractXmlTag(loginResp.body, "code")
            return if (loginErr.isNotEmpty() && loginErr != "0") {
                "AUTH_ERR:$loginErr"
            } else {
                "OK"
            }
        }

        private fun performHuaweiStandardLogin(
            baseUrl: String,
            password: String,
            cookieRef: MutableList<String>,
            tokenRef: MutableList<String>
        ): String {
            val passHashB64 = sha256Base64(password)
            val stdDigest = if (tokenRef[0].isNotEmpty()) {
                sha256Base64("admin" + passHashB64 + tokenRef[0])
            } else {
                sha256Hex(password)
            }
            val r1 = sendStandardLoginAttempt(baseUrl, stdDigest, cookieRef, tokenRef)
            if (r1 == "OK" || (r1 != "AUTH_ERR:108006" && r1 != "AUTH_ERR:125003")) {
                return r1
            }

            refreshHuaweiSessionAndToken(baseUrl, cookieRef, tokenRef)
            val h = mutableMapOf(
                "Accept" to "*/*",
                "X-Requested-With" to "XMLHttpRequest"
            )
            if (cookieRef[0].isNotEmpty()) h["Cookie"] = cookieRef[0]
            val pubResp = httpRawRequest("$baseUrl/api/webserver/publickey", "GET", null, h)
            cookieRef[0] = mergeCookies(cookieRef[0], pubResp.setCookies)
            if (pubResp.tokenHeader.isNotEmpty()) tokenRef[0] = pubResp.tokenHeader
            val pubN = extractXmlTag(pubResp.body, "encpubkeyn")
            val pubE = extractXmlTag(pubResp.body, "encpubkeye")
            if (pubN.isNotEmpty() && pubE.isNotEmpty()) {
                val payload = (passHashB64 + tokenRef[0]).toByteArray(Charsets.UTF_8)
                val encHex = rsaPkcs1EncryptHex(pubN, pubE, payload)
                if (encHex != null) {
                    return sendStandardLoginAttempt(baseUrl, encHex, cookieRef, tokenRef)
                }
            }
            return r1
        }

        @JavascriptInterface
        fun huaweiGetNetMode(callbackId: String, hostOrUrl: String, password: String) {
            scope.launch(Dispatchers.IO) {
                val out = JSONObject()
                try {
                    val trimmed = hostOrUrl.trim().trimEnd('/')
                    val baseUrl = if (trimmed.startsWith("http://") || trimmed.startsWith("https://")) trimmed else "http://$trimmed"

                    val savedPair = huaweiSessionStore[baseUrl]
                    val cookieRef = mutableListOf(savedPair?.first ?: "")
                    val tokenRef = mutableListOf(savedPair?.second ?: "")

                    refreshHuaweiSessionAndToken(baseUrl, cookieRef, tokenRef)

                    fun netModeHeaders(): MutableMap<String, String> {
                        val h = mutableMapOf(
                            "Accept" to "*/*",
                            "X-Requested-With" to "XMLHttpRequest"
                        )
                        if (cookieRef[0].isNotEmpty()) h["Cookie"] = cookieRef[0]
                        if (tokenRef[0].isNotEmpty()) h["__RequestVerificationToken"] = tokenRef[0]
                        return h
                    }

                    var modeResp = httpRawRequest("$baseUrl/api/net/net-mode", "GET", null, netModeHeaders())
                    cookieRef[0] = mergeCookies(cookieRef[0], modeResp.setCookies)
                    if (modeResp.tokenHeader.isNotEmpty()) tokenRef[0] = decodeXmlEntities(modeResp.tokenHeader)

                    var errCode = extractXmlTag(modeResp.body, "code")
                    if ((errCode == "125002" || errCode == "125003" || errCode == "100003") && password.isNotEmpty()) {
                        cookieRef[0] = ""
                        tokenRef[0] = ""
                        huaweiSessionStore.remove(baseUrl)
                        val stResp = httpRawRequest("$baseUrl/api/user/state-login", "GET", null, mapOf("Accept" to "*/*", "X-Requested-With" to "XMLHttpRequest"))
                        cookieRef[0] = mergeCookies(cookieRef[0], stResp.setCookies)
                        refreshHuaweiSessionAndToken(baseUrl, cookieRef, tokenRef)
                        val pwType = extractXmlTag(stResp.body, "password_type").trim()
                        val authOk = if (pwType == "3") {
                            performHuaweiScramLogin(baseUrl, password, cookieRef, tokenRef)
                        } else {
                            performHuaweiStandardLogin(baseUrl, password, cookieRef, tokenRef)
                        }
                        if (authOk == "OK") {
                            refreshHuaweiSessionAndToken(baseUrl, cookieRef, tokenRef)
                            modeResp = httpRawRequest("$baseUrl/api/net/net-mode", "GET", null, netModeHeaders())
                            cookieRef[0] = mergeCookies(cookieRef[0], modeResp.setCookies)
                            if (modeResp.tokenHeader.isNotEmpty()) tokenRef[0] = decodeXmlEntities(modeResp.tokenHeader)
                            errCode = extractXmlTag(modeResp.body, "code")
                        }
                    }

                    val listResp = httpRawRequest("$baseUrl/api/net/net-mode-list", "GET", null, netModeHeaders())
                    cookieRef[0] = mergeCookies(cookieRef[0], listResp.setCookies)
                    if (listResp.tokenHeader.isNotEmpty()) tokenRef[0] = decodeXmlEntities(listResp.tokenHeader)

                    val bandLockResp = httpRawRequest("$baseUrl/api/net/band-lock", "GET", null, netModeHeaders())
                    cookieRef[0] = mergeCookies(cookieRef[0], bandLockResp.setCookies)
                    if (bandLockResp.tokenHeader.isNotEmpty()) tokenRef[0] = decodeXmlEntities(bandLockResp.tokenHeader)

                    val infoResp = httpRawRequest("$baseUrl/api/device/basic_information", "GET", null, netModeHeaders())
                    cookieRef[0] = mergeCookies(cookieRef[0], infoResp.setCookies)
                    if (infoResp.tokenHeader.isNotEmpty()) tokenRef[0] = decodeXmlEntities(infoResp.tokenHeader)

                    val netMode = extractXmlTag(modeResp.body, "NetworkMode")
                    val netBand = extractXmlTag(modeResp.body, "NetworkBand")
                    val lteBand = extractXmlTag(modeResp.body, "LTEBand")
                    val supportedLteMask = extractXmlTag(listResp.body, "LTEBand").ifEmpty {
                        extractXmlTag(listResp.body, "LTEBandList")
                    }.ifEmpty {
                        extractXmlTag(bandLockResp.body, "SupportBand").ifEmpty {
                            extractXmlTag(bandLockResp.body, "LTEBandList")
                        }
                    }.ifEmpty {
                        extractXmlTag(infoResp.body, "spread_lte_band").ifEmpty {
                            extractXmlTag(infoResp.body, "lte_band")
                        }
                    }.ifEmpty {
                        Regex("<[^>]*band[^>]*>([0-9A-Fa-f]{4,16})<").find(listResp.body)?.groupValues?.get(1) ?: ""
                    }
                    val deviceName = extractXmlTag(infoResp.body, "devicename")

                    if (modeResp.code in 200..299 && (lteBand.isNotEmpty() || netMode.isNotEmpty())) {
                        huaweiSessionStore[baseUrl] = Pair(cookieRef[0], tokenRef[0])
                        out.put("ok", true)
                        out.put("networkMode", netMode)
                        out.put("networkBand", netBand)
                        out.put("lteBand", lteBand)
                        out.put("supportedLteMask", supportedLteMask)
                        out.put("netModeListXml", listResp.body)
                        out.put("deviceName", deviceName)
                    } else {
                        out.put("ok", false)
                        out.put("error", if (errCode.isNotEmpty()) "Код $errCode" else "Не удалось прочитать net-mode")
                    }
                } catch (e: Exception) {
                    out.put("ok", false)
                    out.put("error", e.message ?: "Ошибка чтения net-mode")
                }

                val js = "window.__onNativeCallback('$callbackId', ${JSONObject.quote(out.toString())});"
                scope.launch(Dispatchers.Main) {
                    mainWebView.evaluateJavascript(js, null)
                }
            }
        }

        @JavascriptInterface
        fun huaweiLogout(callbackId: String, hostOrUrl: String) {
            scope.launch(Dispatchers.IO) {
                val out = JSONObject()
                try {
                    val trimmed = hostOrUrl.trim().trimEnd('/')
                    val baseUrl = if (trimmed.startsWith("http://") || trimmed.startsWith("https://")) trimmed else "http://$trimmed"
                    val savedPair = huaweiSessionStore.remove(baseUrl)
                    if (savedPair != null) {
                        val cookieRef = mutableListOf(savedPair.first)
                        val tokenRef = mutableListOf(savedPair.second)
                        refreshHuaweiSessionAndToken(baseUrl, cookieRef, tokenRef)
                        val h = mutableMapOf(
                            "Accept" to "*/*",
                            "X-Requested-With" to "XMLHttpRequest",
                            "Content-Type" to "application/x-www-form-urlencoded; charset=UTF-8"
                        )
                        if (cookieRef[0].isNotEmpty()) h["Cookie"] = cookieRef[0]
                        if (tokenRef[0].isNotEmpty()) h["__RequestVerificationToken"] = tokenRef[0]
                        val logoutXml = "<?xml version=\"1.0\" encoding=\"UTF-8\"?><request><Logout>1</Logout></request>"
                        httpRawRequest("$baseUrl/api/user/logout", "POST", logoutXml, h)
                    }
                    out.put("ok", true)
                } catch (e: Exception) {
                    out.put("ok", true)
                }
                val js = "window.__onNativeCallback('$callbackId', ${JSONObject.quote(out.toString())});"
                scope.launch(Dispatchers.Main) {
                    mainWebView.evaluateJavascript(js, null)
                }
            }
        }

        @JavascriptInterface
        fun huaweiSetDataSwitch(
            callbackId: String,
            hostOrUrl: String,
            password: String,
            enable: Boolean
        ) {
            scope.launch(Dispatchers.IO) {
                val out = JSONObject()
                try {
                    val trimmed = hostOrUrl.trim().trimEnd('/')
                    val baseUrl = if (trimmed.startsWith("http://") || trimmed.startsWith("https://")) trimmed else "http://$trimmed"

                    val savedPair = huaweiSessionStore[baseUrl]
                    val cookieRef = mutableListOf(savedPair?.first ?: "")
                    val tokenRef = mutableListOf(savedPair?.second ?: "")

                    refreshHuaweiSessionAndToken(baseUrl, cookieRef, tokenRef)

                    fun postDialApi(path: String, xml: String): RawHttpResp {
                        refreshHuaweiSessionAndToken(baseUrl, cookieRef, tokenRef)
                        val h = mutableMapOf(
                            "Accept" to "*/*",
                            "X-Requested-With" to "XMLHttpRequest",
                            "Content-Type" to "application/x-www-form-urlencoded; charset=UTF-8"
                        )
                        if (cookieRef[0].isNotEmpty()) h["Cookie"] = cookieRef[0]
                        if (tokenRef[0].isNotEmpty()) h["__RequestVerificationToken"] = tokenRef[0]
                        val r = httpRawRequest("$baseUrl$path", "POST", xml, h)
                        cookieRef[0] = mergeCookies(cookieRef[0], r.setCookies)
                        if (r.tokenHeader.isNotEmpty()) tokenRef[0] = decodeXmlEntities(r.tokenHeader)
                        return r
                    }

                    val dbg = StringBuilder()
                    val flag = if (enable) "1" else "0"
                    val dsXml = "<?xml version=\"1.0\" encoding=\"UTF-8\"?><request><dataswitch>$flag</dataswitch></request>"
                    var resp = postDialApi("/api/dialup/mobile-dataswitch", dsXml)
                    var errCode = extractXmlTag(resp.body, "code")
                    var bodyLower = resp.body.lowercase()
                    var ok = resp.code in 200..299 && (bodyLower.contains("<response>ok</response>") || bodyLower.contains("<ok>") || errCode == "0")
                    dbg.appendLine("mobile-dataswitch: HTTP=${resp.code} err=$errCode ok=$ok body=${resp.body.take(200)}")

                    if (!ok && (errCode == "125002" || errCode == "125003" || errCode == "100003") && password.isNotEmpty()) {
                        cookieRef[0] = ""
                        tokenRef[0] = ""
                        huaweiSessionStore.remove(baseUrl)
                        val stResp = httpRawRequest("$baseUrl/api/user/state-login", "GET", null, mapOf("Accept" to "*/*", "X-Requested-With" to "XMLHttpRequest"))
                        cookieRef[0] = mergeCookies(cookieRef[0], stResp.setCookies)
                        refreshHuaweiSessionAndToken(baseUrl, cookieRef, tokenRef)
                        val pwType = extractXmlTag(stResp.body, "password_type").trim()
                        val authOk = if (pwType == "3" || pwType == "4") {
                            performHuaweiScramLogin(baseUrl, password, cookieRef, tokenRef)
                        } else {
                            performHuaweiStandardLogin(baseUrl, password, cookieRef, tokenRef)
                        }
                        dbg.appendLine("reauth pwType=$pwType authOk=$authOk")
                        if (authOk == "OK") {
                            resp = postDialApi("/api/dialup/mobile-dataswitch", dsXml)
                            errCode = extractXmlTag(resp.body, "code")
                            bodyLower = resp.body.lowercase()
                            ok = resp.code in 200..299 && (bodyLower.contains("<response>ok</response>") || bodyLower.contains("<ok>") || errCode == "0")
                            dbg.appendLine("retry mobile-dataswitch: HTTP=${resp.code} err=$errCode ok=$ok")
                        }
                    }

                    if (!ok && errCode != "125002" && errCode != "125003" && errCode != "100003") {
                        val dialXml = "<?xml version=\"1.0\" encoding=\"UTF-8\"?><request><Action>$flag</Action></request>"
                        val dialResp = postDialApi("/api/dialup/dial", dialXml)
                        val dialErr = extractXmlTag(dialResp.body, "code")
                        val dialLow = dialResp.body.lowercase()
                        ok = dialResp.code in 200..299 && (dialLow.contains("<response>ok</response>") || dialLow.contains("<ok>") || dialErr == "0")
                        dbg.appendLine("dial fallback: HTTP=${dialResp.code} err=$dialErr ok=$ok")
                        if (!ok && dialErr.isNotEmpty()) errCode = dialErr
                    }

                    out.put("debug", dbg.toString().trim())
                    if (ok) {
                        huaweiSessionStore[baseUrl] = Pair(cookieRef[0], tokenRef[0])
                        out.put("ok", true)
                    } else {
                        out.put("ok", false)
                        out.put("error", if (errCode.isNotEmpty()) "Роутер вернул код $errCode" else "Не удалось изменить состояние интернета (HTTP ${resp.code})")
                    }
                } catch (e: Exception) {
                    out.put("ok", false)
                    out.put("error", e.message ?: "Ошибка управления интернетом")
                }

                val js = "window.__onNativeCallback('$callbackId', ${JSONObject.quote(out.toString())});"
                scope.launch(Dispatchers.Main) {
                    mainWebView.evaluateJavascript(js, null)
                }
            }
        }

        @JavascriptInterface
        fun huaweiSetBand(
            callbackId: String,
            hostOrUrl: String,
            password: String,
            networkMode: String,
            networkBand: String,
            lteBand: String
        ) {
            scope.launch(Dispatchers.IO) {
                val out = JSONObject()
                try {
                    val trimmed = hostOrUrl.trim().trimEnd('/')
                    val baseUrl = if (trimmed.startsWith("http://") || trimmed.startsWith("https://")) trimmed else "http://$trimmed"

                    val savedPair = huaweiSessionStore[baseUrl]
                    val cookieRef = mutableListOf(savedPair?.first ?: "")
                    val tokenRef = mutableListOf(savedPair?.second ?: "")

                    refreshHuaweiSessionAndToken(baseUrl, cookieRef, tokenRef)

                    fun postNetMode(xml: String): RawHttpResp {
                        refreshHuaweiSessionAndToken(baseUrl, cookieRef, tokenRef)
                        val h = mutableMapOf(
                            "Accept" to "*/*",
                            "X-Requested-With" to "XMLHttpRequest",
                            "Content-Type" to "application/x-www-form-urlencoded; charset=UTF-8"
                        )
                        if (cookieRef[0].isNotEmpty()) h["Cookie"] = cookieRef[0]
                        if (tokenRef[0].isNotEmpty()) h["__RequestVerificationToken"] = tokenRef[0]
                        val r = httpRawRequest("$baseUrl/api/net/net-mode", "POST", xml, h)
                        cookieRef[0] = mergeCookies(cookieRef[0], r.setCookies)
                        if (r.tokenHeader.isNotEmpty()) tokenRef[0] = decodeXmlEntities(r.tokenHeader)
                        return r
                    }

                    val safeMode = networkMode.trim().ifEmpty { "03" }
                    val safeBand = networkBand.trim().ifEmpty { "3FFFFFFF" }
                    val safeLte = lteBand.trim().ifEmpty { "7FFFFFFFFFFFFFFF" }

                    val modeXml = "<?xml version=\"1.0\" encoding=\"UTF-8\"?><request><NetworkMode>$safeMode</NetworkMode><NetworkBand>$safeBand</NetworkBand><LTEBand>$safeLte</LTEBand></request>"
                    var resp = postNetMode(modeXml)
                    var errCode = extractXmlTag(resp.body, "code")

                    if ((errCode == "125002" || errCode == "125003" || errCode == "100003") && password.isNotEmpty()) {
                        cookieRef[0] = ""
                        tokenRef[0] = ""
                        huaweiSessionStore.remove(baseUrl)
                        val stResp = httpRawRequest("$baseUrl/api/user/state-login", "GET", null, mapOf("Accept" to "*/*", "X-Requested-With" to "XMLHttpRequest"))
                        cookieRef[0] = mergeCookies(cookieRef[0], stResp.setCookies)
                        refreshHuaweiSessionAndToken(baseUrl, cookieRef, tokenRef)
                        val pwType = extractXmlTag(stResp.body, "password_type").trim()
                        val authOk = if (pwType == "3") {
                            performHuaweiScramLogin(baseUrl, password, cookieRef, tokenRef)
                        } else {
                            performHuaweiStandardLogin(baseUrl, password, cookieRef, tokenRef)
                        }
                        if (authOk == "OK") {
                            resp = postNetMode(modeXml)
                            errCode = extractXmlTag(resp.body, "code")
                        }
                    }

                    val bodyLower = resp.body.lowercase()
                    val ok = resp.code in 200..299 && (bodyLower.contains("<ok>") || errCode == "0" || (errCode.isEmpty() && resp.body.isNotEmpty()))
                    if (ok) {
                        huaweiSessionStore[baseUrl] = Pair(cookieRef[0], tokenRef[0])
                        out.put("ok", true)
                    } else {
                        out.put("ok", false)
                        out.put("error", if (errCode.isNotEmpty()) "Роутер вернул код $errCode" else "Не удалось применить бэнды (HTTP ${resp.code})")
                    }
                } catch (e: Exception) {
                    out.put("ok", false)
                    out.put("error", e.message ?: "Ошибка применения бэндов")
                }

                val js = "window.__onNativeCallback('$callbackId', ${JSONObject.quote(out.toString())});"
                scope.launch(Dispatchers.Main) {
                    mainWebView.evaluateJavascript(js, null)
                }
            }
        }

        @JavascriptInterface
        fun huaweiDiscover(callbackId: String) {
            scope.launch(Dispatchers.IO) {
                val candidates = listOf("192.168.8.1", "192.168.1.1", "192.168.3.1", "192.168.0.1", "192.168.100.1")
                val out = JSONObject()
                var foundIp = ""
                var foundModel = ""
                val errRegex = Regex("<error>\\s*<code>\\d+</code>", RegexOption.IGNORE_CASE)
                for (ip in candidates) {
                    try {
                        val resp = httpRawRequest(
                            "http://$ip/api/webserver/SesTokInfo",
                            "GET",
                            null,
                            mapOf("Accept" to "application/xml,*/*"),
                            connectTimeoutMs = 1200,
                            readTimeoutMs = 1200
                        )
                        val b = resp.body
                        if (b.contains("<SesInfo>") || b.contains("<TokInfo>") || b.contains("<token>") || errRegex.containsMatchIn(b)) {
                            foundIp = ip
                            try {
                                val infoResp = httpRawRequest(
                                    "http://$ip/api/device/basic_information",
                                    "GET",
                                    null,
                                    mapOf("Accept" to "application/xml,*/*"),
                                    connectTimeoutMs = 1200,
                                    readTimeoutMs = 1200
                                )
                                foundModel = extractXmlTag(infoResp.body, "devicename")
                            } catch (_: Exception) {}
                            break
                        }
                    } catch (_: Exception) {}
                }
                if (foundIp.isNotEmpty()) {
                    out.put("ok", true)
                    out.put("ip", foundIp)
                    out.put("model", foundModel)
                } else {
                    out.put("ok", false)
                    out.put("error", "Роутер Huawei в локальной сети не обнаружен")
                }
                val js = "window.__onNativeCallback('$callbackId', ${JSONObject.quote(out.toString())});"
                scope.launch(Dispatchers.Main) {
                    mainWebView.evaluateJavascript(js, null)
                }
            }
        }

        @JavascriptInterface
        fun huaweiPollSignal(callbackId: String, hostOrUrl: String, password: String) {
            scope.launch(Dispatchers.IO) {
                val out = JSONObject()
                try {
                    val trimmed = hostOrUrl.trim().trimEnd('/')
                    val baseUrl = if (trimmed.startsWith("http://") || trimmed.startsWith("https://")) trimmed else "http://$trimmed"

                    val savedPair = huaweiSessionStore[baseUrl]
                    val cookieRef = mutableListOf(savedPair?.first ?: "")
                    val tokenRef = mutableListOf(savedPair?.second ?: "")

                    val tokResp = if (savedPair == null && password.isNotEmpty()) {
                        RawHttpResp(200, "", emptyList(), "")
                    } else {
                        refreshHuaweiSessionAndToken(baseUrl, cookieRef, tokenRef)
                    }

                    if (tokResp.code !in 200..299 && tokenRef[0].isEmpty() && cookieRef[0].isEmpty()) {
                        out.put("ok", false)
                        out.put("error", "Huawei не отвечает по адресу $baseUrl (HTTP ${tokResp.code})")
                    } else {
                        fun buildHeaders(): MutableMap<String, String> {
                            val h = mutableMapOf(
                                "Accept" to "*/*",
                                "X-Requested-With" to "XMLHttpRequest"
                            )
                            if (cookieRef[0].isNotEmpty()) h["Cookie"] = cookieRef[0]
                            if (tokenRef[0].isNotEmpty()) h["__RequestVerificationToken"] = tokenRef[0]
                            return h
                        }

                        fun buildNoTokenHeaders(): MutableMap<String, String> {
                            val h = mutableMapOf(
                                "Accept" to "*/*",
                                "X-Requested-With" to "XMLHttpRequest"
                            )
                            if (cookieRef[0].isNotEmpty()) h["Cookie"] = cookieRef[0]
                            return h
                        }

                        var sigResp = if (savedPair == null && password.isNotEmpty()) {
                            RawHttpResp(200, "<error><code>125003</code></error>", emptyList(), "")
                        } else {
                            httpRawRequest("$baseUrl/api/device/signal", "GET", null, buildHeaders())
                        }
                        cookieRef[0] = mergeCookies(cookieRef[0], sigResp.setCookies)
                        if (sigResp.tokenHeader.isNotEmpty()) tokenRef[0] = decodeXmlEntities(sigResp.tokenHeader)

                        var errInSig = extractXmlTag(sigResp.body, "code")
                        if (errInSig == "100003") {
                            refreshHuaweiSessionAndToken(baseUrl, cookieRef, tokenRef)
                            sigResp = httpRawRequest("$baseUrl/api/device/signal", "GET", null, buildHeaders())
                            cookieRef[0] = mergeCookies(cookieRef[0], sigResp.setCookies)
                            if (sigResp.tokenHeader.isNotEmpty()) tokenRef[0] = decodeXmlEntities(sigResp.tokenHeader)
                            errInSig = extractXmlTag(sigResp.body, "code")
                        }
                        if (errInSig == "100003" && password.isNotEmpty()) {
                            cookieRef[0] = ""
                            tokenRef[0] = ""
                            huaweiSessionStore.remove(baseUrl)
                            val stResp = httpRawRequest("$baseUrl/api/user/state-login", "GET", null, buildNoTokenHeaders())
                            cookieRef[0] = mergeCookies(cookieRef[0], stResp.setCookies)
                            refreshHuaweiSessionAndToken(baseUrl, cookieRef, tokenRef)
                            val pwType = extractXmlTag(stResp.body, "password_type").trim()
                            val authOk = if (pwType == "3") {
                                performHuaweiScramLogin(baseUrl, password, cookieRef, tokenRef)
                            } else {
                                performHuaweiStandardLogin(baseUrl, password, cookieRef, tokenRef)
                            }
                            if (authOk == "OK") {
                                if (tokenRef[0].isEmpty()) {
                                    refreshHuaweiSessionAndToken(baseUrl, cookieRef, tokenRef)
                                }
                                sigResp = httpRawRequest("$baseUrl/api/device/signal", "GET", null, buildHeaders())
                                cookieRef[0] = mergeCookies(cookieRef[0], sigResp.setCookies)
                                if (sigResp.tokenHeader.isNotEmpty()) tokenRef[0] = decodeXmlEntities(sigResp.tokenHeader)
                                errInSig = extractXmlTag(sigResp.body, "code")
                            }
                        }

                        val needsAuth = sigResp.body.contains("125002") || sigResp.body.contains("125003") ||
                            (sigResp.body.contains("<error>", true) && errInSig.isNotEmpty() && errInSig != "100003")

                        if (needsAuth) {
                            cookieRef[0] = ""
                            tokenRef[0] = ""
                            huaweiSessionStore.remove(baseUrl)
                            val stateResp = httpRawRequest("$baseUrl/api/user/state-login", "GET", null, buildNoTokenHeaders())
                            cookieRef[0] = mergeCookies(cookieRef[0], stateResp.setCookies)
                            refreshHuaweiSessionAndToken(baseUrl, cookieRef, tokenRef)
                            val loginState = extractXmlTag(stateResp.body, "State").trim()
                            val pwType = extractXmlTag(stateResp.body, "password_type").trim()

                            if (loginState == "0") {
                                sigResp = httpRawRequest("$baseUrl/api/device/signal", "GET", null, buildHeaders())
                            } else if (password.isEmpty()) {
                                out.put("ok", false)
                                out.put("error", "Введите пароль роутера Huawei")
                            } else {
                                var authResult = if (pwType == "3") {
                                    performHuaweiScramLogin(baseUrl, password, cookieRef, tokenRef)
                                } else {
                                    performHuaweiStandardLogin(baseUrl, password, cookieRef, tokenRef)
                                }

                                if (authResult == "AUTH_ERR:108003") {
                                    // Session already active on modem: refresh token and read signal directly without failing
                                    refreshHuaweiSessionAndToken(baseUrl, cookieRef, tokenRef)
                                    val checkSig = httpRawRequest("$baseUrl/api/device/signal", "GET", null, buildHeaders())
                                    if (checkSig.code in 200..299 && checkSig.body.contains("<rsrp>", true)) {
                                        sigResp = checkSig
                                        authResult = "OK"
                                    }
                                }

                                if (authResult == "OK") {
                                    if (tokenRef[0].isEmpty()) {
                                        refreshHuaweiSessionAndToken(baseUrl, cookieRef, tokenRef)
                                    }
                                    sigResp = httpRawRequest("$baseUrl/api/device/signal", "GET", null, buildHeaders())
                                    cookieRef[0] = mergeCookies(cookieRef[0], sigResp.setCookies)
                                    if (sigResp.tokenHeader.isNotEmpty()) tokenRef[0] = sigResp.tokenHeader
                                    if (extractXmlTag(sigResp.body, "code") == "100003") {
                                        refreshHuaweiSessionAndToken(baseUrl, cookieRef, tokenRef)
                                        sigResp = httpRawRequest("$baseUrl/api/device/signal", "GET", null, buildHeaders())
                                        cookieRef[0] = mergeCookies(cookieRef[0], sigResp.setCookies)
                                        if (sigResp.tokenHeader.isNotEmpty()) tokenRef[0] = sigResp.tokenHeader
                                    }
                                } else {
                                    val c = authResult.substringAfter(":")
                                    val hint = when (c) {
                                        "108006" -> "Неверный логин или пароль роутера Huawei (код 108006)"
                                        "108003" -> "Сессия Huawei занята — закройте веб-страницу роутера или подождите пару секунд (код 108003)"
                                        "108007", "108010" -> "Слишком много попыток входа Huawei, подождите 1–2 минуты (код $c)"
                                        else -> "Ошибка авторизации Huawei ($authResult)"
                                    }
                                    out.put("ok", false)
                                    out.put("error", hint)
                                }
                            }
                        }

                        if (!out.has("ok")) {

                            val monResp = httpRawRequest("$baseUrl/api/monitoring/status", "GET", null, buildHeaders())
                            val dsResp = httpRawRequest("$baseUrl/api/dialup/mobile-dataswitch", "GET", null, buildHeaders())
                            val plmnResp = httpRawRequest("$baseUrl/api/net/current-plmn", "GET", null, buildHeaders())
                            val infoResp = httpRawRequest("$baseUrl/api/device/basic_information", "GET", null, buildHeaders())
                            val trafResp = httpRawRequest("$baseUrl/api/monitoring/traffic-statistics", "GET", null, buildHeaders())

                            val signalJson = JSONObject()
                            val signalTags = listOf(
                                "pci", "cell_id", "rsrp", "rsrq", "rssi", "sinr",
                                "band", "earfcn", "dlbandwidth", "ulbandwidth",
                                "mode", "cqi0", "cqi1", "txpower", "transmode", "mimo", "rrc_status",
                                "dl_mcs", "ul_mcs", "nrrsrp", "nrsinr", "nrrsrq", "nrband", "nrearfcn", "nrpci"
                            )
                            signalTags.forEach { tag ->
                                val v = extractXmlTag(sigResp.body, tag)
                                if (v.isNotEmpty()) signalJson.put(tag, v)
                            }

                            val monJson = JSONObject()
                            listOf("ServiceStatus", "ConnectionStatus", "SimStatus", "SignalIcon", "CurrentNetworkType", "CurrentNetworkTypeEx", "WanIPAddress", "PrimaryDns", "SecondaryDns").forEach { tag ->
                                val v = extractXmlTag(monResp.body, tag)
                                if (v.isNotEmpty()) monJson.put(tag, v)
                            }
                            val dsVal = extractXmlTag(dsResp.body, "dataswitch")
                            if (dsVal.isNotEmpty()) monJson.put("dataswitch", dsVal)

                            val plmnJson = JSONObject()
                            listOf("FullName", "ShortName", "Numeric", "Rat").forEach { tag ->
                                val v = extractXmlTag(plmnResp.body, tag)
                                if (v.isNotEmpty()) plmnJson.put(tag, v)
                            }

                            val modelName = extractXmlTag(infoResp.body, "devicename")
                            if (modelName.isNotEmpty()) out.put("model", modelName)

                            val trafJson = JSONObject()
                            listOf("CurrentDownloadRate", "CurrentUploadRate", "TotalDownload", "TotalUpload").forEach { tag ->
                                val v = extractXmlTag(trafResp.body, tag)
                                if (v.isNotEmpty()) trafJson.put(tag, v)
                            }

                            val ok = sigResp.code in 200..299 && signalJson.length() > 0 && extractXmlTag(sigResp.body, "code").isEmpty()
                            if (ok) {
                                huaweiSessionStore[baseUrl] = Pair(cookieRef[0], tokenRef[0])
                            } else {
                                huaweiSessionStore.remove(baseUrl)
                            }
                            out.put("ok", ok)
                            out.put("signal", signalJson)
                            out.put("monitoring", monJson)
                            out.put("plmn", plmnJson)
                            out.put("traffic", trafJson)
                            if (!ok) {
                                val apiCode = extractXmlTag(sigResp.body, "code")
                                out.put(
                                    "error",
                                    if (apiCode.isNotEmpty())
                                        "Huawei отклонил запрос сигнала (код $apiCode)"
                                    else
                                        "Нет данных сигнала от Huawei (HTTP ${sigResp.code})"
                                )
                            }
                        }
                    }
                } catch (e: Exception) {
                    out.put("ok", false)
                    out.put("error", "Ошибка сети при опросе Huawei: ${e.message ?: e.javaClass.simpleName}")
                }

                val js = "window.__onNativeCallback('$callbackId', ${JSONObject.quote(out.toString())});"
                scope.launch(Dispatchers.Main) {
                    mainWebView.evaluateJavascript(js, null)
                }
            }
        }

        @JavascriptInterface
        fun sshExec(callbackId: String, routerUrl: String, sshPort: Int, user: String, pass: String, command: String) {
            scope.launch {
                val host = extractHost(routerUrl)
                val res = sshManager.execCommand(host, sshPort, user, pass, command)
                val json = JSONObject()
                if (res.isSuccess) {
                    json.put("ok", true)
                    json.put("output", res.getOrDefault(""))
                } else {
                    json.put("ok", false)
                    json.put("error", res.exceptionOrNull()?.message ?: "Ошибка SSH")
                }
                val js = "window.__onNativeCallback('$callbackId', ${JSONObject.quote(json.toString())});"
                mainWebView.evaluateJavascript(js, null)
            }
        }

        private fun extractHost(rawUrl: String): String {
            return try {
                val normalized = if (rawUrl.startsWith("http://") || rawUrl.startsWith("https://")) rawUrl else "http://$rawUrl"
                URI(normalized).host ?: rawUrl.replace("http://", "").replace("https://", "").split(":")[0].split("/")[0]
            } catch (_: Exception) {
                rawUrl.replace("http://", "").replace("https://", "").split(":")[0].split("/")[0]
            }
        }
    }
}
