package com.example.ipscanner

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.Image
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.util.DisplayMetrics
import android.util.Log
import android.view.Display
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.Toast
import androidx.core.app.NotificationCompat
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.Text
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import kotlin.math.hypot

/**
 * Diğer uygulamaların ekranını yakalayıp tarar. Çerçeve/noktalar ekranın üstüne çizilir,
 * yüzen düğmeden tarama açılıp kapatılır.
 */
class ScreenScanService : Service() {

    private lateinit var wm: WindowManager
    private lateinit var engine: ScanEngine
    private val recognizer = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
    private val main = Handler(Looper.getMainLooper())

    private var projection: MediaProjection? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var reader: ImageReader? = null

    private var overlay: OverlayView? = null
    private var overlayLp: WindowManager.LayoutParams? = null
    private var widget: FloatingWidget? = null

    private var scanning = true
    private var busy = false

    // Gerçek ekran boyutu ve yakalama boyutu
    private var srcW = 0
    private var srcH = 0
    private var dpi = 0
    private var capW = 0
    private var capH = 0

    private val cycle = object : Runnable {
        override fun run() {
            if (!scanning || projection == null) return
            try {
                captureOnce()
            } catch (e: Exception) {
                Log.e(TAG, "captureOnce", e)
            }
            main.postDelayed(this, maxOf(200L, engine.settings.scanGapMs))
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    @Suppress("DEPRECATION")
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }
        if (projection != null) return START_NOT_STICKY

        val code = intent?.getIntExtra(EXTRA_CODE, 0) ?: 0
        val data = intent?.getParcelableExtra<Intent>(EXTRA_DATA)
        if (data == null) {
            stopSelf()
            return START_NOT_STICKY
        }

        wm = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        engine = ScanEngine.get(this)

        startForegroundCompat()

        try {
            val mpm = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
            val mp = mpm.getMediaProjection(code, data)
            projection = mp
            // Android 14+: sanal ekran oluşturmadan önce geri çağrı kaydedilmelidir
            mp.registerCallback(object : MediaProjection.Callback() {
                override fun onStop() {
                    main.post { stopSelf() }
                }
            }, main)

            readDisplay()
            buildCapture()
            addWindows()
            running = true
            scanning = true
            main.post(cycle)
        } catch (e: Exception) {
            Log.e(TAG, "başlatma hatası", e)
            Toast.makeText(this, "Ekran taraması başlatılamadı: ${e.javaClass.simpleName}", Toast.LENGTH_LONG).show()
            stopSelf()
        }
        return START_NOT_STICKY
    }

