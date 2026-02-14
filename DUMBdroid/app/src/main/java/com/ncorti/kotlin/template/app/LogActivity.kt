package com.ncorti.kotlin.template.app

import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.text.Spannable
import android.text.SpannableString
import android.text.style.BackgroundColorSpan
import android.text.style.ForegroundColorSpan
import android.widget.EditText
import android.widget.ImageButton
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.widget.addTextChangedListener
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch

class LogActivity : AppCompatActivity() {

    private var currentLog = ""
    private var searchQuery = ""
    private var isUserInteracting = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_log)
        
        val app = application as MeshApp
        val textLog = findViewById<TextView>(R.id.text_full_log)
        val scrollView = findViewById<ScrollView>(R.id.scroll_view)
        val editSearch = findViewById<EditText>(R.id.edit_search)

        // Detect if user is interacting (holding finger on screen)
        scrollView.setOnTouchListener { _, event ->
            when (event.action) {
                android.view.MotionEvent.ACTION_DOWN,
                android.view.MotionEvent.ACTION_MOVE -> isUserInteracting = true
                android.view.MotionEvent.ACTION_UP,
                android.view.MotionEvent.ACTION_CANCEL -> isUserInteracting = false
            }
            false // Let ScrollView handle the scroll
        }

        findViewById<ImageButton>(R.id.btn_back).setOnClickListener {
            finish()
        }

        findViewById<ImageButton>(R.id.btn_share).setOnClickListener {
            val shareIntent = Intent().apply {
                action = Intent.ACTION_SEND
                type = "text/plain"
                putExtra(Intent.EXTRA_TEXT, currentLog)
            }
            startActivity(Intent.createChooser(shareIntent, "Share Logs"))
        }

        editSearch.addTextChangedListener {
            searchQuery = it.toString()
            updateHighlight(textLog)
        }

        editSearch.setOnFocusChangeListener { _, hasFocus ->
            // Prevent TextView from stealing focus when typing
            textLog.setTextIsSelectable(!hasFocus)
        }

        lifecycleScope.launch {
            app.bleManager.statusLog.collect { log ->
                val savedScrollY = scrollView.scrollY

                currentLog = log
                updateHighlight(textLog)
                
                // Restore position immediately to prevent jump-to-top
                scrollView.post {
                    scrollView.scrollY = savedScrollY
                    
                    // Dumb Auto-Scroll: Scroll to bottom UNLESS user is touching
                    if (!isUserInteracting && !editSearch.hasFocus()) {
                        scrollView.fullScroll(ScrollView.FOCUS_DOWN)
                    }
                }
            }
        }
    }

    private fun updateHighlight(textView: TextView) {
        val spannable = SpannableString(currentLog)

        // Highlight Search
        if (searchQuery.isNotEmpty()) {
            var start = currentLog.indexOf(searchQuery, ignoreCase = true)
            while (start >= 0) {
                val end = start + searchQuery.length
                spannable.setSpan(BackgroundColorSpan(Color.YELLOW), start, end, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
                spannable.setSpan(ForegroundColorSpan(Color.BLACK), start, end, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
                start = currentLog.indexOf(searchQuery, end, ignoreCase = true)
            }
        }
        
        textView.text = spannable
    }
}
