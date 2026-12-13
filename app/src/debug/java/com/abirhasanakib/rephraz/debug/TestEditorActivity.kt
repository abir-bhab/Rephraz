// app/src/debug/java/com/abirhasanakib/rephraz/debug/TestEditorActivity.kt
package com.abirhasanakib.rephraz.debug

import android.app.Activity
import android.app.KeyguardManager
import android.os.Build
import android.os.Bundle
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.WindowManager
import android.widget.EditText
import android.widget.LinearLayout
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Debug-only minimal host Activity with a focused multi-line [EditText] used by
 * emulator instrumentation tests to exercise [com.abirhasanakib.rephraz.service.TextReplaceService]
 * end-to-end through the real Android Accessibility framework.
 */
class TestEditorActivity : Activity() {

    lateinit var editText: EditText
        private set

    /**
     * Records every intermediate and final text string ever present in [editText],
     * enabling assertions that AI instruction prompts never leak into the field.
     */
    val observedTexts: CopyOnWriteArrayList<String> = CopyOnWriteArrayList()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            setShowWhenLocked(true)
            setTurnScreenOn(true)
        }
        getSystemService(KeyguardManager::class.java)?.requestDismissKeyguard(this, null)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(32, 64, 32, 32)
        }

        editText = EditText(this).apply {
            id = android.R.id.edit
            hint = "Type message here"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
            isFocusable = true
            isFocusableInTouchMode = true
            minLines = 4
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
                override fun afterTextChanged(s: Editable?) {
                    observedTexts.add(s?.toString() ?: "")
                }
            })
        }

        container.addView(editText)
        setContentView(container)
        editText.requestFocus()
    }

    override fun onResume() {
        super.onResume()
        if (::editText.isInitialized && !editText.hasFocus()) {
            editText.requestFocus()
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus && ::editText.isInitialized && !editText.hasFocus()) {
            editText.requestFocus()
        }
    }
}
