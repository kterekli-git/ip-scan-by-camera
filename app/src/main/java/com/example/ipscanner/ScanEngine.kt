package com.example.ipscanner

import android.content.Context
import android.graphics.Point
import android.graphics.Rect
import android.os.SystemClock
import com.google.mlkit.vision.text.Text
import kotlin.math.abs
import kotlin.math.hypot

/**
 * Okuma mantığı ve kalıcı durum. Kamera taraması ve ekran taraması aynı motoru paylaşır,
 * böylece IP listesi ve kontrol işaretleri tek yerde tutulur.
 * Tüm çağrılar ana iş parçacığından yapılmalıdır.
 */
class ScanEngine private constructor(context: Context) {

    class Result(val boxes: List<OverlayView.Box>, val status: String?, val changed: Boolean)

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

    private val prefs = context.applicationContext
        .getSharedPreferences("ips", Context.MODE_PRIVATE)

    val settings = AppSettings(context)

    // Görülmüş IP'ler (sıralı, kalıcı) ve kontrol edilenler (kalıcı)
    val seen = LinkedHashSet<String>()
    val checked = HashSet<String>()

    // Henüz onaylanmamış adaylar: IP -> kaç kez görüldü
    private val pending = HashMap<String, Int>()
    private val pendingTime = HashMap<String, Long>()
    // Yakın zamanda eklenen IP'ler (vurgu için), seans içinde tutulur
    private val recentNew = HashMap<String, Long>()
    // Kaynağa (kamera/ekran) göre izlenen satırlar
    private val tracksBySource = HashMap<Int, ArrayList<Track>>()
    // "Kural zaten var" ile otomatik işaretlenmiş IP'ler (seans başına bir kez)
    private val autoDone = HashSet<String>()

    private val confirmFrames = 2
    private val pendingWindowMs = 1500L
    private val ruleMarkers = listOf("alreadyexist", "rulealready", "kuralzaten", "zatenvar")

    init {
        load()
    }

    // ------------------------------------------------------------------
    // Kalıcılık
    // ------------------------------------------------------------------
    private fun load() {
        seen.clear()
        (prefs.getString("seen", "") ?: "").split("\n")
            .filter { it.isNotBlank() }.forEach { seen.add(it) }
        checked.clear()
        (prefs.getString("checked", "") ?: "").split("\n")
            .filter { it.isNotBlank() }.forEach { checked.add(it) }
    }

    private fun saveSeen() {
        prefs.edit().putString("seen", seen.joinToString("\n")).apply()
    }

    private fun saveChecked() {
        prefs.edit().putString("checked", checked.joinToString("\n")).apply()
    }

    // ------------------------------------------------------------------
    // Liste işlemleri
    // ------------------------------------------------------------------
    fun checkedCount(): Int = seen.count { checked.contains(it) }

    /** Kontrol durumunu değiştirir. Yeni durumu döndürür, IP listede yoksa null. */
    fun toggleChecked(ip: String): Boolean? {
        if (!seen.contains(ip)) return null
        val now: Boolean
        if (checked.contains(ip)) {
            checked.remove(ip)
            now = false
        } else {
            checked.add(ip)
            now = true
        }
        saveChecked()
        return now
    }

    fun setChecked(ip: String, value: Boolean) {
        if (value) checked.add(ip) else checked.remove(ip)
        saveChecked()
    }

    fun clearChecked() {
        checked.clear()
        saveChecked()
    }

    fun resetAll() {
        seen.clear()
        checked.clear()
        pending.clear()
        pendingTime.clear()
        recentNew.clear()
        tracksBySource.clear()
        autoDone.clear()
        saveSeen()
        saveChecked()
    }

    private fun ipToLong(ip: String): Long {
        var v = 0L
        for (part in ip.split(".")) {
            v = v * 256 + (part.toLongOrNull() ?: 0L)
        }
        return v
    }

    /** Liste ekranı için, ayarlardaki sıralamaya göre IP'ler. */
    fun sortedItems(): List<String> {
        val newestFirst = seen.toList().asReversed()
        return when (settings.sortMode) {
            1 -> seen.toList()
            2 -> seen.sortedBy { ipToLong(it) }
            3 -> seen.sortedByDescending { ipToLong(it) }
            4 -> newestFirst.sortedBy { if (checked.contains(it)) 1 else 0 }
            else -> newestFirst
        }
    }

    /** Paylaşım metni: her zaman eklenme sırasında (içe aktarma sırayı korusun diye). */
    fun shareBody(): String {
        return "ip,kontrol\n" + seen.joinToString("\n") {
            "$it,${if (checked.contains(it)) "evet" else "hayir"}"
        }
    }

