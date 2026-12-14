package com.videoman.tv

import android.content.Context
import android.webkit.WebResourceResponse
import androidx.core.net.toUri
import java.io.ByteArrayInputStream

/**
 * Loads blocked hostnames from assets/blocked_hosts.txt and checks
 * whether a request URL belongs to a blocked domain or subdomain.
 */
class AdBlocker(context: Context) {

    private val blockedHosts: Set<String> = context.assets.open("blocked_hosts.txt")
        .bufferedReader()
        .useLines { lines ->
            lines.map { it.trim().lowercase() }
                .filter { it.isNotEmpty() && !it.startsWith("#") }
                .toHashSet()
        }

    fun isBlocked(url: String?): Boolean {
        if (url.isNullOrBlank()) return false
        val host = url.toUri().host?.lowercase() ?: return false
        var current = host
        while (current.isNotEmpty()) {
            if (current in blockedHosts) return true
            val dot = current.indexOf('.')
            if (dot < 0) break
            current = current.substring(dot + 1)
        }
        return false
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
