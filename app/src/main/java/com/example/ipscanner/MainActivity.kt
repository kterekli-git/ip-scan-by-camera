package com.example.ipscanner

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.util.Log
import android.util.Size
import android.view.WindowManager
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.ListView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.core.resolutionselector.AspectRatioStrategy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.Text
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

class MainActivity : AppCompatActivity() {

    private lateinit var previewView: PreviewView
    private lateinit var overlay: OverlayView
    private lateinit var countText: TextView
    private lateinit var lastText: TextView
    private lateinit var btnScreen: Button
    private lateinit var executor: ExecutorService
    private lateinit var engine: ScanEngine
    private lateinit var settings: AppSettings

    private val recognizer = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)

    private var lastAnalysisAt = 0L

    private val permissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            if (granted) startCamera()
            else Toast.makeText(this, "Kamera izni gerekli", Toast.LENGTH_LONG).show()
        }

    // Bildirim izni (Android 13+): ekran taramasının bildirimi görünsün diye istenir, reddedilse de devam edilir
    private val notificationLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) {
            requestProjection()
        }

    // Ekran yakalama izni sonucu
    private val projectionLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
            val data = r.data
            if (r.resultCode == RESULT_OK && data != null) {
                val i = Intent(this, ScreenScanService::class.java)
                i.putExtra(ScreenScanService.EXTRA_CODE, r.resultCode)
                i.putExtra(ScreenScanService.EXTRA_DATA, data)
                ContextCompat.startForegroundService(this, i)
                Toast.makeText(
                    this,
                    "Ekran taraması başladı. Taranacak uygulamaya geçin; yüzen düğmeden açıp kapatabilirsiniz.",
                    Toast.LENGTH_LONG
                ).show()
                btnScreen.postDelayed({ updateScreenButton() }, 800)
                moveTaskToBack(true)
            } else {
                Toast.makeText(this, "Ekran yakalama izni verilmedi", Toast.LENGTH_LONG).show()
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        // Uygulama açıkken ekran kararmasın / kapanmasın
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        installCrashLogger()
        checkPreviousExit()

        engine = ScanEngine.get(this)
        settings = engine.settings

        previewView = findViewById(R.id.previewView)
        previewView.scaleType = PreviewView.ScaleType.FIT_CENTER
        overlay = findViewById(R.id.overlay)
        overlay.onTap = { ip -> toggleChecked(ip) }
        overlay.applySettings(settings)
        countText = findViewById(R.id.countText)
        lastText = findViewById(R.id.lastText)
        btnScreen = findViewById(R.id.btnScreen)
        executor = Executors.newSingleThreadExecutor()

        updateCount()

        findViewById<Button>(R.id.btnList).setOnClickListener { showList() }
        findViewById<Button>(R.id.btnShare).setOnClickListener { shareList() }
        findViewById<Button>(R.id.btnImport).setOnClickListener { showImport() }
        findViewById<Button>(R.id.btnReset).setOnClickListener { confirmReset() }
        findViewById<Button>(R.id.btnSettings).setOnClickListener {
            SettingsPanel.show(this, settings) {
                overlay.applySettings(settings)
                updateCount()
            }
        }
        btnScreen.setOnClickListener { startScreenFlow() }

        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA)
            == PackageManager.PERMISSION_GRANTED
        ) {
            startCamera()
        } else {
            permissionLauncher.launch(Manifest.permission.CAMERA)
        }
    }

    override fun onResume() {
        super.onResume()
        updateCount()
        updateScreenButton()
        overlay.applySettings(settings)
    }

    override fun onDestroy() {
        super.onDestroy()
        executor.shutdown()
        recognizer.close()
    }

    // ------------------------------------------------------------------
    // Kamera
    // ------------------------------------------------------------------
    private fun startCamera() {
        val providerFuture = ProcessCameraProvider.getInstance(this)
        providerFuture.addListener({
            val provider = providerFuture.get()

            // Preview ve analiz aynı en-boy oranında olmalı ki işaretler hizalı çıksın
            val previewSelector = ResolutionSelector.Builder()
                .setAspectRatioStrategy(AspectRatioStrategy.RATIO_4_3_FALLBACK_AUTO_STRATEGY)
                .build()
            val analysisSelector = ResolutionSelector.Builder()
                .setAspectRatioStrategy(AspectRatioStrategy.RATIO_4_3_FALLBACK_AUTO_STRATEGY)
                .setResolutionStrategy(
                    ResolutionStrategy(
                        Size(1600, 1200),
                        ResolutionStrategy.FALLBACK_RULE_CLOSEST_LOWER_THEN_HIGHER
                    )
                )
                .build()

            val preview = Preview.Builder()
                .setResolutionSelector(previewSelector)
                .build()
                .also { it.setSurfaceProvider(previewView.surfaceProvider) }

            val analysis = ImageAnalysis.Builder()
                .setResolutionSelector(analysisSelector)
                .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                .build()
            analysis.setAnalyzer(executor) { proxy -> analyze(proxy) }

            provider.unbindAll()
            provider.bindToLifecycle(
                this, CameraSelector.DEFAULT_BACK_CAMERA, preview, analysis
            )
        }, ContextCompat.getMainExecutor(this))
    }

    private fun analyze(proxy: ImageProxy) {
        val nowMs = android.os.SystemClock.elapsedRealtime()
        if (nowMs - lastAnalysisAt < settings.scanGapMs) {
            proxy.close()
            return
        }
        lastAnalysisAt = nowMs
        val media = proxy.image
        if (media == null) {
            proxy.close()
            return
        }
        val rotation = proxy.imageInfo.rotationDegrees
        val w = if (rotation == 90 || rotation == 270) proxy.height else proxy.width
        val h = if (rotation == 90 || rotation == 270) proxy.width else proxy.height
        val input = InputImage.fromMediaImage(media, rotation)

        recognizer.process(input)
            .addOnSuccessListener { text ->
                try {
                    handleResult(text, w, h)
                } catch (e: Exception) {
                    Log.e("IpScanner", "handleResult", e)
                    lastText.text = "Okuma hatası: ${e.javaClass.simpleName}"
                }
            }
            .addOnCompleteListener { proxy.close() }
    }

    // ML Kit sonuçları ana iş parçacığında gelir
    private fun handleResult(text: Text, w: Int, h: Int) {
        val res = engine.process(text, w, h, ScanEngine.SOURCE_CAMERA)
        overlay.setData(res.boxes, w, h)
        if (res.status != null) lastText.text = res.status
        if (res.changed) updateCount()
    }

    // ------------------------------------------------------------------
    // Ekran taraması (diğer uygulamaların üzerinde)
    // ------------------------------------------------------------------
    private fun updateScreenButton() {
        btnScreen.text = if (ScreenScanService.running) "Ekranı durdur" else "Ekran taraması"
    }

    private fun startScreenFlow() {
        if (ScreenScanService.running) {
            startService(
                Intent(this, ScreenScanService::class.java).setAction(ScreenScanService.ACTION_STOP)
            )
            Toast.makeText(this, "Ekran taraması durduruldu", Toast.LENGTH_SHORT).show()
            btnScreen.postDelayed({ updateScreenButton() }, 600)
            return
        }

        if (!Settings.canDrawOverlays(this)) {
            AlertDialog.Builder(this)
                .setTitle("İzin gerekli")
                .setMessage(
                    "Diğer uygulamaların üzerinde çerçeve ve yüzen düğme gösterebilmek için " +
                        "\"Diğer uygulamaların üzerinde göster\" izni gerekir. Açılacak ekranda " +
                        "IP Tarayıcı için izni açıp geri dönün, sonra \"Ekran taraması\"na tekrar dokunun."
                )
                .setPositiveButton("İzin ekranını aç") { _, _ ->
                    startActivity(
                        Intent(
                            Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                            Uri.parse("package:$packageName")
                        )
                    )
                }
                .setNegativeButton("Vazgeç", null)
                .show()
            return
        }

        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
            != PackageManager.PERMISSION_GRANTED
        ) {
            notificationLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            return
        }
        requestProjection()
    }

    private fun requestProjection() {
        val mpm = getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        projectionLauncher.launch(mpm.createScreenCaptureIntent())
    }

    // ------------------------------------------------------------------
    // Liste, paylaşma, içe aktarma
    // ------------------------------------------------------------------
    private fun updateCount() {
        countText.text = "Benzersiz IP: ${engine.seen.size}   Kontrol edilen: ${engine.checkedCount()}"
    }

    // Kamera görüntüsünde satıra dokununca kontrol edildi / edilmedi geçişi
    private fun toggleChecked(ip: String) {
        val now = engine.toggleChecked(ip) ?: return
        updateCount()
        val msg = if (now) "Kontrol edildi: $ip" else "İşaret kaldırıldı: $ip"
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
    }

    private fun showList() {
        if (engine.seen.isEmpty()) {
            Toast.makeText(this, "Liste boş", Toast.LENGTH_SHORT).show()
            return
        }
        // Sıralama ayarlardan seçilir
        val items = engine.sortedItems()

        val listView = ListView(this)
        listView.choiceMode = ListView.CHOICE_MODE_MULTIPLE
        listView.adapter = ArrayAdapter(
            this, android.R.layout.simple_list_item_multiple_choice, items
        )
        items.forEachIndexed { i, ip -> listView.setItemChecked(i, engine.checked.contains(ip)) }

        fun titleText(): String {
            val done = items.count { engine.checked.contains(it) }
            return "IP listesi  (kontrol: $done / ${items.size})"
        }

        val dialog = AlertDialog.Builder(this)
            .setTitle(titleText())
            .setView(listView)
            .setPositiveButton("Kapat", null)
            .setNeutralButton("Kontrolleri temizle") { _, _ ->
                engine.clearChecked()
                updateCount()
            }
            .create()

        // Satıra dokununca işaret aç/kapa
        listView.setOnItemClickListener { _, _, pos, _ ->
            engine.setChecked(items[pos], listView.isItemChecked(pos))
            updateCount()
            dialog.setTitle(titleText())
        }

        dialog.show()
    }

    private fun shareList() {
        if (engine.seen.isEmpty()) {
            Toast.makeText(this, "Liste boş", Toast.LENGTH_SHORT).show()
            return
        }
        val send = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_SUBJECT, "IP listesi")
            putExtra(Intent.EXTRA_TEXT, engine.shareBody())
        }
        startActivity(Intent.createChooser(send, "IP listesini paylaş"))
    }

    // Daha önce paylaşılan listeyi yapıştırarak içe aktar
    private fun showImport() {
        val input = EditText(this)
        input.hint = "Paylaştığınız listeyi buraya yapıştırın"
        input.minLines = 6
        input.gravity = android.view.Gravity.TOP or android.view.Gravity.START
        input.inputType = android.text.InputType.TYPE_CLASS_TEXT or
            android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE
        AlertDialog.Builder(this)
            .setTitle("Listeyi içe aktar")
            .setView(input)
            .setPositiveButton("Aktar") { _, _ -> importText(input.text.toString()) }
            .setNegativeButton("Vazgeç", null)
            .show()
    }

    private fun importText(text: String) {
        val r = engine.importText(text)
        if (r == null) {
            Toast.makeText(this, "Geçerli IP bulunamadı", Toast.LENGTH_LONG).show()
            return
        }
        updateCount()
        Toast.makeText(
            this,
            "${r[0]} yeni IP eklendi, ${r[1]} zaten vardı, ${r[2]} kontrol işareti alındı",
            Toast.LENGTH_LONG
        ).show()
    }

    private fun confirmReset() {
        AlertDialog.Builder(this)
            .setTitle("Listeyi sıfırla?")
            .setMessage("Kayıtlı ${engine.seen.size} IP ve kontrol işaretleri silinecek.")
            .setPositiveButton("Sıfırla") { _, _ ->
                engine.resetAll()
                updateCount()
                lastText.text = "Liste sıfırlandı"
            }
            .setNegativeButton("Vazgeç", null)
            .show()
    }

    // ------------------------------------------------------------------
    // Tanılama: çökme kaydı ve önceki kapanış nedeni
    // ------------------------------------------------------------------
    private fun installCrashLogger() {
        val prev = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { t, e ->
            try {
                getSharedPreferences("diag", MODE_PRIVATE).edit()
                    .putString("crash", Log.getStackTraceString(e).take(3500))
                    .commit()
            } catch (ex: Throwable) {
            }
            prev?.uncaughtException(t, e)
        }
    }

    private fun checkPreviousExit() {
        try {
            val p = getSharedPreferences("diag", MODE_PRIVATE)
            val sb = StringBuilder()

            val crash = p.getString("crash", null)
            if (crash != null) {
                sb.append("Çökme kaydı:\n").append(crash).append("\n\n")
                p.edit().remove("crash").apply()
            }

            if (Build.VERSION.SDK_INT >= 30) {
                val am = getSystemService(ACTIVITY_SERVICE) as android.app.ActivityManager
                val last = am.getHistoricalProcessExitReasons(packageName, 0, 1).firstOrNull()
                val lastTs = p.getLong("exitTs", 0L)
                if (last != null && last.timestamp > lastTs) {
                    p.edit().putLong("exitTs", last.timestamp).apply()
                    val r = last.reason
                    // 1 kendi kapandı, 8 izin değişti, 10/11 kullanıcı kapattı, 15/16 paket güncellendi
                    val benign = r == 1 || r == 8 || r == 10 || r == 11 || r == 15 || r == 16
                    // importance 300+ = arka plan/önbellek: sistemin normal temizliği, gösterme
                    if (!benign && last.importance <= 230) {
                        val name = when (r) {
                            2 -> "Sistem sonlandırdı (SIGNALED)"
                            3 -> "Bellek yetersiz (LOW_MEMORY)"
                            4 -> "Uygulama çöktü (CRASH)"
                            5 -> "Yerel çökme (CRASH_NATIVE)"
                            6 -> "Yanıt vermedi (ANR)"
                            9 -> "Aşırı kaynak kullanımı (EXCESSIVE_RESOURCE_USAGE)"
                            12 -> "Bağımlı süreç öldü (DEPENDENCY_DIED)"
                            13 -> "Diğer (OTHER)"
                            14 -> "Dondurma (FREEZER)"
                            else -> "Kod $r"
                        }
                        sb.append("Önceki kapanış nedeni: ").append(name).append("\n")
                        sb.append("Açıklama: ").append(last.description).append("\n")
                        sb.append("Önem düzeyi: ").append(last.importance).append("\n")
                    }
                }
            }

            if (sb.isNotEmpty()) {
                val msg = sb.toString()
                AlertDialog.Builder(this)
                    .setTitle("Önceki oturum kapanış kaydı")
                    .setMessage(msg)
                    .setPositiveButton("Paylaş") { _, _ ->
                        val send = Intent(Intent.ACTION_SEND).apply {
                            type = "text/plain"
                            putExtra(Intent.EXTRA_TEXT, msg)
                        }
                        startActivity(Intent.createChooser(send, "Kaydı paylaş"))
                    }
                    .setNegativeButton("Kapat", null)
                    .show()
            }
        } catch (ex: Exception) {
            Log.e("IpScanner", "checkPreviousExit", ex)
        }
    }
}
