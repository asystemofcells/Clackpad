package com.mdhv.horizkeeb

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView

/**
 * Minimal setup screen: enable the keyboard, grant the "Display over other apps"
 * permission (required for the full-height landscape side strips), and switch to
 * it. The IME itself has no UI for this, so this is the app's launcher entry.
 */
class SetupActivity : Activity() {

    private lateinit var status: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val d = resources.displayMetrics.density
        val pad = (24 * d).toInt()
        val gap = (12 * d).toInt()

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, pad)
        }
        root.addView(TextView(this).apply {
            text = "Horizontal Keeb"
            textSize = 22f
        })
        status = TextView(this).apply {
            setPadding(0, gap, 0, pad)
        }
        root.addView(status)

        root.addView(Button(this).apply {
            text = "1 · Enable keyboard"
            setOnClickListener { startActivity(Intent(Settings.ACTION_INPUT_METHOD_SETTINGS)) }
        })
        root.addView(Button(this).apply {
            text = "2 · Allow display over other apps"
            setOnClickListener {
                startActivity(
                    Intent(
                        Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                        Uri.parse("package:$packageName")
                    )
                )
            }
        })
        root.addView(Button(this).apply {
            text = "3 · Switch to BB Split"
            setOnClickListener {
                (getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager)
                    .showInputMethodPicker()
            }
        })
        root.addView(Button(this).apply {
            text = "⚙ Settings"
            setOnClickListener { startActivity(Intent(this@SetupActivity, SettingsActivity::class.java)) }
        })

        setContentView(root)
    }

    override fun onResume() {
        super.onResume()
        val ok = Settings.canDrawOverlays(this)
        status.text = buildString {
            append("Display-over-other-apps: ")
            append(if (ok) "granted ✓" else "NOT granted ✗")
            append("\n\n")
            append(
                if (ok)
                    "You're set. In landscape the keyboard appears as two full-" +
                        "height strips with your app in the center."
                else
                    "Grant step 2 for the full-height landscape side strips. " +
                        "Without it, the keyboard falls back to a docked layout."
            )
        }
    }
}
