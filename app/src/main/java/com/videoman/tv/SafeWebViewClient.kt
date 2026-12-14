package com.videoman.tv

import android.webkit.RenderProcessGoneDetail
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient

/**
 * WebViewClient that blocks ad/tracker requests, non-HTTP(S) schemes
 * (such as intent:// or market://), and unexpected top-level redirects.
 */
class SafeWebViewClient(
    private val adBlocker: AdBlocker,
    private val onBlockedNavigation: (String) -> Unit
) : WebViewClient() {

    override fun shouldInterceptRequest(
        view: WebView?,
        request: WebResourceRequest?
    ): WebResourceResponse? {
        val url = request?.url?.toString()
        if (adBlocker.isBlocked(url)) {
            return adBlocker.emptyResponse()
        }
        return super.shouldInterceptRequest(view, request)
    }

    override fun shouldOverrideUrlLoading(
        view: WebView?,
        request: WebResourceRequest?
    ): Boolean {
        val uri = request?.url ?: return true
        val scheme = uri.scheme?.lowercase()
        if (scheme != "http" && scheme != "https") {
            onBlockedNavigation(uri.toString())
            return true
        }
        val url = uri.toString()
        if (adBlocker.isBlocked(url)) {
            onBlockedNavigation(url)
            return true
        }
        return false
    }

    override fun onRenderProcessGone(
        view: WebView?,
        detail: RenderProcessGoneDetail?
    ): Boolean {
        return true
    }
}
