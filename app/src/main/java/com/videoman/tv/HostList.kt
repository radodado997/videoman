package com.videoman.tv

/**
 * Parser and validator for the simple hostname-only format emitted by the
 * blocklist generator. This deliberately does not parse ABP filter syntax.
 */
internal object HostList {
    private const val MAX_RULE_COUNT = 100_000
    private const val MAX_LINE_LENGTH = 253
    private val hostnamePattern = Regex("^[a-z0-9](?:[a-z0-9.-]*[a-z0-9])?$")
    private val knownPublicSuffixes = setOf(
        "ac.uk", "co.in", "co.jp", "co.nz", "co.uk", "com.au", "com.br",
        "com.cn", "com.mx", "com.sg", "com.tr", "com.tw", "gov.uk",
        "net.au", "org.au", "org.uk"
    )

    fun parse(text: String): Set<String> {
        val hosts = LinkedHashSet<String>()
        text.lineSequence().forEachIndexed { index, rawLine ->
            val line = rawLine.trim().lowercase()
            if (line.isEmpty() || line.startsWith("#")) return@forEachIndexed
            require(isValidHost(line)) { "Invalid blocklist hostname on line ${index + 1}" }
            hosts.add(line)
            require(hosts.size <= MAX_RULE_COUNT) { "Blocklist exceeds $MAX_RULE_COUNT rules" }
        }
        require(hosts.isNotEmpty()) { "Blocklist contains no host rules" }
        return hosts
    }

    fun isValidHost(host: String): Boolean {
        if (host.isEmpty() || host.length > MAX_LINE_LENGTH || host.endsWith('.')) return false
        if (!hostnamePattern.matches(host)) return false
        val labels = host.split('.')
        if (labels.size < 2 || host in knownPublicSuffixes) return false
        if (labels.any { label ->
                label.isEmpty() || label.length > 63 || label.startsWith('-') || label.endsWith('-')
            }
        ) return false
        return true
    }

    fun matches(host: String, blockedHosts: Set<String>): Boolean {
        var candidate = host.lowercase().trimEnd('.')
        while (candidate.isNotEmpty()) {
            if (candidate in blockedHosts) return true
            val dot = candidate.indexOf('.')
            if (dot < 0) break
            candidate = candidate.substring(dot + 1)
        }
        return false
    }
}
