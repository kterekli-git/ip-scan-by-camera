package com.example.ipscanner

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.view.Gravity
import android.view.View
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.SwitchCompat

/** Kalıcı ayarlar (SharedPreferences). */
class AppSettings(context: Context) {

    private val p = context.applicationContext
        .getSharedPreferences("settings", Context.MODE_PRIVATE)

    // ---- Renkler ----
    var newFrameColor: Int
        get() = p.getInt("newFrameColor", DEF_NEW_FRAME)
        set(v) { p.edit().putInt("newFrameColor", v).apply() }

    var knownFrameColor: Int
        get() = p.getInt("knownFrameColor", DEF_KNOWN_FRAME)
        set(v) { p.edit().putInt("knownFrameColor", v).apply() }

    var dotUncheckedColor: Int
        get() = p.getInt("dotUncheckedColor", DEF_DOT_UNCHECKED)
        set(v) { p.edit().putInt("dotUncheckedColor", v).apply() }

    var dotCheckedColor: Int
        get() = p.getInt("dotCheckedColor", DEF_DOT_CHECKED)
        set(v) { p.edit().putInt("dotCheckedColor", v).apply() }

    /** 0 = satır sonu (yazı yönüne göre), 1 = satır başı, 2 = ekrana göre çerçevenin sağı */
    var dotPlacement: Int
        get() = p.getInt("dotPlacement", 0)
        set(v) { p.edit().putInt("dotPlacement", v).apply() }

    // ---- Yeni IP görünümü ----
    var newShowFrame: Boolean
        get() = p.getBoolean("newShowFrame", true)
        set(v) { p.edit().putBoolean("newShowFrame", v).apply() }

    var newShowDot: Boolean
        get() = p.getBoolean("newShowDot", true)
        set(v) { p.edit().putBoolean("newShowDot", v).apply() }

    var showNewLabel: Boolean
        get() = p.getBoolean("showNewLabel", false)
        set(v) { p.edit().putBoolean("showNewLabel", v).apply() }

    /** 0 = seans boyunca (süresiz) */
    var highlightMinutes: Int
        get() = p.getInt("highlightMinutes", 5)
        set(v) { p.edit().putInt("highlightMinutes", v).apply() }

    // ---- Listedeki (eski) IP görünümü ----
    var knownShowFrame: Boolean
        get() = p.getBoolean("knownShowFrame", false)
        set(v) { p.edit().putBoolean("knownShowFrame", v).apply() }

    /** 0 = gizli, 1 = yalnızca kontrol edilmemişlerde, 2 = hepsinde */
    var knownDotMode: Int
        get() = p.getInt("knownDotMode", 0)
        set(v) { p.edit().putInt("knownDotMode", v).apply() }

    // ---- Okuma ----
    var debugText: Boolean
        get() = p.getBoolean("debugText", false)
        set(v) { p.edit().putBoolean("debugText", v).apply() }

    var pendingShow: Boolean
        get() = p.getBoolean("pendingShow", true)
        set(v) { p.edit().putBoolean("pendingShow", v).apply() }

    var scanGapMs: Long
        get() = p.getLong("scanGapMs", 150L)
        set(v) { p.edit().putLong("scanGapMs", v).apply() }

    /** Ekran taramasında görüntünün küçültme oranı (yüzde) */
    var screenScalePercent: Int
        get() = p.getInt("screenScalePercent", 75)
        set(v) { p.edit().putInt("screenScalePercent", v).apply() }

    // ---- Gizlenen IP'ler ----
    var hiddenIps: String
        get() = p.getString("hiddenIps", "192.168.1.1") ?: ""
        set(v) { p.edit().putString("hiddenIps", v).apply() }

    var hiddenExcludeFromList: Boolean
        get() = p.getBoolean("hiddenExcludeFromList", false)
        set(v) { p.edit().putBoolean("hiddenExcludeFromList", v).apply() }

    fun hiddenSet(): Set<String> =
        hiddenIps.split("\n", ",", ";", " ").map { it.trim() }.filter { it.isNotEmpty() }.toSet()

