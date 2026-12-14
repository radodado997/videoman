package com.videoman.tv

import android.content.Context
import android.util.Log
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.URL
import java.security.MessageDigest
import java.util.concurrent.Executors
import javax.net.ssl.HttpsURLConnection

/**
 * Checks a small public Supabase manifest and downloads a new list only when
 * its SHA-256 differs from the active list. The bundled asset remains the
 * fallback when neither a valid cache nor an update is available.
 */
class BlocklistUpdater(context: Context, private val adBlocker: AdBlocker) {

    private val appContext = context.applicationContext
    private val preferences = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun start() {
        updaterExecutor.execute {
            val cachedHash = loadCachedSnapshot()
            checkForUpdate(cachedHash)
        }
    }

    private fun loadCachedSnapshot(): String? {
        val cachedHash = preferences.getString(KEY_ACTIVE_HASH, null) ?: return null
        if (!SHA256_REGEX.matches(cachedHash)) {
            clearActiveHash()
            return null
        }

        val cachedFile = snapshotFile(cachedHash)
        return try {
            val cachedSize = cachedFile.length()
            if (!cachedFile.isFile || cachedSize <= 0L || cachedSize > MAX_LIST_BYTES.toLong()) {
                throw IOException("Cached blocklist is missing or has an invalid size")
            }
            val data = cachedFile.readBytes()
            if (sha256(data) != cachedHash) {
                throw IOException("Cached blocklist hash does not match")
            }
            val hosts = HostList.parse(data.toString(Charsets.UTF_8))
            adBlocker.replaceBlockedHosts(hosts)
            cachedHash
        } catch (error: Exception) {
            Log.w(TAG, "Ignoring invalid cached blocklist: ${error.message}")
            cachedFile.delete()
            clearActiveHash()
            null
        }
    }

    private fun checkForUpdate(cachedHash: String?) {
        val now = System.currentTimeMillis()
        val lastCheck = preferences.getLong(KEY_LAST_CHECK, 0L)
        val previousCheckSucceeded = preferences.getBoolean(KEY_LAST_CHECK_SUCCEEDED, false)
        val cooldown = if (previousCheckSucceeded) CHECK_INTERVAL_MS else RETRY_INTERVAL_MS
        if (lastCheck > 0L && now >= lastCheck && now - lastCheck < cooldown) return

        var checkSucceeded = false
        try {
            val bundledHash = sha256(appContext.assets.open(BUNDLED_LIST).use { it.readBytes() })
            val currentHash = cachedHash ?: bundledHash
            val manifestBytes = requestBytes(manifestUrl(), MAX_MANIFEST_BYTES)
            val manifest = parseManifest(manifestBytes)
            if (manifest.sha256 == currentHash) {
                checkSucceeded = true
                return
            }

            val listBytes = requestBytes(objectUrl(manifest.filePath), MAX_LIST_BYTES)
            if (listBytes.size != manifest.sizeBytes) {
                throw IOException("Downloaded blocklist size does not match manifest")
            }
            if (sha256(listBytes) != manifest.sha256) {
                throw IOException("Downloaded blocklist SHA-256 does not match manifest")
            }
            val hosts = HostList.parse(listBytes.toString(Charsets.UTF_8))
            if (hosts.size != manifest.ruleCount) {
                throw IOException("Downloaded blocklist rule count does not match manifest")
            }

            persistSnapshot(manifest.sha256, listBytes)
            adBlocker.replaceBlockedHosts(hosts)
            checkSucceeded = true
            Log.i(TAG, "Installed updated blocklist (${hosts.size} hosts)")
        } catch (error: Exception) {
            // Keep using the bundled list or the last known-good cached list.
            Log.w(TAG, "Blocklist update unavailable; retaining active rules: ${error.message}")
        } finally {
            preferences.edit()
                .putLong(KEY_LAST_CHECK, now)
                .putBoolean(KEY_LAST_CHECK_SUCCEEDED, checkSucceeded)
                .apply()
        }
    }

    private fun parseManifest(bytes: ByteArray): Manifest {
        val json = JSONObject(bytes.toString(Charsets.UTF_8))
        if (json.optInt("schemaVersion", -1) != SUPPORTED_SCHEMA_VERSION) {
            throw IOException("Unsupported blocklist manifest schema")
        }
        val hash = json.optString("sha256", "")
        if (!SHA256_REGEX.matches(hash)) throw IOException("Invalid blocklist hash in manifest")

        val size = json.optLong("sizeBytes", -1L)
        if (size <= 0L || size > MAX_LIST_BYTES.toLong()) {
            throw IOException("Invalid blocklist size in manifest")
        }

        val count = json.optInt("ruleCount", -1)
        if (count <= 0 || count > MAX_RULE_COUNT) {
            throw IOException("Invalid blocklist rule count in manifest")
        }

        val path = json.optString("filePath", "")
        val expectedPath = "blocklist/versions/$hash.txt"
        if (path != expectedPath) throw IOException("Unexpected blocklist object path")

        return Manifest(hash, size.toInt(), count, path)
    }