    private fun startForegroundCompat() {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= 26) {
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, "IP ekran taraması", NotificationManager.IMPORTANCE_LOW)
            )
        }
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE
        )
        val stop = PendingIntent.getService(
            this, 1,
            Intent(this, ScreenScanService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE
        )
        val n = NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("IP ekran taraması çalışıyor")
            .setContentText("Yüzen düğmeden açıp kapatabilirsiniz")
            .setSmallIcon(android.R.drawable.ic_menu_search)
            .setContentIntent(open)
            .addAction(android.R.drawable.ic_menu_close_clear_cancel, "Kapat", stop)
            .setOngoing(true)
            .build()
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(NOTIF_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
        } else {
            startForeground(NOTIF_ID, n)
        }
    }

    // ------------------------------------------------------------------
    // Ekran boyutu ve yakalama
    // ------------------------------------------------------------------
    @Suppress("DEPRECATION")
    private fun readDisplay() {
        val dm = getSystemService(Context.DISPLAY_SERVICE) as DisplayManager
        val display = dm.getDisplay(Display.DEFAULT_DISPLAY)
        val metrics = DisplayMetrics()
        display.getRealMetrics(metrics)
        srcW = metrics.widthPixels
        srcH = metrics.heightPixels
        dpi = metrics.densityDpi
    }

    private fun buildCapture() {
        val scale = engine.settings.screenScalePercent / 100f
        capW = maxOf(2, (srcW * scale).toInt())
        capH = maxOf(2, (srcH * scale).toInt())

        reader?.close()
        val r = ImageReader.newInstance(capW, capH, PixelFormat.RGBA_8888, 2)
        reader = r

        val vd = virtualDisplay
        if (vd == null) {
            virtualDisplay = projection!!.createVirtualDisplay(
                "ipscan", capW, capH, dpi,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                r.surface, null, null
            )
        } else {
            vd.resize(capW, capH, dpi)
            vd.setSurface(r.surface)
        }
    }

    private fun imageToBitmap(img: Image): Bitmap {
        val plane = img.planes[0]
        val pixelStride = plane.pixelStride
        val rowStride = plane.rowStride
        val rowPadding = rowStride - pixelStride * img.width
        val full = Bitmap.createBitmap(
            img.width + rowPadding / pixelStride, img.height, Bitmap.Config.ARGB_8888
        )
        full.copyPixelsFromBuffer(plane.buffer)
        if (rowPadding == 0) return full
        val cropped = Bitmap.createBitmap(full, 0, 0, img.width, img.height)
        full.recycle()
        return cropped
    }

    private fun captureOnce() {
        // Ekran döndüyse yakalamayı ve çizim penceresini yeni boyuta uyarla
        val oldW = srcW
        val oldH = srcH
        readDisplay()
        if (srcW != oldW || srcH != oldH) {
            buildCapture()
            updateOverlaySize()
            return
        }
        if (busy) return

        // Yeni kare varsa onu al; yoksa (ekran sabitlendiyse) bekleyen son kareyi yeniden değerlendir
        val img = reader?.acquireLatestImage()
        val bmp: Bitmap
        if (img != null) {
            bmp = try {
                imageToBitmap(img)
            } finally {
                img.close()
            }
            heldBmp?.recycle()
            heldBmp = null
        } else {
            bmp = heldBmp ?: return
            heldBmp = null
        }

        // Ekran hâlâ değişiyorsa (kaydırma, sayfa geçişi) kutular geride kalıp yanıltır:
        // o karede kutu çizilmez, ekran durulunca çizilir
        val sig = signature(bmp)
        val prev = prevSig
        val moving = prev != null && sigDiff(prev, sig) > 0.10f
        prevSig = sig

        busy = true
        val w = bmp.width
        val h = bmp.height
        recognizer.process(InputImage.fromBitmap(bmp, 0))
            .addOnSuccessListener { text -> handleResult(text, w, h, moving) }
            .addOnCompleteListener {
                busy = false
                if (moving) heldBmp = bmp else bmp.recycle()
            }
    }

    private var heldBmp: Bitmap? = null
    private var prevSig: IntArray? = null

    private fun signature(bmp: Bitmap): IntArray {
        val small = Bitmap.createScaledBitmap(bmp, 24, 48, true)
        val px = IntArray(24 * 48)
        small.getPixels(px, 0, 24, 0, 0, 24, 48)
        if (small !== bmp) small.recycle()
        return IntArray(px.size) { i ->
            val c = px[i]
            (Color.red(c) * 3 + Color.green(c) * 6 + Color.blue(c)) / 10
        }
    }

    private fun sigDiff(a: IntArray, b: IntArray): Float {
        if (a.size != b.size) return 1f
        var n = 0
        for (i in a.indices) if (Math.abs(a[i] - b[i]) > 24) n++
        return n.toFloat() / a.size
    }

    private fun handleResult(text: Text, w: Int, h: Int, moving: Boolean) {
        val ov = overlay ?: return
        if (!scanning) return
        try {
            ov.applySettings(engine.settings)
            val res = engine.process(text, w, h, ScanEngine.SOURCE_SCREEN)
            ov.setData(if (moving) emptyList() else res.boxes, w, h)
            syncTapWindows()
            widget?.count = engine.seen.size
        } catch (e: Exception) {
            Log.e(TAG, "handleResult", e)
        }
    }

    // ------------------------------------------------------------------
    // Pencereler: çizim katmanı ve yüzen düğme
    // ------------------------------------------------------------------
    @Suppress("DEPRECATION")
    private fun overlayType(): Int =
        if (Build.VERSION.SDK_INT >= 26) WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        else WindowManager.LayoutParams.TYPE_PHONE

    private fun dp(x: Int): Int = (x * resources.displayMetrics.density).toInt()

    private fun addWindows() {
        // Çerçeve/nokta katmanı: dokunmaları geçirir
        val ov = OverlayView(this, null)
        ov.screenMode = true
        ov.applySettings(engine.settings)
        val lp = WindowManager.LayoutParams(
            srcW, srcH, overlayType(),
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        )
        lp.gravity = Gravity.TOP or Gravity.START
        lp.x = 0
        lp.y = 0
        if (Build.VERSION.SDK_INT >= 28) {
            lp.layoutInDisplayCutoutMode =
                WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
        }
        wm.addView(ov, lp)
        overlay = ov
        overlayLp = lp
        ov.checkedLookup = { ip -> engine.checked.contains(ip) }

        // Yüzen düğme: dokunulabilir, sürüklenebilir
        val wd = FloatingWidget(this)
        wd.count = engine.seen.size
        val wlp = WindowManager.LayoutParams(
            dp(150), dp(44), overlayType(),
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        )
        wlp.gravity = Gravity.TOP or Gravity.START
        wlp.x = dp(16)
        wlp.y = dp(140)
        wd.onToggle = { toggleScan() }
        wd.onClose = { stopSelf() }
        wd.onDrag = { dx, dy ->
            wlp.x += dx
            wlp.y += dy
            try {
                wm.updateViewLayout(wd, wlp)
            } catch (e: Exception) {
                Log.e(TAG, "updateViewLayout", e)
            }
        }
        wm.addView(wd, wlp)
        widget = wd
    }

    private fun updateOverlaySize() {
        val ov = overlay ?: return
        val lp = overlayLp ?: return
        lp.width = srcW
        lp.height = srcH
        try {
            wm.updateViewLayout(ov, lp)
        } catch (e: Exception) {
            Log.e(TAG, "updateOverlaySize", e)
        }
    }

    private fun toggleScan() {
        scanning = !scanning
        widget?.scanning = scanning
        main.removeCallbacks(cycle)
        if (scanning) {
            virtualDisplay?.setSurface(reader?.surface)
            main.post(cycle)
        } else {
            virtualDisplay?.setSurface(null)
            overlay?.setData(emptyList(), 1, 1)
            heldBmp?.recycle()
            heldBmp = null
            prevSig = null
            syncTapWindows()
        }
    }

    // ------------------------------------------------------------------
    // Nokta dokunma pencereleri: yalnızca noktanın üzerinde küçük, dokunulabilir pencere.
    // Çizim katmanı dokunmayı alttaki uygulamaya geçirdiği için noktalar bunlarla işaretlenir.
    // ------------------------------------------------------------------
    private val tapViews = ArrayList<View>()
    private val tapLps = ArrayList<WindowManager.LayoutParams>()
    private val tapIps = ArrayList<String>()

    private fun clearTapWindows() {
        for (v in tapViews) {
            try { wm.removeView(v) } catch (e: Exception) { Log.e(TAG, "tap kaldırılamadı", e) }
        }
        tapViews.clear()
        tapLps.clear()
        tapIps.clear()
    }

    private fun syncTapWindows() {
        val ov = overlay ?: return
        val targets = if (scanning) ov.dotTargets() else emptyList()
        val size = dp(46)
        while (tapViews.size > targets.size) {
            val v = tapViews.removeAt(tapViews.size - 1)
            tapLps.removeAt(tapLps.size - 1)
            tapIps.removeAt(tapIps.size - 1)
            try { wm.removeView(v) } catch (e: Exception) { Log.e(TAG, "tap kaldırılamadı", e) }
        }
        for ((i, t) in targets.withIndex()) {
            val x = (t.second - size / 2f).toInt()
            val y = (t.third - size / 2f).toInt()
            if (i < tapViews.size) {
                tapIps[i] = t.first
                val lp = tapLps[i]
                if (Math.abs(lp.x - x) > 3 || Math.abs(lp.y - y) > 3) {
                    lp.x = x
                    lp.y = y
                    try { wm.updateViewLayout(tapViews[i], lp) } catch (e: Exception) { Log.e(TAG, "tap güncellenemedi", e) }
                }
            } else {
                val v = View(this)
                val lp = WindowManager.LayoutParams(
                    size, size, overlayType(),
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                        WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                        WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                    PixelFormat.TRANSLUCENT
                )
                lp.gravity = Gravity.TOP or Gravity.START
                lp.x = x
                lp.y = y
                v.setOnClickListener {
                    val idx = tapViews.indexOf(v)
                    if (idx >= 0) {
                        val now = engine.toggleChecked(tapIps[idx])
                        if (now != null) overlay?.invalidate()
                    }
                }
                try {
                    wm.addView(v, lp)
                    tapViews.add(v)
                    tapLps.add(lp)
                    tapIps.add(t.first)
                } catch (e: Exception) {
                    Log.e(TAG, "tap eklenemedi", e)
                }
            }
        }
    }

    override fun onDestroy() {
        running = false
        scanning = false
        main.removeCallbacksAndMessages(null)
        try {
            clearTapWindows()
        } catch (e: Exception) {
            Log.e(TAG, "tap temizliği", e)
        }
        try {
            overlay?.let { wm.removeView(it) }
        } catch (e: Exception) {
            Log.e(TAG, "overlay kaldırılamadı", e)
        }
        try {
            widget?.let { wm.removeView(it) }
        } catch (e: Exception) {
            Log.e(TAG, "widget kaldırılamadı", e)
        }
        overlay = null
        widget = null
        heldBmp?.recycle()
        heldBmp = null
        try {
            virtualDisplay?.release()
            reader?.close()
            projection?.stop()
        } catch (e: Exception) {
            Log.e(TAG, "temizlik", e)
        }
        virtualDisplay = null
        reader = null
        projection = null
        recognizer.close()
        super.onDestroy()
    }

    companion object {
        @Volatile
        var running = false

        const val ACTION_STOP = "com.example.ipscanner.STOP"
        const val EXTRA_CODE = "resultCode"
        const val EXTRA_DATA = "data"
        private const val CHANNEL_ID = "ipscan"
        private const val NOTIF_ID = 42
        private const val TAG = "IpScanner"
    }
}