    // ---- Liste ----
    var sortMode: Int
        get() = p.getInt("sortMode", 0)
        set(v) { p.edit().putInt("sortMode", v).apply() }

    fun reset() {
        p.edit().clear().apply()
    }

    companion object {
        val DEF_NEW_FRAME = Color.rgb(255, 0, 0)
        val DEF_KNOWN_FRAME = Color.rgb(0, 200, 83)
        val DEF_DOT_UNCHECKED = Color.rgb(255, 0, 0)
        val DEF_DOT_CHECKED = Color.rgb(0, 200, 83)

        val COLORS = listOf(
            "Kırmızı" to Color.rgb(255, 0, 0),
            "Yeşil" to Color.rgb(0, 200, 83),
            "Mavi" to Color.rgb(33, 150, 243),
            "Sarı" to Color.rgb(255, 235, 59),
            "Turuncu" to Color.rgb(255, 152, 0),
            "Mor" to Color.rgb(156, 39, 176),
            "Camgöbeği" to Color.rgb(0, 229, 255),
            "Pembe" to Color.rgb(255, 64, 129),
            "Beyaz" to Color.rgb(255, 255, 255)
        )

        val DOT_OPTIONS = listOf(
            "Satırın sonunda (yazı yönüne göre)",
            "Satırın başında (yazı yönüne göre)",
            "Çerçevenin sağında (ekrana göre)"
        )

        val KNOWN_DOT_OPTIONS = listOf(
            "Gizli",
            "Yalnızca kontrol edilmemiş IP'lerde",
            "Tüm eski IP'lerde"
        )

        val SORT_OPTIONS = listOf(
            "Eklenme sırası: yeniler üstte",
            "Eklenme sırası: eskiler üstte",
            "IP numarası: küçükten büyüğe",
            "IP numarası: büyükten küçüğe",
            "Kontrol edilmeyenler önce (yeniler üstte)"
        )

        val SPEED_OPTIONS = listOf(
            "Hızlı (100 ms'de bir)" to 100L,
            "Normal (150 ms'de bir)" to 150L,
            "Ekonomik (300 ms'de bir)" to 300L,
            "Çok ekonomik (500 ms'de bir)" to 500L
        )

        val SCALE_OPTIONS = listOf(
            "%50 (hızlı, düşük okuma kalitesi)" to 50,
            "%75 (dengeli)" to 75,
            "%100 (en iyi okuma, daha yavaş)" to 100
        )

        val HIGHLIGHT_OPTIONS = listOf(
            "1 dakika" to 1,
            "2 dakika" to 2,
            "5 dakika" to 5,
            "10 dakika" to 10,
            "30 dakika" to 30,
            "60 dakika" to 60,
            "Seans boyunca (süresiz)" to 0
        )
    }
}

/** Ayarlar paneli: satıra dokununca seçenek açılır, değişiklik anında uygulanır. */
object SettingsPanel {

    private val ipRegex = Regex("""^(\d{1,3})\.(\d{1,3})\.(\d{1,3})\.(\d{1,3})$""")

    private fun normalizeIps(raw: String): String {
        val out = LinkedHashSet<String>()
        for (part in raw.split("\n", ",", ";", " ")) {
            val t = part.trim()
            val m = ipRegex.matchEntire(t) ?: continue
            val ok = m.groupValues.drop(1).all { x ->
                val v = x.toIntOrNull()
                v != null && v <= 255 && !(x.length > 1 && x.startsWith("0"))
            }
            if (ok) out.add(t)
        }
        return out.joinToString("\n")
    }

    fun show(activity: AppCompatActivity, s: AppSettings, onChanged: () -> Unit) {
        val density = activity.resources.displayMetrics.density
        fun dp(x: Int): Int = (x * density).toInt()

        val box = LinearLayout(activity)
        box.orientation = LinearLayout.VERTICAL
        box.setPadding(dp(20), dp(8), dp(20), dp(8))

        fun addDivider() {
            val line = View(activity)
            line.setBackgroundColor(Color.argb(60, 128, 128, 128))
            box.addView(
                line,
                LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 1)
            )
        }

