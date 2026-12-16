package com.serdarkavri.upchord.data

import com.serdarkavri.upchord.data.model.Song
import com.serdarkavri.upchord.data.settings.AppSettings
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

/**
 * User-created category chip shown on the Videos tab, backed by one or more
 * selected topics/keywords.
 */
data class CustomVideoCategory(
    val id: String,
    val name: String,
    val topics: List<String>,
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id)
        put("name", name)
        put("topics", JSONArray(topics))
    }

    companion object {
        fun fromJson(obj: JSONObject): CustomVideoCategory? {
            val id = obj.optString("id").trim()
            val name = obj.optString("name").trim()
            if (id.isEmpty() || name.isEmpty()) return null
            val arr = obj.optJSONArray("topics") ?: JSONArray()
            val topics = buildList {
                for (i in 0 until arr.length()) {
                    val t = arr.optString(i).trim()
                    if (t.isNotEmpty()) add(t)
                }
            }
            return CustomVideoCategory(id = id, name = name, topics = topics.ifEmpty { listOf(name) })
        }
    }
}

/** Country option for Content Preferences (`gl` region override). */
data class ContentCountryOption(
    val code: String,
    val displayName: String,
    val flag: String,
)

/**
 * Central content-preferences filter used across Videos, Search, and discovery feeds:
 * - Country / region override (`gl`)
 * - User-defined blocked words / phrases (case-insensitive)
 */
object ContentFilter {

    val COUNTRIES: List<ContentCountryOption> = listOf(
        ContentCountryOption("", "Sistem Varsayılanı", "🌐"),
        ContentCountryOption("TR", "Türkiye", "🇹🇷"),
        ContentCountryOption("US", "ABD (United States)", "🇺🇸"),
        ContentCountryOption("GB", "Birleşik Krallık", "🇬🇧"),
        ContentCountryOption("DE", "Almanya", "🇩🇪"),
        ContentCountryOption("AZ", "Azerbaycan", "🇦🇿"),
        ContentCountryOption("FR", "Fransa", "🇫🇷"),
        ContentCountryOption("IT", "İtalya", "🇮🇹"),
        ContentCountryOption("ES", "İspanya", "🇪🇸"),
        ContentCountryOption("NL", "Hollanda", "🇳🇱"),
        ContentCountryOption("JP", "Japonya", "🇯🇵"),
        ContentCountryOption("KR", "Güney Kore", "🇰🇷"),
        ContentCountryOption("BR", "Brezilya", "🇧🇷"),
        ContentCountryOption("CA", "Kanada", "🇨🇦"),
        ContentCountryOption("AU", "Avustralya", "🇦🇺"),
        ContentCountryOption("SE", "İsveç", "🇸🇪"),
        ContentCountryOption("PL", "Polonya", "🇵🇱"),
        ContentCountryOption("RU", "Rusya", "🇷🇺"),
        ContentCountryOption("IN", "Hindistan", "🇮🇳"),
        ContentCountryOption("MX", "Meksika", "🇲🇽"),
    )

    /** Curated selectable topics for building custom categories on the Videos tab. */
    val CURATED_VIDEO_TOPICS: List<String> = listOf(
        "Teknoloji",
        "Yazılım",
        "Yapay Zeka",
        "Ürün İnceleme",
        "Otomobil",
        "Belgesel",
        "Bilim",
        "Tarih",
        "Yemek Tarifleri",
        "Seyahat",
        "Doğa & Kamp",
        "Komedi",
        "Stand-Up",
        "Vlog",
        "Sinema & Dizi",
        "Futbol",
        "Basketbol",
        "Formula 1",
        "E-Spor",
        "Oyun İnceleme",
        "Canlı Performans",
        "Akustik",
        "Lo-Fi",
        "Podcast",
        "Ekonomi & Finans",
        "Kripto",
        "Gündem & Haber",
        "Eğitim",
        "Fitness",
        "Tasarım",
    )

    fun countryLabel(code: String): String {
        val normalized = code.trim().uppercase(Locale.ROOT)
        val found = COUNTRIES.firstOrNull { it.code == normalized }
        return if (found != null) "${found.flag} ${found.displayName}" else normalized
    }

    fun effectiveRegionCode(): String {
        val override = AppSettings.contentCountryCode.value.trim().uppercase(Locale.ROOT)
        if (override.length == 2) return override
        return Locale.getDefault().country.trim().uppercase(Locale.ROOT).ifBlank { "TR" }
    }

    fun matchesBlockedKeyword(vararg fields: String?): Boolean {
        if (!AppSettings.contentKeywordFilterEnabled.value) return false
        val keywords = AppSettings.contentBlockedKeywords.value
        if (keywords.isEmpty()) return false
        for (field in fields) {
            val text = field?.trim()
            if (text.isNullOrEmpty()) continue
            val lower = text.lowercase(Locale.ROOT)
            for (raw in keywords) {
                val kw = raw.trim().lowercase(Locale.ROOT)
                if (kw.isNotEmpty() && lower.contains(kw)) {
                    return true
                }
            }
        }
        return false
    }

    fun shouldHideSong(song: Song): Boolean =
        matchesBlockedKeyword(song.title, song.artist, song.albumName)

    fun shouldHideText(vararg fields: String?): Boolean =
        matchesBlockedKeyword(*fields)
}
