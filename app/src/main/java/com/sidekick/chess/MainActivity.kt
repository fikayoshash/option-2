package com.sidekick.chess

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast

class MainActivity : Activity() {

    private val reqCapture = 41
    private val reqNotif = 42

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val d = resources.displayMetrics.density
        val pad = (20 * d).toInt()

        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, pad)
            setBackgroundColor(Color.parseColor("#0E2A2B"))
        }

        fun tv(s: String, size: Float, bold: Boolean = false): TextView {
            val t = TextView(this)
            t.text = s
            t.textSize = size
            t.setTextColor(Color.parseColor("#E8F1EE"))
            if (bold) t.setTypeface(t.typeface, Typeface.BOLD)
            t.setPadding(0, 0, 0, pad / 2)
            return t
        }

        fun btn(label: String, onClick: () -> Unit): Button {
            val b = Button(this)
            b.text = label
            b.isAllCaps = false
            b.setOnClickListener { onClick() }
            return b
        }

        col.addView(tv("Chess Sidekick", 26f, true))
        col.addView(
            tv(
                "Watches your chess app, suggests the best move, and warns you when a win is slipping away. " +
                    "It floats a small panel over your chess app and can draw an arrow on the board.",
                15f
            )
        )
        col.addView(tv("Setup", 17f, true))
        col.addView(
            tv(
                "1. Allow drawing over other apps.\n" +
                    "2. Tap Start, and accept the screen capture prompt.\n" +
                    "3. Open your chess app. In the panel tap Frame board and drag a square over the board.\n" +
                    "4. Start a new game, so the pieces are in their starting spots, and tap Learn pieces.\n" +
                    "5. Play. Advice appears in the panel.",
                14f
            )
        )
        col.addView(btn("1. Allow drawing over other apps") { openOverlaySettings() })
        col.addView(btn("2. Start") { start() })
        col.addView(btn("Stop") {
            startService(Intent(this, CaptureService::class.java).setAction(CaptureService.ACTION_STOP))
        })
        col.addView(
            tv(
                "\nFair play: chess sites ban engine help in live games against people. " +
                    "Use this for practice, bots and analysis.",
                13f
            )
        )

        val scroll = ScrollView(this)
        scroll.addView(col)
        setContentView(scroll)

        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), reqNotif)
        }
    }

    private fun openOverlaySettings() {
        val i = Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName"))
        startActivity(i)
    }

    private fun start() {
        if (!Settings.canDrawOverlays(this)) {
            Toast.makeText(this, "Allow drawing over other apps first.", Toast.LENGTH_LONG).show()
            openOverlaySettings()
            return
        }
        val mpm = getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        @Suppress("DEPRECATION")
        startActivityForResult(mpm.createScreenCaptureIntent(), reqCapture)
    }

    @Suppress("DEPRECATION")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != reqCapture) return
        if (resultCode == RESULT_OK && data != null) {
            val i = Intent(this, CaptureService::class.java)
            i.putExtra("code", resultCode)
            i.putExtra("data", data)
            startForegroundService(i)
            moveTaskToBack(true)
        } else {
            Toast.makeText(this, "Screen capture was not allowed.", Toast.LENGTH_LONG).show()
        }
    }
}