        fun addHeader(title: String) {
            val h = TextView(activity)
            h.text = title
            h.textSize = 13f
            h.setTypeface(h.typeface, Typeface.BOLD)
            h.setTextColor(Color.rgb(33, 150, 243))
            h.setPadding(0, dp(18), 0, dp(4))
            box.addView(h)
        }

        fun addActionRow(title: String, current: () -> String, onClick: (() -> Unit) -> Unit) {
            val row = LinearLayout(activity)
            row.orientation = LinearLayout.VERTICAL
            row.setPadding(0, dp(12), 0, dp(12))

            val t = TextView(activity)
            t.text = title
            t.textSize = 16f
            t.setTypeface(t.typeface, Typeface.BOLD)

            val v = TextView(activity)
            v.textSize = 14f
            v.setTextColor(Color.GRAY)
            v.text = current()

            row.addView(t)
            row.addView(v)
            val refresh: () -> Unit = { v.text = current() }
            row.setOnClickListener { onClick(refresh) }
            box.addView(row)
            addDivider()
        }

        fun addRow(
            title: String,
            current: () -> String,
            options: List<String>,
            onPick: (Int) -> Unit
        ) {
            addActionRow(title, current) { refresh ->
                AlertDialog.Builder(activity)
                    .setTitle(title)
                    .setItems(options.toTypedArray()) { _, which ->
                        onPick(which)
                        refresh()
                        onChanged()
                    }
                    .show()
            }
        }

        fun addSwitch(title: String, read: () -> Boolean, write: (Boolean) -> Unit) {
            val sw = SwitchCompat(activity)
            sw.text = title
            sw.isChecked = read()
            sw.setPadding(0, dp(12), 0, dp(12))
            sw.setOnCheckedChangeListener { _, isChecked ->
                write(isChecked)
                onChanged()
            }
            box.addView(sw)
            addDivider()
        }

        val colorNames = AppSettings.COLORS.map { it.first }
        fun colorName(c: Int): String =
            AppSettings.COLORS.firstOrNull { it.second == c }?.first ?: "Özel"

        val hint = TextView(activity)
        hint.text = "Değiştirmek için satıra dokunun. Değişiklikler hemen uygulanır."
        hint.textSize = 13f
        hint.setTextColor(Color.GRAY)
        hint.setPadding(0, dp(4), 0, dp(4))
        box.addView(hint)

        // ---------------- Yeni IP ----------------
        addHeader("YENİ IP GÖRÜNÜMÜ")
        addSwitch("Çerçeve göster", { s.newShowFrame }, { s.newShowFrame = it })
        addSwitch("Nokta göster", { s.newShowDot }, { s.newShowDot = it })
        addSwitch("Teşhis: okunan IP metnini her satırın yanında göster", { s.debugText }, { s.debugText = it })
        addSwitch("\"YENİ\" yazısını göster (çerçeve açıkken)", { s.showNewLabel }, { s.showNewLabel = it })
        addRow("Yeni IP çerçeve rengi", { colorName(s.newFrameColor) }, colorNames) {
            s.newFrameColor = AppSettings.COLORS[it].second
        }
        addRow(
            "Yeni IP'lerin ekranda kalma süresi",
            {
                AppSettings.HIGHLIGHT_OPTIONS.firstOrNull { it.second == s.highlightMinutes }?.first
                    ?: "${s.highlightMinutes} dakika"
            },
            AppSettings.HIGHLIGHT_OPTIONS.map { it.first }
        ) {
            s.highlightMinutes = AppSettings.HIGHLIGHT_OPTIONS[it].second
        }

        // ---------------- Eski IP ----------------
        addHeader("LİSTEDEKİ (ESKİ) IP GÖRÜNÜMÜ")
        addSwitch("Çerçeve göster", { s.knownShowFrame }, { s.knownShowFrame = it })
        addRow(
            "Nokta göster",
            { AppSettings.KNOWN_DOT_OPTIONS.getOrNull(s.knownDotMode) ?: AppSettings.KNOWN_DOT_OPTIONS[0] },
            AppSettings.KNOWN_DOT_OPTIONS
        ) {
            s.knownDotMode = it
        }
        addRow("Eski IP çerçeve rengi", { colorName(s.knownFrameColor) }, colorNames) {
            s.knownFrameColor = AppSettings.COLORS[it].second
        }

