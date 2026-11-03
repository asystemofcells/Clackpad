package xyz.mdhv.clackpad

import android.app.Activity
import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.os.Bundle
import android.view.Gravity
import android.widget.LinearLayout
import android.widget.TextView

/** Placeholder for the Extensions section; the real screen replaces this body. */
class ExtensionsActivity : Activity() {
    override fun attachBaseContext(base: Context) = super.attachBaseContext(AppLocale.wrap(base))

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val d = resources.displayMetrics.density
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setBackgroundColor(Color.BLACK)
            setPadding((18*d).toInt(), (18*d).toInt(), (18*d).toInt(), (18*d).toInt())
        }
        root.addView(TextView(this).apply {
            text = getString(R.string.tile_extensions); textSize = 19f; setTextColor(Color.parseColor("#F2F2F2"))
            setTypeface(null, Typeface.BOLD); isAccessibilityHeading = true
        })
        root.addView(TextView(this).apply {
            text = getString(R.string.ext_empty); textSize = 14f; setTextColor(Color.parseColor("#8B8BA0")); gravity = Gravity.CENTER
        }, LinearLayout.LayoutParams(-1, 0, 1f))
        setContentView(root)
    }
}
