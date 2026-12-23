package com.example.ipscanner

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Point
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.util.Log
import android.util.Size
import android.view.WindowManager
import android.widget.ArrayAdapter
import android.widget.EditText
import android.widget.Button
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
import kotlin.math.abs
import kotlin.math.hypot
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

class MainActivity : AppCompatActivity() {

    private lateinit var previewView: PreviewView
    private lateinit var overlay: OverlayView
    private lateinit var countText: TextView
    private lateinit var lastText: TextView
    private lateinit var executor: ExecutorService
    private lateinit var settings: AppSettings

    private val recognizer = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)

    // Görülmüş IP'ler (sıralı, kalıcı)
    private val seen = LinkedHashSet<String>()
    // Kontrol edildi olarak işaretlenen IP'ler (kalıcı)
    private val checked = HashSet<String>()
    // Henüz onaylanmamış adaylar: IP -> kaç karede görüldü
    private val pending = HashMap<String, Int>()
    // Yakın zamanda eklenen IP'ler (kırmızı vurgu için), seans içinde tutulur
    private val recentNew = HashMap<String, Long>()

    // Kutuların yanıp sönmesini önleyen izleme: okuma boşluklarında kutu kısa süre tutulur
    private class Track(
        val ip: String,
        var l: Float, var t: Float, var r: Float, var b: Float,
        var lastSeen: Long,
        var ux: Float, var uy: Float
    )
    private class Det(
        val ip: String, val rect: Rect,
        val ux: Float, val uy: Float, val len: Float, val hgt: Float
    )
    private class Msg(
        val rect: Rect,
        val ux: Float, val uy: Float, val len: Float, val hgt: Float
    )

    private val tracks = ArrayList<Track>()
    private var holdMs = 900L              // okunmayan satırın kutusu bu kadar kalır
    private val smooth = 0.6f              // konum yumuşatma (1 = yumuşatma yok)
    private val pendingTime = HashMap<String, Long>()
    private val pendingWindowMs = 1500L    // aday IP'nin onay penceresi
    private var minFrameGapMs = 150L       // pil/ısınma için kare aralığı
    private var lastAnalysisAt = 0L

    // "Kural zaten var" uyarısı görülen IP'yi otomatik kontrol edildi yap
    private val ruleMarkers = listOf("alreadyexist", "rulealready", "kuralzaten", "zatenvar")
    private val autoDone = HashSet<String>()

    private val confirmFrames = 2
    private var highlightMs = 5 * 60 * 1000L   // yeni IP 5 dakika boyunca belirgin kalır

    private val permissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            if (granted) startCamera()
            else Toast.makeText(this, "Kamera izni gerekli", Toast.LENGTH_LONG).show()
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        // Uygulama açıkken ekran kararmasın / kapanmasın
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        installCrashLogger()
        checkPreviousExit()

        previewView = findViewById(R.id.previewView)
        previewView.scaleType = PreviewView.ScaleType.FIT_CENTER
        overlay = findViewById(R.id.overlay)
        overlay.onTap = { ip -> toggleChecked(ip) }
        settings = AppSettings(this)
        applySettings()
        countText = findViewById(R.id.countText)
        lastText = findViewById(R.id.lastText)
        executor = Executors.newSingleThreadExecutor()

        loadState()
        updateCount()

        findViewById<Button>(R.id.btnList).setOnClickListener { showList() }
        findViewById<Button>(R.id.btnShare).setOnClickListener { shareList() }
        findViewById<Button>(R.id.btnImport).setOnClickListener { showImport() }
        findViewById<Button>(R.id.btnSettings).setOnClickListener {
            SettingsPanel.show(this, settings) { applySettings() }
        }
        findViewById<Button>(R.id.btnReset).setOnClickListener { confirmReset() }

        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA)
            == PackageManager.PERMISSION_GRANTED
        ) {
            startCamera()
        } else {
            permissionLauncher.launch(Manifest.permission.CAMERA)
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        executor.shutdown()
        recognizer.close()
    }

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
        val nowMs = SystemClock.elapsedRealtime()
        if (nowMs - lastAnalysisAt < minFrameGapMs) {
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
        val now = SystemClock.elapsedRealtime()
        recentNew.entries.removeAll { now - it.value > highlightMs }
        pendingTime.entries.removeAll { now - it.value > pendingWindowMs }
        pending.keys.retainAll(pendingTime.keys)

        // 1) Bu karedeki tespitler
        val dets = ArrayList<Det>()
        val msgs = ArrayList<Msg>()
        for (block in text.textBlocks) {
            for (line in block.lines) {
                val rect = line.boundingBox ?: continue
                // Kadraj üst/alt kenarında yarım kalan satırları yok say
                if (rect.top <= h * 0.01 || rect.bottom >= h * 0.99) continue
                val g = lineGeom(rect, line.cornerPoints)
                val letters = line.text.lowercase().filter { it.isLetter() }
                if (ruleMarkers.any { letters.contains(it) }) {
                    msgs.add(Msg(rect, g[0], g[1], g[2], g[3]))
                    continue
                }
                val ip = IpExtractor.extract(line.text) ?: continue
                dets.add(Det(ip, rect, g[0], g[1], g[2], g[3]))
            }
        }

        // 2) Her benzersiz IP için kare başına bir kez onay sayacı
        val pendingShown = HashSet<String>()
        var added = false
        for (ip in dets.map { it.ip }.toSet()) {
            if (seen.contains(ip)) continue
            val c = (pending[ip] ?: 0) + 1
            pendingTime[ip] = now
            if (c >= confirmFrames) {
                pending.remove(ip)
                pendingTime.remove(ip)
                seen.add(ip)
                recentNew[ip] = now
                added = true
                lastText.text = "Yeni: $ip"
            } else {
                pending[ip] = c
                pendingShown.add(ip)
            }
        }

        // 2b) "Kural zaten var" uyarısının, yazı yönüne göre hemen üstündeki IP otomatik kontrol edilir
        //     (telefon yan ya da ters tutulsa da çalışır)
        var autoChanged = false
        var warnWithoutIp = false
        for (m in msgs) {
            val mcx = m.rect.exactCenterX()
            val mcy = m.rect.exactCenterY()
            val vx = -m.uy   // yazının "aşağı" yönü
            val vy = m.ux
            var target: Det? = null
            var bestUp = Float.MAX_VALUE
            for (d in dets) {
                val ox = d.rect.exactCenterX() - mcx
                val oy = d.rect.exactCenterY() - mcy
                val du = ox * m.ux + oy * m.uy
                val up = -(ox * vx + oy * vy)
                if (up <= 0f || up > (m.hgt + d.hgt) * 3f) continue
                if (abs(du) > (m.len + d.len) / 2f) continue
                if (up < bestUp) {
                    bestUp = up
                    target = d
                }
            }
            val ip = target?.ip
            if (ip == null) {
                warnWithoutIp = true
                continue
            }
            if (seen.contains(ip) && !autoDone.contains(ip)) {
                autoDone.add(ip)
                if (checked.add(ip)) {
                    autoChanged = true
                    lastText.text = "Otomatik kontrol edildi: $ip"
                }
            }
        }
        if (autoChanged) {
            saveChecked()
            updateCount()
        } else if (warnWithoutIp) {
            lastText.text = "Uyarı yazısı okundu ama üstünde IP bulunamadı"
        }

        // 3) İzleri güncelle: aynı IP'nin en yakın izine eşle, konumu yumuşat
        val matched = HashSet<Track>()
        for (d in dets) {
            if (!seen.contains(d.ip)) continue
            val rh = d.rect.height().toFloat()
            val cx = d.rect.exactCenterX()
            val cy = d.rect.exactCenterY()
            var best: Track? = null
            var bestDist = Float.MAX_VALUE
            for (tr in tracks) {
                if (tr.ip != d.ip || matched.contains(tr)) continue
                val dist = hypot((tr.l + tr.r) / 2f - cx, (tr.t + tr.b) / 2f - cy)
                if (dist < bestDist) {
                    bestDist = dist
                    best = tr
                }
            }
            if (best != null && bestDist <= rh * 1.5f) {
                best.l += (d.rect.left - best.l) * smooth
                best.t += (d.rect.top - best.t) * smooth
                best.r += (d.rect.right - best.r) * smooth
                best.b += (d.rect.bottom - best.b) * smooth
                best.lastSeen = now
                best.ux = d.ux
                best.uy = d.uy
                matched.add(best)
            } else {
                val tr = Track(
                    d.ip,
                    d.rect.left.toFloat(), d.rect.top.toFloat(),
                    d.rect.right.toFloat(), d.rect.bottom.toFloat(),
                    now, d.ux, d.uy
                )
                tracks.add(tr)
                matched.add(tr)
            }
        }
        tracks.removeAll { now - it.lastSeen > holdMs || !seen.contains(it.ip) }

        // 4) Çizilecek kutular
        val boxes = ArrayList<OverlayView.Box>()
        for (tr in tracks) {
            val st = if (recentNew.containsKey(tr.ip)) OverlayView.State.NEW
            else OverlayView.State.KNOWN
            boxes.add(
                OverlayView.Box(
                    Rect(tr.l.toInt(), tr.t.toInt(), tr.r.toInt(), tr.b.toInt()),
                    st, tr.ip, checked.contains(tr.ip), tr.ux, tr.uy
                )
            )
        }
        for (d in dets) {
            if (pendingShown.contains(d.ip)) {
                boxes.add(OverlayView.Box(d.rect, OverlayView.State.PENDING, d.ip, false, d.ux, d.uy))
            }
        }

        overlay.setData(boxes, w, h)
        if (added) {
            saveSeen()
            updateCount()
        }
    }

    // Çökme olursa kaydı sakla, bir sonraki açılışta göster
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

    // Önceki oturumun neden kapandığını (çökme, bellek, sistem vb.) göster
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

    // Satırın okuma yönü ve boyutu: [ux, uy, uzunluk, yükseklik]
    private fun lineGeom(rect: Rect, pts: Array<Point>?): FloatArray {
        if (pts != null && pts.size >= 4) {
            val dx = (pts[1].x - pts[0].x).toFloat()
            val dy = (pts[1].y - pts[0].y).toFloat()
            val len = hypot(dx, dy)
            val hx = (pts[3].x - pts[0].x).toFloat()
            val hy = (pts[3].y - pts[0].y).toFloat()
            val hgt = hypot(hx, hy)
            if (len > 1f) return floatArrayOf(dx / len, dy / len, len, hgt)
        }
        return floatArrayOf(1f, 0f, rect.width().toFloat(), rect.height().toFloat())
    }

    // Ayarları çalışma değerlerine ve çizim katmanına uygula
    private fun applySettings() {
        minFrameGapMs = settings.scanGapMs
        holdMs = maxOf(900L, minFrameGapMs * 5)
        val mins = settings.highlightMinutes
        highlightMs = if (mins <= 0) Long.MAX_VALUE / 4 else mins * 60_000L
        overlay.applySettings(settings)
    }

    private fun ipToLong(ip: String): Long {
        var v = 0L
        for (part in ip.split(".")) {
            v = v * 256 + (part.toLongOrNull() ?: 0L)
        }
        return v
    }

    // Liste sıralaması (ayarlardan seçilir)
    private fun sortedItems(): List<String> {
        val newestFirst = seen.toList().asReversed()
        return when (settings.sortMode) {
            1 -> seen.toList()
            2 -> seen.sortedBy { ipToLong(it) }
            3 -> seen.sortedByDescending { ipToLong(it) }
            4 -> newestFirst.sortedBy { if (checked.contains(it)) 1 else 0 }
            else -> newestFirst
        }
    }

    private fun updateCount() {
        val done = seen.count { checked.contains(it) }
        countText.text = "Benzersiz IP: ${seen.size}   Kontrol edilen: $done"
    }

    private fun loadState() {
        val p = getSharedPreferences("ips", MODE_PRIVATE)
        seen.clear()
        (p.getString("seen", "") ?: "").split("\n").filter { it.isNotBlank() }.forEach { seen.add(it) }
        checked.clear()
        (p.getString("checked", "") ?: "").split("\n").filter { it.isNotBlank() }.forEach { checked.add(it) }
    }

    private fun saveSeen() {
        getSharedPreferences("ips", MODE_PRIVATE)
            .edit().putString("seen", seen.joinToString("\n")).apply()
    }

    private fun saveChecked() {
        getSharedPreferences("ips", MODE_PRIVATE)
            .edit().putString("checked", checked.joinToString("\n")).apply()
    }

    private fun showList() {
        if (seen.isEmpty()) {
            Toast.makeText(this, "Liste boş", Toast.LENGTH_SHORT).show()
            return
        }
        // Sıralama ayarlardan seçilir
        val items = sortedItems()

        val listView = ListView(this)
        listView.choiceMode = ListView.CHOICE_MODE_MULTIPLE
        listView.adapter = ArrayAdapter(
            this, android.R.layout.simple_list_item_multiple_choice, items
        )
        items.forEachIndexed { i, ip -> listView.setItemChecked(i, checked.contains(ip)) }

        fun titleText(): String {
            val done = items.count { checked.contains(it) }
            return "IP listesi  (kontrol: $done / ${items.size})"
        }

        val dialog = AlertDialog.Builder(this)
            .setTitle(titleText())
            .setView(listView)
            .setPositiveButton("Kapat", null)
            .setNeutralButton("Kontrolleri temizle") { _, _ ->
                checked.clear()
                saveChecked()
                updateCount()
            }
            .create()

        // Satıra dokununca işaret aç/kapa
        listView.setOnItemClickListener { _, _, pos, _ ->
            val ip = items[pos]
            if (listView.isItemChecked(pos)) checked.add(ip) else checked.remove(ip)
            saveChecked()
            updateCount()
            dialog.setTitle(titleText())
        }

        dialog.show()
    }

    // Kamera görüntüsünde satıra dokununca kontrol edildi / edilmedi geçişi
    private fun toggleChecked(ip: String) {
        if (!seen.contains(ip)) return
        val nowChecked: Boolean
        if (checked.contains(ip)) {
            checked.remove(ip)
            nowChecked = false
        } else {
            checked.add(ip)
            nowChecked = true
        }
        saveChecked()
        updateCount()
        val msg = if (nowChecked) "Kontrol edildi: $ip" else "İşaret kaldırıldı: $ip"
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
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
        val ipRegex = Regex("""^(\d{1,3})\.(\d{1,3})\.(\d{1,3})\.(\d{1,3})$""")
        var added = 0
        var dup = 0
        var marked = 0
        for (raw in text.lines()) {
            val parts = raw.split(",", ";", "\t")
            val ip = parts[0].trim()
            val m = ipRegex.matchEntire(ip) ?: continue
            val ok = m.groupValues.drop(1).all { p ->
                val v = p.toIntOrNull()
                v != null && v <= 255 && !(p.length > 1 && p.startsWith("0"))
            }
            if (!ok) continue
            if (seen.add(ip)) added++ else dup++
            if (parts.size > 1 && parts[1].trim().lowercase() == "evet") {
                if (checked.add(ip)) marked++
            }
        }
        if (added + dup == 0) {
            Toast.makeText(this, "Geçerli IP bulunamadı", Toast.LENGTH_LONG).show()
            return
        }
        saveSeen()
        saveChecked()
        updateCount()
        Toast.makeText(
            this,
            "$added yeni IP eklendi, $dup zaten vardı, $marked kontrol işareti alındı",
            Toast.LENGTH_LONG
        ).show()
    }

    private fun shareList() {
        if (seen.isEmpty()) {
            Toast.makeText(this, "Liste boş", Toast.LENGTH_SHORT).show()
            return
        }
        val body = "ip,kontrol\n" + seen.joinToString("\n") {
            "$it,${if (checked.contains(it)) "evet" else "hayir"}"
        }
        val send = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_SUBJECT, "IP listesi")
            putExtra(Intent.EXTRA_TEXT, body)
        }
        startActivity(Intent.createChooser(send, "IP listesini paylaş"))
    }

    private fun confirmReset() {
        AlertDialog.Builder(this)
            .setTitle("Listeyi sıfırla?")
            .setMessage("Kayıtlı ${seen.size} IP ve kontrol işaretleri silinecek.")
            .setPositiveButton("Sıfırla") { _, _ ->
                seen.clear(); checked.clear(); pending.clear(); pendingTime.clear(); recentNew.clear(); tracks.clear(); autoDone.clear()
                saveSeen(); saveChecked(); updateCount()
                lastText.text = "Liste sıfırlandı"
            }
            .setNegativeButton("Vazgeç", null)
            .show()
    }
}
