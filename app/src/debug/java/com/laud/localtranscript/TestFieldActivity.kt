package com.laud.localtranscript

import android.os.Bundle
import android.view.WindowManager
import android.widget.EditText
import androidx.appcompat.app.AppCompatActivity

/** Debug builds only: one focused text field, pre-filled from [EXTRA_TEXT], with the cursor at the end. */
class TestFieldActivity : AppCompatActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_test_field)
        window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE)
        findViewById<EditText>(R.id.field).apply {
            setText(intent.getStringExtra(EXTRA_TEXT).orEmpty())
            setSelection(text.length)
            requestFocus()
        }
    }

    companion object { const val EXTRA_TEXT = "text" }
}
