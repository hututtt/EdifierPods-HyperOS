package dev.hyperears.localization

import android.os.LocaleList
import java.util.Locale
import java.util.Properties

/** MiLink uses its host languages. Lookup stays independent of companion visibility and lifecycle. */
internal object CardText {
    private fun resource(file: String) = CardText::class.java.classLoader
        ?.getResourceAsStream("hyperears/cards/$file")?.bufferedReader(Charsets.UTF_8)

    // Not lazy-cached: after a cover-install the first read inside a stale host
    // process can fail, and caching that empty list pinned every label to
    // English for the process lifetime (v0.7 card showed "Wind noise
    // reduction"/"Spatial audio" on a Chinese system). Retry until it loads.
    @Volatile
    private var languagesCache: List<Locale> = emptyList()

    private val languages: List<Locale>
        get() {
            if (languagesCache.isEmpty()) {
                languagesCache = resource("languages")
                    ?.use { it.readLines().map(Locale::forLanguageTag) }.orEmpty()
            }
            return languagesCache
        }
    private val translations = mutableMapOf<String, Properties>()

    private fun table(tag: String) = synchronized(translations) {
        translations.getOrPut(tag) {
            Properties().apply { resource("$tag.properties")?.use { load(it) } }
        }
    }

    fun text(key: String, tag: String): String =
        table(tag).getProperty(key) ?: table("en").getProperty(key)
            ?: CardTextFallback.text(key, tag)
            // Never leak the internal key into host UI; a readable guess beats
            // "wind_noise_reduction" rendered on the card.
            ?: key.replace('_', ' ').replaceFirstChar { it.uppercase() }

    fun language(locales: LocaleList): String {
        for (index in 0 until locales.size()) {
            val match = languages.firstOrNull { LocaleList.matchesLanguageAndScript(it, locales[index]) }
            if (match != null) return match.toLanguageTag()
        }
        // Resource list unavailable (stale host process after cover-install):
        // derive from the locale itself so Chinese systems still get Chinese
        // labels via the embedded fallback table instead of English.
        for (index in 0 until locales.size()) {
            tagFor(locales[index])?.let { return it }
        }
        return "en"
    }

    internal fun tagFor(locale: Locale): String? = when (locale.language) {
        "zh" -> if (locale.script == "Hant" || locale.country in setOf("TW", "HK", "MO")) {
            "zh-Hant"
        } else {
            "zh-Hans"
        }
        "ja", "ko", "en" -> locale.language
        else -> null
    }
}

internal fun cardText(key: String): String = CardText.text(key, CardText.language(LocaleList.getDefault()))
