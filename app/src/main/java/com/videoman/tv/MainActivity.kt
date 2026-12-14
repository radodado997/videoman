package com.videoman.tv

import android.content.Intent
import android.os.Bundle
import android.view.inputmethod.EditorInfo
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.ListView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.edit

/**
 * TV-friendly launcher screen for entering a video/embed URL and reopening
 * recently played URLs.
 */
class MainActivity : AppCompatActivity() {

    companion object {
        private const val PREFS_NAME = "videoman_prefs"
        private const val KEY_RECENT = "recent_urls"
        private const val MAX_RECENT = 15
    }

    private lateinit var urlInput: EditText
    private lateinit var recentList: ListView
    private val recentUrls = mutableListOf<String>()
    private lateinit var adapter: ArrayAdapter<String>

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        urlInput = findViewById(R.id.urlInput)
        recentList = findViewById(R.id.recentList)
        val openButton: Button = findViewById(R.id.openButton)

        loadRecent()
        adapter = ArrayAdapter(this, android.R.layout.simple_list_item_1, recentUrls)
        recentList.adapter = adapter

        openButton.setOnClickListener {
            launchUrl(urlInput.text.toString())
        }

        urlInput.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_GO || actionId == EditorInfo.IME_ACTION_DONE) {
                launchUrl(urlInput.text.toString())
                true
            } else {
                false
            }
        }

        recentList.setOnItemClickListener { _, _, position, _ ->
            launchUrl(recentUrls[position])
        }
    }

    private fun launchUrl(raw: String) {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return
        val normalized = if (trimmed.startsWith("http://") || trimmed.startsWith("https://")) {
            trimmed
        } else {
            "https://$trimmed"
        }
        saveRecent(normalized)
        val intent = Intent(this, PlayerActivity::class.java).apply {
            putExtra(PlayerActivity.EXTRA_URL, normalized)
        }
        startActivity(intent)
    }

    private fun loadRecent() {
        val prefs = getSharedPreferences(PREFS_NAME, MODE_PRIVATE)
        val saved = prefs.getString(KEY_RECENT, "") ?: ""
        recentUrls.clear()
        if (saved.isNotEmpty()) {
            recentUrls.addAll(saved.split("\n").filter { it.isNotBlank() })
        }
    }

    private fun saveRecent(url: String) {
        recentUrls.remove(url)
        recentUrls.add(0, url)
        if (recentUrls.size > MAX_RECENT) {
            recentUrls.subList(MAX_RECENT, recentUrls.size).clear()
        }
        adapter.notifyDataSetChanged()
        getSharedPreferences(PREFS_NAME, MODE_PRIVATE).edit {
            putString(KEY_RECENT, recentUrls.joinToString("\n"))
        }
    }
}