    /** Yapıştırılan metinden IP'leri içe aktarır. [eklenen, zaten vardı, işaretlenen] ya da null. */
    fun importText(text: String): IntArray? {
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
        if (added + dup == 0) return null
        saveSeen()
        saveChecked()
        return intArrayOf(added, dup, marked)
    }

    // ------------------------------------------------------------------
    // Okuma
    // ------------------------------------------------------------------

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

    /**
     * Bir OCR sonucunu işler: yeni IP'leri listeye ekler, izleri günceller ve çizilecek kutuları üretir.
     * w, h: OCR'a verilen görüntünün (döndürülmüş) boyutu.
     */
    fun process(text: Text, w: Int, h: Int, source: Int): Result {
        val now = SystemClock.elapsedRealtime()
        val mins = settings.highlightMinutes
        val highlightMs = if (mins <= 0) Long.MAX_VALUE / 4 else mins * 60_000L
        val holdMs = maxOf(900L, settings.scanGapMs * 5)
        val hidden = settings.hiddenSet()
        val excludeHidden = settings.hiddenExcludeFromList
        val tracks = tracksBySource.getOrPut(source) { ArrayList() }

        recentNew.entries.removeAll { now - it.value > highlightMs }
        pendingTime.entries.removeAll { now - it.value > pendingWindowMs }
        pending.keys.retainAll(pendingTime.keys)

        var status: String? = null
        var changed = false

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
                if (excludeHidden && hidden.contains(ip)) continue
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
                status = "Yeni: $ip"
            } else {
                pending[ip] = c
                pendingShown.add(ip)
            }
        }
        if (added) {
            saveSeen()
            changed = true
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
                    status = "Otomatik kontrol edildi: $ip"
                }
            }
        }
        if (autoChanged) {
            saveChecked()
            changed = true
        } else if (warnWithoutIp) {
            status = "Uyarı yazısı okundu ama üstünde IP bulunamadı"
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
                best.l += (d.rect.left - best.l) * 0.6f
                best.t += (d.rect.top - best.t) * 0.6f
                best.r += (d.rect.right - best.r) * 0.6f
                best.b += (d.rect.bottom - best.b) * 0.6f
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
        if (source == SOURCE_SCREEN) {
            // Ekran görüntüsü kamera gibi titremez: son karede görülmeyen iz çizilmez.
            // Böylece ekran/sayfa değişince eski satırların kutuları ardında kalmaz.
            tracks.removeAll { !matched.contains(it) || !seen.contains(it.ip) }
        } else {
            tracks.removeAll { now - it.lastSeen > holdMs || !seen.contains(it.ip) }
        }

        // 4) Çizilecek kutular (ayarlara göre çerçeve ve nokta görünürlüğü)
        val boxes = ArrayList<OverlayView.Box>()
        for (tr in tracks) {
            if (hidden.contains(tr.ip)) continue
            val isNew = recentNew.containsKey(tr.ip)
            val isChecked = checked.contains(tr.ip)
            val frame: Boolean
            val dot: Boolean
            if (isNew) {
                frame = settings.newShowFrame
                dot = settings.newShowDot
            } else {
                frame = settings.knownShowFrame
                dot = when (settings.knownDotMode) {
                    2 -> true
                    1 -> !isChecked
                    else -> false
                }
            }
            boxes.add(
                OverlayView.Box(
                    Rect(tr.l.toInt(), tr.t.toInt(), tr.r.toInt(), tr.b.toInt()),
                    if (isNew) OverlayView.State.NEW else OverlayView.State.KNOWN,
                    tr.ip, isChecked, tr.ux, tr.uy, frame, dot
                )
            )
        }
        if (settings.pendingShow) {
            for (d in dets) {
                if (pendingShown.contains(d.ip) && !hidden.contains(d.ip)) {
                    boxes.add(
                        OverlayView.Box(
                            d.rect, OverlayView.State.PENDING, d.ip, false,
                            d.ux, d.uy, true, false
                        )
                    )
                }
            }
        }

        return Result(boxes, status, changed)
    }

    companion object {
        const val SOURCE_CAMERA = 0
        const val SOURCE_SCREEN = 1

        @Volatile
        private var instance: ScanEngine? = null

        fun get(context: Context): ScanEngine {
            val cur = instance
            if (cur != null) return cur
            return synchronized(this) {
                instance ?: ScanEngine(context.applicationContext).also { instance = it }
            }
        }
    }
}