        // ---------------- Noktalar ----------------
        addHeader("NOKTALAR")
        addRow("Nokta rengi: kontrol edilmemiş", { colorName(s.dotUncheckedColor) }, colorNames) {
            s.dotUncheckedColor = AppSettings.COLORS[it].second
        }
        addRow("Nokta rengi: kontrol edilmiş", { colorName(s.dotCheckedColor) }, colorNames) {
            s.dotCheckedColor = AppSettings.COLORS[it].second
        }
        addRow(
            "Nokta konumu",
            { AppSettings.DOT_OPTIONS.getOrNull(s.dotPlacement) ?: AppSettings.DOT_OPTIONS[0] },
            AppSettings.DOT_OPTIONS
        ) {
            s.dotPlacement = it
        }

        // ---------------- Gizlenen IP'ler ----------------
        addHeader("GİZLENEN IP'LER")
        addActionRow(
            "Gizlenen IP'ler (çerçeve ve nokta gösterilmez)",
            { if (s.hiddenIps.isBlank()) "Yok" else s.hiddenSet().joinToString(", ") }
        ) { refresh ->
            val input = EditText(activity)
            input.setText(s.hiddenIps)
            input.minLines = 4
            input.gravity = Gravity.TOP or Gravity.START
            input.inputType = android.text.InputType.TYPE_CLASS_TEXT or
                android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE
            AlertDialog.Builder(activity)
                .setTitle("Gizlenen IP'ler")
                .setMessage("Her satıra bir IPv4 adresi yazın.")
                .setView(input)
                .setPositiveButton("Kaydet") { _, _ ->
                    s.hiddenIps = normalizeIps(input.text.toString())
                    refresh()
                    onChanged()
                }
                .setNegativeButton("Vazgeç", null)
                .show()
        }
        addSwitch(
            "Gizlenen IP'leri listeye de ekleme",
            { s.hiddenExcludeFromList },
            { s.hiddenExcludeFromList = it }
        )

        // ---------------- Okuma ----------------
        addHeader("OKUMA")
        addSwitch(
            "Onay bekleyen okumaları (sarı çerçeve) göster",
            { s.pendingShow },
            { s.pendingShow = it }
        )
        addRow(
            "Tarama hızı (yavaşlatmak ısınmayı ve bellek kullanımını azaltır)",
            {
                AppSettings.SPEED_OPTIONS.firstOrNull { it.second == s.scanGapMs }?.first
                    ?: "${s.scanGapMs} ms'de bir"
            },
            AppSettings.SPEED_OPTIONS.map { it.first }
        ) {
            s.scanGapMs = AppSettings.SPEED_OPTIONS[it].second
        }
        addRow(
            "Ekran taraması kalitesi (sonraki başlatmada geçerli)",
            {
                AppSettings.SCALE_OPTIONS.firstOrNull { it.second == s.screenScalePercent }?.first
                    ?: "%${s.screenScalePercent}"
            },
            AppSettings.SCALE_OPTIONS.map { it.first }
        ) {
            s.screenScalePercent = AppSettings.SCALE_OPTIONS[it].second
        }

        // ---------------- Liste ----------------
        addHeader("LİSTE")
        addRow(
            "Liste sıralaması",
            { AppSettings.SORT_OPTIONS.getOrNull(s.sortMode) ?: AppSettings.SORT_OPTIONS[0] },
            AppSettings.SORT_OPTIONS
        ) {
            s.sortMode = it
        }

        val scroll = ScrollView(activity)
        scroll.addView(box)

        AlertDialog.Builder(activity)
            .setTitle("Ayarlar")
            .setView(scroll)
            .setPositiveButton("Kapat", null)
            .setNeutralButton("Varsayılanlar") { _, _ ->
                s.reset()
                onChanged()
            }
            .show()
    }
}
