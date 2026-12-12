package com.sidekick.chess

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.Looper
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.util.Base64
import android.util.DisplayMetrics
import android.util.Log
import android.view.ContextThemeWrapper
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.webkit.JavascriptInterface
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import org.json.JSONObject
import java.io.BufferedWriter
import java.io.File
import androidx.webkit.WebViewAssetLoader
import kotlin.math.abs

class CaptureService : Service() {

    companion object {
        const val TAG = "Sidekick"
        const val CHANNEL = "sidekick"
        const val NOTIF_ID = 7
        const val ACTION_STOP = "com.sidekick.chess.STOP"
        const val BOARD_PX = 256
    }

    private val main = Handler(Looper.getMainLooper())
    private var workerThread: HandlerThread? = null
    private var worker: Handler? = null

    private lateinit var wm: WindowManager
    private lateinit var ui: Context

    private var projection: MediaProjection? = null
    private var vDisplay: VirtualDisplay? = null
    private var reader: ImageReader? = null
    private var sw = 0
    private var sh = 0
    private var dpi = 0

    private var full: Bitmap? = null
    private var px = IntArray(0)

    @Volatile private var rect: BoardRect? = null
    @Volatile private var arrowOn = false
    @Volatile private var arrowShown = false
    @Volatile private var force = false
    @Volatile private var dirty = false
    @Volatile private var running = false
    private var closing = false

    private var web: WebView? = null
    private var panel: LinearLayout? = null
    private var panelParams: WindowManager.LayoutParams? = null
    private var arrowView: ArrowView? = null
    private var frameView: FrameView? = null
    private var island: TextView? = null
    private var engineProc: Process? = null
    private var engineIn: BufferedWriter? = null
    private var panelX = 0
    @Volatile private var paused = false
    @Volatile private var panelOpen = false

