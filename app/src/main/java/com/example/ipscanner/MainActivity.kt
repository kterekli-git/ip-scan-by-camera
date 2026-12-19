package com.example.ipscanner

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.os.SystemClock
import android.util.Size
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
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

class MainActivity : AppCompatActivity() {

    private lateinit var previewView: PreviewView
    private lateinit var overlay: OverlayView
    private lateinit var countText: TextView
    private lateinit var lastText: TextView
    private lateinit var executor: ExecutorService

    private val recognizer = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)

    // Görülmüş IP'ler (sıralı, kalıcı)
    private val seen = LinkedHashSet<String>()
    // Kontrol edildi olarak işaretlenen IP'ler (kalıcı)
    private val checked = HashSet<String>()
    // Henüz onaylanmamış adaylar: IP -> kaç karede görüldü
    private val pending = HashMap<String, Int>()
    // Yakın zamanda eklenen IP'ler (kırmızı vurgu için), seans içinde tutulur
    private val recentNew = HashMap<String, Long>()

    private val confirmFrames = 2
    private val highlightMs = 5 * 60 * 1000L   // yeni IP 5 dakika boyunca belirgin kalır

    private val permissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            if (granted) startCamera()
            else Toast.makeText(this, "Kamera izni gerekli", Toast.LENGTH_LONG).show()
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        previewView = findViewById(R.id.previewView)
        previewView.scaleType = PreviewView.ScaleType.FIT_CENTER
        overlay = findViewById(R.id.overlay)
        overlay.onTap = { ip -> toggleChecked(ip) }
        countText = findViewById(R.id.countText)
        lastText = findViewById(R.id.lastText)
        executor = Executors.newSingleThreadExecutor()

        loadState()
        updateCount()

        findViewById<Button>(R.id.btnList).setOnClickListener { showList() }
        findViewById<Button>(R.id.btnShare).setOnClickListener { shareList() }
        findViewById<Button>(R.id.btnImport).setOnClickListener { showImport() }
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
            .addOnSuccessListener { text -> handleResult(text, w, h) }
            .addOnCompleteListener { proxy.close() }
    }

    // ML Kit sonuçları ana iş parçacığında gelir
    private fun handleResult(text: Text, w: Int, h: Int) {
        val now = SystemClock.elapsedRealtime()
        recentNew.entries.removeAll { now - it.value > highlightMs }

        val frameStates = HashMap<String, OverlayView.State>()
        val boxes = ArrayList<OverlayView.Box>()
        var added = false

        for (block in text.textBlocks) {
            for (line in block.lines) {
                val rect = line.boundingBox ?: continue
                // Kadraj üst/alt kenarında yarım kalan satırları yok say
                if (rect.top <= h * 0.01 || rect.bottom >= h * 0.99) continue

                val ip = IpExtractor.extract(line.text) ?: continue

                val state = frameStates.getOrPut(ip) {
                    when {
                        recentNew.containsKey(ip) -> OverlayView.State.NEW
                        seen.contains(ip) -> OverlayView.State.KNOWN
                        else -> {
                            val c = (pending[ip] ?: 0) + 1
                            if (c >= confirmFrames) {
                                pending.remove(ip)
                                seen.add(ip)
                                recentNew[ip] = now
                                added = true
                                lastText.text = "Yeni: $ip"
                                OverlayView.State.NEW
                            } else {
                                pending[ip] = c
                                OverlayView.State.PENDING
                            }
                        }
                    }
                }
                boxes.add(OverlayView.Box(rect, state, ip, checked.contains(ip)))
            }
        }

        // Bu karede görülmeyen adayları temizle (ardışık okuma şartı)
        pending.keys.retainAll(frameStates.keys)

        overlay.setData(boxes, w, h)
        if (added) {
            saveSeen()
            updateCount()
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
        // En yeni eklenen en üstte
        val items = seen.toList().asReversed()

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
                seen.clear(); checked.clear(); pending.clear(); recentNew.clear()
                saveSeen(); saveChecked(); updateCount()
                lastText.text = "Liste sıfırlandı"
            }
            .setNegativeButton("Vazgeç", null)
            .show()
    }
}
