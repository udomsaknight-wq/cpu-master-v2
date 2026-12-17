package com.cpumaster.monitor

import android.annotation.SuppressLint
import android.graphics.Color
import android.os.Bundle
import android.view.View
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.WindowCompat
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit

class MainActivity : AppCompatActivity() {

    private lateinit var webView: WebView
    private lateinit var monitor: HardwareMonitor
    private val executor = Executors.newSingleThreadScheduledExecutor()
    private var pollTask: ScheduledFuture<*>? = null
    private var pageLoaded = false

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        monitor = HardwareMonitor(applicationContext)
        webView = WebView(this).apply {
            setBackgroundColor(Color.parseColor("#0F141B"))
            overScrollMode = View.OVER_SCROLL_NEVER
            settings.apply {
                javaScriptEnabled = true
                domStorageEnabled = true
                allowFileAccess = true
                cacheMode = WebSettings.LOAD_NO_CACHE
                useWideViewPort = true
                loadWithOverviewMode = true
            }
            addJavascriptInterface(NativeBridge(this@MainActivity, monitor), "AndroidBridge")
            webViewClient = object : WebViewClient() {
                override fun onPageFinished(view: WebView?, url: String?) {
                    super.onPageFinished(view, url)
                    pageLoaded = true
                    pushTelemetry()
                }
            }
        }

        setContentView(webView)
        applySystemBars(true)
        webView.loadUrl("file:///android_asset/index.html")
    }

    fun applySystemBars(isDark: Boolean) {
        window.statusBarColor = Color.parseColor(if (isDark) "#0F141B" else "#EEF1F5")
        window.navigationBarColor = Color.parseColor(if (isDark) "#151C26" else "#FFFFFF")
        val controller = WindowCompat.getInsetsController(window, window.decorView)
        controller.isAppearanceLightStatusBars = !isDark
        controller.isAppearanceLightNavigationBars = !isDark
    }

    private fun pushTelemetry() {
        try {
            val rawJson = monitor.collectTelemetry().toString()
                .replace("\u2028", "\\u2028")
                .replace("\u2029", "\\u2029")
            runOnUiThread {
                if (pageLoaded && !isDestroyed) {
                    webView.evaluateJavascript(
                        "window.onNativeTelemetry && window.onNativeTelemetry($rawJson);",
                        null
                    )
                }
            }
        } catch (_: Exception) {
        }
    }

    override fun onResume() {
        super.onResume()
        pollTask?.cancel(false)
        pollTask = executor.scheduleAtFixedRate({
            if (pageLoaded) pushTelemetry()
        }, 0, 1000, TimeUnit.MILLISECONDS)
    }

    override fun onPause() {
        super.onPause()
        pollTask?.cancel(false)
        pollTask = null
    }

    override fun onDestroy() {
        pollTask?.cancel(true)
        executor.shutdownNow()
        webView.destroy()
        super.onDestroy()
    }
}