    private val density: Float get() = resources.displayMetrics.density
    private val handleH: Int get() = (26 * density).toInt()

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            shutdown()
            return START_NOT_STICKY
        }
        if (running || intent == null) return START_NOT_STICKY

        startAsForeground()
        val code = intent.getIntExtra("code", 0)
        val data = readData(intent)
        if (data == null) {
            shutdown()
            return START_NOT_STICKY
        }
        try {
            setup(code, data)
        } catch (e: Exception) {
            Log.e(TAG, "setup failed", e)
            Toast.makeText(this, "Could not start: " + e.message, Toast.LENGTH_LONG).show()
            shutdown()
        }
        return START_NOT_STICKY
    }

    @Suppress("DEPRECATION")
    private fun readData(i: Intent): Intent? =
        if (Build.VERSION.SDK_INT >= 33) i.getParcelableExtra("data", Intent::class.java)
        else i.getParcelableExtra("data")

    private fun startAsForeground() {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "Chess Sidekick", NotificationManager.IMPORTANCE_LOW))
        val stop = PendingIntent.getService(
            this, 1,
            Intent(this, CaptureService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        @Suppress("DEPRECATION")
        val n = Notification.Builder(this, CHANNEL)
            .setContentTitle("Chess Sidekick is running")
            .setContentText("It is reading the board on your screen.")
            .setSmallIcon(android.R.drawable.ic_menu_view)
            .setOngoing(true)
            .addAction(android.R.drawable.ic_menu_close_clear_cancel, "Stop", stop)
            .build()
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(NOTIF_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
        } else {
            startForeground(NOTIF_ID, n)
        }
    }

    @Suppress("DEPRECATION")
    private fun measureScreen() {
        dpi = resources.displayMetrics.densityDpi
        if (Build.VERSION.SDK_INT >= 30) {
            val b = wm.maximumWindowMetrics.bounds
            sw = b.width(); sh = b.height()
        } else {
            val m = DisplayMetrics()
            wm.defaultDisplay.getRealMetrics(m)
            sw = m.widthPixels; sh = m.heightPixels
        }
    }

    private fun setup(code: Int, data: Intent) {
        wm = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        ui = ContextThemeWrapper(this, android.R.style.Theme_Material)
        measureScreen()

        val t = HandlerThread("sidekick-worker")
        t.start()
        workerThread = t
        worker = Handler(t.looper)

        val mpm = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        val p = mpm.getMediaProjection(code, data)
        projection = p
        p.registerCallback(object : MediaProjection.Callback() {
            override fun onStop() {
                main.post { shutdown() }
            }
        }, main)

        val r = ImageReader.newInstance(sw, sh, PixelFormat.RGBA_8888, 2)
        reader = r
        vDisplay = p.createVirtualDisplay(
            "sidekick", sw, sh, dpi,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
            r.surface, null, null
        )

        loadRect()
        buildArrow()
        buildPanel()
        buildIsland()
        running = true
        force = true
        worker?.postDelayed(loop, 1200)
    }

    // ---------- saved board square ----------

    private fun loadRect() {
        val p = getSharedPreferences("sidekick", MODE_PRIVATE)
        if (p.getInt("sw", 0) == sw && p.getInt("sh", 0) == sh && p.getInt("s", 0) > 0) {
            rect = BoardRect(p.getInt("x", 0), p.getInt("y", 0), p.getInt("s", 0))
        }
    }

    private fun saveRect(r: BoardRect) {
        getSharedPreferences("sidekick", MODE_PRIVATE).edit()
            .putInt("x", r.x).putInt("y", r.y).putInt("s", r.s)
            .putInt("sw", sw).putInt("sh", sh).apply()
    }

    // ---------- overlay windows ----------

    private fun overlayParams(touchable: Boolean): WindowManager.LayoutParams {
        var flags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
            WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS
        if (!touchable) flags = flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            flags,
            PixelFormat.TRANSLUCENT
        )
        lp.gravity = Gravity.TOP or Gravity.START
        if (Build.VERSION.SDK_INT >= 28) {
            lp.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
        }
        return lp
    }

    private fun buildArrow() {
        val v = ArrowView(ui)
        v.rect = rect
        v.visibility = View.GONE
        arrowView = v
        wm.addView(v, overlayParams(false))
    }

    private fun buildPanel() {
        val w = WebView(ui)
        web = w
        w.settings.javaScriptEnabled = true
        w.settings.domStorageEnabled = true
        w.settings.mediaPlaybackRequiresUserGesture = false
        w.setBackgroundColor(Color.parseColor("#0E2A2B"))
        w.addJavascriptInterface(Bridge(), "Android")
        val loader = WebViewAssetLoader.Builder()
            .addPathHandler("/assets/", WebViewAssetLoader.AssetsPathHandler(this))
            .build()
        w.webViewClient = object : WebViewClient() {
            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
                val path = request.url.path ?: ""
                if (path.endsWith(".wasm") && path.startsWith("/assets/")) {
                    try {
                        return WebResourceResponse("application/wasm", null, assets.open(path.removePrefix("/assets/")))
                    } catch (e: Exception) {
                        Log.w(TAG, "wasm asset missing: $path")
                    }
                }
                return loader.shouldInterceptRequest(request.url)
            }
        }
        w.loadUrl("https://appassets.androidplatform.net/assets/index.html")

        val handle = TextView(ui)
        handle.text = "\u2261  drag to move"
        handle.gravity = Gravity.CENTER
        handle.textSize = 11f
        handle.setTextColor(Color.parseColor("#8FB0AA"))
        handle.setBackgroundColor(Color.parseColor("#143638"))

        val root = LinearLayout(ui)
        root.orientation = LinearLayout.VERTICAL
        root.addView(handle, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, handleH))
        root.addView(w, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        panel = root

        val width = (310 * density).toInt().coerceAtMost(sw - (16 * density).toInt())
        val lp = WindowManager.LayoutParams(
            width,
            (360 * density).toInt(),
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        )
        lp.gravity = Gravity.TOP or Gravity.START
        panelX = (sw - width) / 2
        lp.x = -3 * sw
        lp.y = (80 * density).toInt()
        panelParams = lp

        var sx = 0f
        var sy = 0f
        var ox = 0
        var oy = 0
        handle.setOnTouchListener { _, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> { sx = e.rawX; sy = e.rawY; ox = lp.x; oy = lp.y }
                MotionEvent.ACTION_MOVE -> {
                    lp.x = ox + (e.rawX - sx).toInt()
                    lp.y = oy + (e.rawY - sy).toInt()
                    try { wm.updateViewLayout(root, lp) } catch (ex: Exception) { }
                }
            }
            true
        }
        wm.addView(root, lp)
    }

    private fun showFrame() {
        if (frameView != null) return
        setPanelOpen(false)
        paused = true
        island?.visibility = View.GONE
        arrowView?.visibility = View.GONE
        val fv = FrameView(ui, rect, sw, sh) { result ->
            frameView?.let { try { wm.removeView(it) } catch (e: Exception) { } }
            frameView = null
            island?.visibility = View.VISIBLE
            paused = false
            if (arrowOn) arrowView?.visibility = View.VISIBLE
            if (result != null) {
                rect = result
                saveRect(result)
                arrowView?.rect = result
                arrowView?.invalidate()
                force = true
                dirty = true
                web?.evaluateJavascript("window.onFramed&&window.onFramed()", null)
            }
        }
        frameView = fv
        wm.addView(fv, overlayParams(true))
    }

    // ---------- the small pill at the top, and the full panel ----------

    private fun setPanelOpen(open: Boolean) {
        val lp = panelParams ?: return
        val root = panel ?: return
        panelOpen = open
        if (open) {
            lp.x = panelX
            lp.flags = lp.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE.inv()
            paused = true
        } else {
            lp.x = -3 * sw
            lp.flags = lp.flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
            paused = false
            force = true
        }
        try { wm.updateViewLayout(root, lp) } catch (e: Exception) { }
    }

    private fun styleIsland(tv: TextView, level: Int) {
        val bg = GradientDrawable()
        bg.cornerRadius = 40f * density
        when (level) {
            1 -> { bg.setColor(0xFFFFB938.toInt()); tv.setTextColor(0xFF2A1D00.toInt()) }
            2 -> { bg.setColor(0xFFFF5D5D.toInt()); tv.setTextColor(0xFF2A0505.toInt()) }
            else -> { bg.setColor(0xF2000000.toInt()); tv.setTextColor(Color.WHITE) }
        }
        tv.background = bg
    }

    private fun buildIsland() {
        val tv = TextView(ui)
        tv.text = "Tap to set up"
        tv.textSize = 14f
        tv.setTypeface(tv.typeface, Typeface.BOLD)
        tv.gravity = Gravity.CENTER
        tv.maxLines = 1
        tv.ellipsize = TextUtils.TruncateAt.END
        tv.maxWidth = (240 * density).toInt()
        val ph = (16 * density).toInt()
        val pv = (7 * density).toInt()
        tv.setPadding(ph, pv, ph, pv)
        styleIsland(tv, 0)
        tv.setOnClickListener { togglePanel() }
        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        )
        lp.gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
        lp.y = (4 * density).toInt()
        if (Build.VERSION.SDK_INT >= 28) {
            lp.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
        }
        island = tv
        wm.addView(tv, lp)
    }

    private fun togglePanel() {
        if (panelOpen) {
            setPanelOpen(false)
            return
        }
        // read the board one last time, then open the panel and pause reading
        force = true
        worker?.post {
            try { step() } catch (e: Throwable) { Log.e(TAG, "step", e) }
            main.post { setPanelOpen(true) }
        }
    }

    // ---------- capture loop (worker thread) ----------

    private val loop = object : Runnable {
        override fun run() {
            if (!running) return
            try { step() } catch (e: Throwable) { Log.e(TAG, "step", e) }
            worker?.postDelayed(this, if (arrowOn) 1000L else 500L)
        }
    }

    private fun step() {
        if (paused) return
        val r = rect ?: return
        val hide = arrowOn && arrowShown
        if (hide) {
            main.post { arrowView?.visibility = View.INVISIBLE }
            Thread.sleep(260)
        }
        val img = reader?.acquireLatestImage()
        if (img != null) {
            try {
                val plane = img.planes[0]
                val rowStride = plane.rowStride
                val pixelStride = plane.pixelStride
                val bw = rowStride / pixelStride
                var bmp = full
                if (bmp == null || bmp.width != bw || bmp.height != img.height) {
                    bmp = Bitmap.createBitmap(bw, img.height, Bitmap.Config.ARGB_8888)
                    full = bmp
                }
                val buf = plane.buffer
                buf.rewind()
                bmp!!.copyPixelsFromBuffer(buf)
                dirty = true
            } finally {
                img.close()
            }
        }
        if (hide) main.post { arrowView?.visibility = View.VISIBLE }
        if (dirty || force) {
            sendBoard(r)
            dirty = false
            force = false
        }
    }

    /** Crops the board out of the latest screen frame, box-averages it to 256x256 RGB and hands it to the page. */
    private fun sendBoard(r: BoardRect) {
        val bmp = full ?: return
        val x = r.x.coerceIn(0, bmp.width - 1)
        val y = r.y.coerceIn(0, bmp.height - 1)
        val s = minOf(r.s, bmp.width - x, bmp.height - y)
        if (s < 64) return
        if (px.size != s * s) px = IntArray(s * s)
        bmp.getPixels(px, 0, s, x, y, s, s)

        val out = ByteArray(BOARD_PX * BOARD_PX * 3)
        val scale = s.toFloat() / BOARD_PX
        var k = 0
        for (oy in 0 until BOARD_PX) {
            val y0 = (oy * scale).toInt()
            val y1 = maxOf(y0 + 1, ((oy + 1) * scale).toInt()).coerceAtMost(s)
            for (ox in 0 until BOARD_PX) {
                val x0 = (ox * scale).toInt()
                val x1 = maxOf(x0 + 1, ((ox + 1) * scale).toInt()).coerceAtMost(s)
                var rs = 0; var gs = 0; var bs = 0
                for (yy in y0 until y1) {
                    val row = yy * s
                    for (xx in x0 until x1) {
                        val p = px[row + xx]
                        rs += (p shr 16) and 255
                        gs += (p shr 8) and 255
                        bs += p and 255
                    }
                }
                val n = maxOf(1, (y1 - y0) * (x1 - x0))
                out[k++] = (rs / n).toByte()
                out[k++] = (gs / n).toByte()
                out[k++] = (bs / n).toByte()
            }
        }
        val b64 = Base64.encodeToString(out, Base64.NO_WRAP)
        main.post { web?.evaluateJavascript("window.onNativeBoard&&window.onNativeBoard('$b64')", null) }
    }

    // ---------- native Stockfish process ----------

    private fun enginePath(): String = applicationInfo.nativeLibraryDir + "/libstockfish.so"

    @Synchronized
    private fun launchEngine(): Boolean {
        killEngine()
        val f = File(enginePath())
        if (!f.exists()) return false
        return try {
            val p = ProcessBuilder(f.absolutePath).redirectErrorStream(true).start()
            engineProc = p
            engineIn = p.outputStream.bufferedWriter()
            val t = Thread {
                try {
                    p.inputStream.bufferedReader().forEachLine { line ->
                        val js = "window.onEngineLine&&window.onEngineLine(" + JSONObject.quote(line) + ")"
                        main.post { web?.evaluateJavascript(js, null) }
                    }
                } catch (e: Exception) {
                    Log.w(TAG, "engine reader ended", e)
                }
                main.post { web?.evaluateJavascript("window.onEngineExit&&window.onEngineExit()", null) }
            }
            t.isDaemon = true
            t.start()
            true
        } catch (e: Exception) {
            Log.e(TAG, "engine start failed", e)
            false
        }
    }

    @Synchronized
    private fun sendToEngine(cmd: String) {
        try {
            engineIn?.let { it.write(cmd); it.write("\n"); it.flush() }
        } catch (e: Exception) {
            Log.w(TAG, "engine write failed", e)
        }
    }

    @Synchronized
    private fun killEngine() {
        try { engineIn?.write("quit\n"); engineIn?.flush() } catch (e: Exception) { }
        try { engineProc?.destroy() } catch (e: Exception) { }
        engineProc = null
        engineIn = null
    }

    // ---------- bridge used by the page ----------

    inner class Bridge {
        @JavascriptInterface fun isFramed(): Boolean = rect != null

        @JavascriptInterface fun hasNativeEngine(): Boolean = File(enginePath()).exists()

        @JavascriptInterface fun engineStart(): Boolean = launchEngine()

        @JavascriptInterface fun engineSend(cmd: String) { sendToEngine(cmd) }

        @JavascriptInterface fun engineStop() { killEngine() }

        @JavascriptInterface fun cpuCount(): Int = Runtime.getRuntime().availableProcessors()

        @JavascriptInterface fun startFrame() { main.post { showFrame() } }

        @JavascriptInterface fun requestFrame() { force = true }

        @JavascriptInterface fun setArrow(r1: Int, c1: Int, r2: Int, c2: Int, mine: Boolean) {
            main.post {
                arrowView?.let {
                    it.arrow = intArrayOf(r1, c1, r2, c2)
                    it.mine = mine
                    it.invalidate()
                }
                arrowShown = true
            }
        }

        @JavascriptInterface fun clearArrow() {
            main.post {
                arrowView?.let { it.arrow = null; it.invalidate() }
                arrowShown = false
            }
        }

        @JavascriptInterface fun setArrowEnabled(on: Boolean) {
            arrowOn = on
            main.post { arrowView?.visibility = if (on) View.VISIBLE else View.GONE }
        }

        @JavascriptInterface fun resize(h: Int) {
            main.post {
                val lp = panelParams ?: return@post
                val root = panel ?: return@post
                val want = handleH + (h * density).toInt()
                val capped = want.coerceAtMost(sh - (80 * density).toInt())
                if (abs(lp.height - capped) > 2) {
                    lp.height = capped
                    try { wm.updateViewLayout(root, lp) } catch (e: Exception) { }
                }
            }
        }

        @JavascriptInterface fun vibrate(level: Int) { buzz(level) }

        @JavascriptInterface fun setIsland(text: String, level: Int) {
            main.post { island?.let { it.text = text; styleIsland(it, level) } }
        }

        @JavascriptInterface fun closePanel() { main.post { setPanelOpen(false) } }

        @JavascriptInterface fun stop() { main.post { shutdown() } }
    }

    private fun buzz(level: Int) {
        try {
            val pattern = if (level >= 2) longArrayOf(0, 220, 100, 220) else longArrayOf(0, 160)
            val v: Vibrator = if (Build.VERSION.SDK_INT >= 31) {
                getSystemService(VibratorManager::class.java).defaultVibrator
            } else {
                @Suppress("DEPRECATION")
                (getSystemService(Context.VIBRATOR_SERVICE) as Vibrator)
            }
            v.vibrate(VibrationEffect.createWaveform(pattern, -1))
        } catch (e: Exception) {
            Log.w(TAG, "vibrate failed", e)
        }
    }

    // ---------- teardown ----------

    private fun shutdown() {
        if (closing) return
        closing = true
        running = false
        worker?.removeCallbacksAndMessages(null)
        try { vDisplay?.release() } catch (e: Exception) { }
        try { reader?.close() } catch (e: Exception) { }
        try { projection?.stop() } catch (e: Exception) { }
        frameView?.let { try { wm.removeView(it) } catch (e: Exception) { } }
        arrowView?.let { try { wm.removeView(it) } catch (e: Exception) { } }
        panel?.let { try { wm.removeView(it) } catch (e: Exception) { } }
        island?.let { try { wm.removeView(it) } catch (e: Exception) { } }
        killEngine()
        try { web?.destroy() } catch (e: Exception) { }
        workerThread?.quitSafely()
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        shutdown()
        super.onDestroy()
    }
}
