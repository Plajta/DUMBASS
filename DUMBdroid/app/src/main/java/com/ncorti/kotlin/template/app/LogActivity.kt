package com.ncorti.kotlin.template.app

import android.os.Bundle
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch
import android.text.method.ScrollingMovementMethod
import android.widget.TextView

class LogActivity : AppCompatActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_log)
        
        val app = application as MeshApp
        val textLog = findViewById<TextView>(R.id.text_full_log)

        lifecycleScope.launch {
            app.bleManager.statusLog.collect { log ->
                textLog.text = log
            }
        }
    }
}
