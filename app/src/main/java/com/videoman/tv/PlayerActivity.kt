package com.videoman.tv

import android.annotation.SuppressLint
import android.os.Bundle
import android.os.Message
import android.os.SystemClock
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebSettings
import android.webkit.WebView
import android.widget.FrameLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity

/**
 * Fullscreen WebView player for Android TV with popup blocking, host filtering,
 * HTML5 fullscreen video support, and a D-pad virtual cursor.
 */
class PlayerActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_URL = "extra_url"
        private const val CURSOR_STEP_PX = 32f
    }

    private lateinit var webView: WebView
    private lateinit var fullscreenContainer: FrameLayout
    private lateinit var cursorOverlay: CursorOverlayView
    private lateinit var statusBanner: TextView

    private var customView: View? = null
    private var customViewCallback: WebChromeClient.CustomViewCallback? = null
    private var cursorMode = true

    private val chromeClient = object : WebChromeClient() {
        override fun onCreateWindow(
            view: WebView?,
            isDialog: Boolean,
            isUserGesture: Boolean,
            resultMsg: Message?
        ): Boolean {
            // Hard block all popup windows / new tabs
            return false
        }

        override fun onShowCustomView(view: View?, callback: CustomViewCallback?) {
            if (view == null) return
            customView?.let { fullscreenContainer.removeView(it) }
            customView = view
            customViewCallback = callback
            fullscreenContainer.addView(view)
            fullscreenContainer.visibility = View.VISIBLE
            webView.visibility = View.GONE
        }

        override fun onHideCustomView() {
            customView?.let { fullscreenContainer.removeView(it) }
            customView = null
            customViewCallback?.onCustomViewHidden()
            customViewCallback = null
            fullscreenContainer.visibility = View.GONE
            webView.visibility = View.VISIBLE
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_player)

        webView = findViewById(R.id.webView)
        fullscreenContainer = findViewById(R.id.fullscreenContainer)
        cursorOverlay = findViewById(R.id.cursorOverlay)
        statusBanner = findViewById(R.id.statusBanner)

        statusBanner.postDelayed({ statusBanner.visibility = View.GONE }, 5000)

        val adBlocker = AdBlocker(this)
        BlocklistUpdater(applicationContext, adBlocker).start()
        val cookieManager = CookieManager.getInstance()
        cookieManager.setAcceptCookie(true)
        cookieManager.setAcceptThirdPartyCookies(webView, false)

        webView.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            mediaPlaybackRequiresUserGesture = false
            useWideViewPort = true
            loadWithOverviewMode = true
            setSupportMultipleWindows(false)
            javaScriptCanOpenWindowsAutomatically = false
            mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
        }

        webView.webViewClient = SafeWebViewClient(adBlocker) {
            runOnUiThread {
                Toast.makeText(this, R.string.blocked_popup, Toast.LENGTH_SHORT).show()
            }
        }

        webView.webChromeClient = chromeClient

        val targetUrl = intent.getStringExtra(EXTRA_URL) ?: "about:blank"
        webView.loadUrl(targetUrl)
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.action == KeyEvent.ACTION_DOWN) {
            when (event.keyCode) {
                KeyEvent.KEYCODE_MENU -> {
                    cursorMode = !cursorMode
                    cursorOverlay.cursorVisible = cursorMode
                    return true
                }
                KeyEvent.KEYCODE_BACK -> {
                    if (customView != null) {
                        chromeClient.onHideCustomView()
                        return true
                    }
                    if (webView.canGoBack()) {
                        webView.goBack()
                        return true
                    }
                    finish()
                    return true
                }
            }

            if (cursorMode) {
                when (event.keyCode) {
                    KeyEvent.KEYCODE_DPAD_LEFT -> {
                        cursorOverlay.moveBy(-CURSOR_STEP_PX, 0f)
                        return true
                    }
                    KeyEvent.KEYCODE_DPAD_RIGHT -> {
                        cursorOverlay.moveBy(CURSOR_STEP_PX, 0f)
                        return true
                    }
                    KeyEvent.KEYCODE_DPAD_UP -> {
                        cursorOverlay.moveBy(0f, -CURSOR_STEP_PX)
                        return true
                    }
                    KeyEvent.KEYCODE_DPAD_DOWN -> {
                        cursorOverlay.moveBy(0f, CURSOR_STEP_PX)
                        return true
                    }
                    KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER -> {
                        simulateTap(cursorOverlay.cursorX, cursorOverlay.cursorY)
                        return true
                    }
                }
            }
        }
        return super.dispatchKeyEvent(event)
    }

    private fun simulateTap(x: Float, y: Float) {
        val targetView: View = customView ?: webView
        val downTime = SystemClock.uptimeMillis()
        val downEvent = MotionEvent.obtain(downTime, downTime, MotionEvent.ACTION_DOWN, x, y, 0)
        val upEvent = MotionEvent.obtain(downTime, downTime + 40, MotionEvent.ACTION_UP, x, y, 0)
        targetView.dispatchTouchEvent(downEvent)
        targetView.dispatchTouchEvent(upEvent)
        downEvent.recycle()
        upEvent.recycle()
    }

    override fun onDestroy() {
        webView.destroy()
        super.onDestroy()
    }
}
