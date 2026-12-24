package com.vanish.writer

import androidx.appcompat.app.AppCompatDelegate
import androidx.core.os.LocaleListCompat

data class Language(val tag: String, val name: String)

/** Keep in sync with res/xml/locales_config.xml. Names are always shown in their own language. */
val LANGUAGES = listOf(
    Language("ar", "العربية"),
    Language("bn", "বাংলা"),
    Language("cs", "Čeština"),
    Language("de", "Deutsch"),
    Language("el", "Ελληνικά"),
    Language("en", "English"),
    Language("es", "Español"),
    Language("fa", "فارسی"),
    Language("fr", "Français"),
    Language("hi", "हिन्दी"),
    Language("id", "Bahasa Indonesia"),
    Language("it", "Italiano"),
    Language("ja", "日本語"),
    Language("ko", "한국어"),
    Language("nl", "Nederlands"),
    Language("pl", "Polski"),
    Language("pt", "Português"),
    Language("ro", "Română"),
    Language("ru", "Русский"),
    Language("sv", "Svenska"),
    Language("th", "ไทย"),
    Language("tr", "Türkçe"),
    Language("uk", "Українська"),
    Language("vi", "Tiếng Việt"),
    Language("zh-Hans", "简体中文"),
    Language("zh-Hant", "繁體中文"),
)

/** The language chosen in the app, or null when it follows the phone. */
fun currentLanguage(): Language? {
    val locale = AppCompatDelegate.getApplicationLocales()[0] ?: return null
    return LANGUAGES.firstOrNull { it.tag == locale.toLanguageTag() }
        ?: LANGUAGES.firstOrNull { it.tag.substringBefore('-') == locale.toLanguageTag().substringBefore('-') }
}

/** Applies and remembers the choice. Null returns to the phone's language. */
fun selectLanguage(language: Language?) {
    val locales = language?.let { LocaleListCompat.forLanguageTags(it.tag) } ?: LocaleListCompat.getEmptyLocaleList()
    AppCompatDelegate.setApplicationLocales(locales)
}
