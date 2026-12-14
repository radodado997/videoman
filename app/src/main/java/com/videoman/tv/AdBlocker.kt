package com.videoman.tv

import android.content.Context
import android.webkit.WebResourceResponse
import androidx.core.net.toUri
import java.io.ByteArrayInputStream
import java.util.concurrent.atomic.AtomicReference

/**
 * Loads hostname rules from assets/blocked_hosts.txt and checks whether a
 * request belongs to a blocked domain or subdomain. A validated downloaded list
 * can replace the active snapshot without blocking WebView request threads.
 */
class AdBlocker(context: Context) {

    private val blockedHosts = AtomicReference(
        context.applicationContext.assets.open("blocked_hosts.txt").use { stream ->
            HostList.parse(stream.readBytes().toString(Charsets.UTF_8))
        }
    )

    fun replaceBlockedHosts(hosts: Set<String>) {
        require(hosts.isNotEmpty()) { "Refusing to install an empty blocklist" }
        require(hosts.all { host -> HostList.isValidHost(host) }) {
            "Refusing to install invalid blocklist hosts"
        }
        blockedHosts.set(hosts.toSet())
    }

    fun isBlocked(url: String?): Boolean {
        if (url.isNullOrBlank()) return false
        val host = url.toUri().host ?: return false
        return HostList.matches(host, blockedHosts.get())
    }

    fun emptyResponse(): WebResourceResponse {
        return WebResourceResponse(
            "text/plain",
            "utf-8",
            204,
            "No Content",
            emptyMap(),
            ByteArrayInputStream(ByteArray(0))
        )
    }
}