/** Ekranda yüzen küçük düğme: [● IP 41 | ×]. Sol/orta kısım taramayı açıp kapatır, × servisi kapatır. */
class FloatingWidget(context: Context) : View(context) {

    var scanning = true
        set(v) {
            field = v
            invalidate()
        }

    var count = 0
        set(v) {
            field = v
            invalidate()
        }

    var onToggle: (() -> Unit)? = null
    var onClose: (() -> Unit)? = null
    var onDrag: ((Int, Int) -> Unit)? = null

    private val d = resources.displayMetrics.density
    private val bg = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(215, 30, 30, 30) }
    private val dot = Paint(Paint.ANTI_ALIAS_FLAG)
    private val txt = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textSize = 15f * d
        isFakeBoldText = true
    }
    private val sep = Paint().apply { color = Color.argb(90, 255, 255, 255); strokeWidth = 1f * d }

    private var downX = 0f
    private var downY = 0f
    private var lastX = 0f
    private var lastY = 0f
    private var dragging = false

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        canvas.drawRoundRect(0f, 0f, w, h, h / 2f, h / 2f, bg)

        dot.color = if (scanning) Color.rgb(0, 200, 83) else Color.rgb(150, 150, 150)
        canvas.drawCircle(h * 0.5f, h * 0.5f, h * 0.2f, dot)

        val fm = txt.fontMetrics
        val base = h / 2f - (fm.ascent + fm.descent) / 2f
        canvas.drawText("IP $count", h * 0.85f, base, txt)

        canvas.drawLine(w - h, h * 0.25f, w - h, h * 0.75f, sep)
        val xw = txt.measureText("×")
        canvas.drawText("×", w - h / 2f - xw / 2f, base, txt)
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.action) {
            MotionEvent.ACTION_DOWN -> {
                downX = e.rawX
                downY = e.rawY
                lastX = e.rawX
                lastY = e.rawY
                dragging = false
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                if (!dragging && hypot(e.rawX - downX, e.rawY - downY) > 10f * d) dragging = true
                if (dragging) {
                    val dx = (e.rawX - lastX).toInt()
                    val dy = (e.rawY - lastY).toInt()
                    if (dx != 0 || dy != 0) {
                        onDrag?.invoke(dx, dy)
                        lastX += dx
                        lastY += dy
                    }
                }
                return true
            }
            MotionEvent.ACTION_UP -> {
                if (!dragging) {
                    if (e.x > width - height) onClose?.invoke() else onToggle?.invoke()
                    performClick()
                }
                return true
            }
        }
        return super.onTouchEvent(e)
    }

    override fun performClick(): Boolean {
        return super.performClick()
    }
}