    private fun persistSnapshot(hash: String, data: ByteArray) {
        val directory = File(appContext.filesDir, CACHE_DIRECTORY)
        if (!directory.exists() && !directory.mkdirs()) {
            throw IOException("Could not create blocklist cache directory")
        }
        val destination = snapshotFile(hash)
        val temporary = File(directory, ".$hash.tmp")
        try {
            FileOutputStream(temporary).use { output ->
                output.write(data)
                output.fd.sync()
            }
            if (destination.exists() && !destination.delete()) {
                throw IOException("Could not replace cached blocklist")
            }
            if (!temporary.renameTo(destination)) {
                throw IOException("Could not atomically install downloaded blocklist")
            }
            if (!preferences.edit().putString(KEY_ACTIVE_HASH, hash).commit()) {
                destination.delete()
                throw IOException("Could not persist active blocklist hash")
            }
            directory.listFiles()
                ?.filter { it.isFile && it.name.startsWith("sha256-") && it != destination }
                ?.forEach { it.delete() }
        } finally {
            temporary.delete()
        }
    }

    private fun clearActiveHash() {
        preferences.edit().remove(KEY_ACTIVE_HASH).apply()
    }

    private fun snapshotFile(hash: String): File =
        File(File(appContext.filesDir, CACHE_DIRECTORY), "sha256-$hash.txt")

    private fun requestBytes(url: String, maximumBytes: Int): ByteArray {
        val parsedUrl = URL(url)
        if (parsedUrl.protocol != "https") throw IOException("Blocklist endpoint must use HTTPS")
        val connection = parsedUrl.openConnection() as? HttpsURLConnection
            ?: throw IOException("Could not create HTTPS connection")
        connection.connectTimeout = CONNECT_TIMEOUT_MS
        connection.readTimeout = READ_TIMEOUT_MS
        connection.requestMethod = "GET"
        connection.setRequestProperty("Accept", "application/json, text/plain")
        connection.setRequestProperty("Cache-Control", "no-cache")
        try {
            val status = connection.responseCode
            if (status !in 200..299) throw IOException("Blocklist server returned HTTP $status")
            val declaredLength = connection.contentLengthLong
            if (declaredLength > maximumBytes) throw IOException("Blocklist response exceeds size limit")
            connection.inputStream.use { input ->
                val output = ByteArrayOutputStream()
                val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                var total = 0
                while (true) {
                    val read = input.read(buffer)
                    if (read < 0) break
                    total += read
                    if (total > maximumBytes) throw IOException("Blocklist response exceeds size limit")
                    output.write(buffer, 0, read)
                }
                return output.toByteArray()
            }
        } finally {
            connection.disconnect()
        }
    }

    private fun manifestUrl(): String = "$SUPABASE_URL/storage/v1/object/public/$BUCKET/blocklist/current.json"

    private fun objectUrl(path: String): String =
        "$SUPABASE_URL/storage/v1/object/public/$BUCKET/$path"

    private fun sha256(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { byte ->
            "%02x".format(byte.toInt() and 0xff)
        }

    private data class Manifest(
        val sha256: String,
        val sizeBytes: Int,
        val ruleCount: Int,
        val filePath: String
    )

    companion object {
        private const val TAG = "BlocklistUpdater"
        private const val PREFS_NAME = "blocklist_update_state"
        private const val KEY_ACTIVE_HASH = "active_sha256"
        private const val KEY_LAST_CHECK = "last_check_millis"
        private const val KEY_LAST_CHECK_SUCCEEDED = "last_check_succeeded"
        private const val BUNDLED_LIST = "blocked_hosts.txt"
        private const val CACHE_DIRECTORY = "blocklist"
        private const val BUCKET = "videoman"
        private const val SUPABASE_URL = "https://dfminzaaavbbqlbqsadq.supabase.co"
        private const val SUPPORTED_SCHEMA_VERSION = 1
        private const val MAX_MANIFEST_BYTES = 64 * 1024
        private const val MAX_LIST_BYTES = 5 * 1024 * 1024
        private const val MAX_RULE_COUNT = 100_000
        private const val CONNECT_TIMEOUT_MS = 5_000
        private const val READ_TIMEOUT_MS = 8_000
        private const val CHECK_INTERVAL_MS = 24 * 60 * 60 * 1000L
        private const val RETRY_INTERVAL_MS = 60 * 60 * 1000L
        private val SHA256_REGEX = Regex("^[0-9a-f]{64}$")
        private val updaterExecutor = Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "videoman-blocklist-updater").apply { isDaemon = true }
        }
    }
}
