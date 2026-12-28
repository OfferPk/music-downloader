package com.offerpk.musicdownloader.data

import android.content.Context
import android.content.res.Configuration
import java.util.Locale

/**
 * In-app language (v4.32): Phone (default, follow the
 * system), Urdu, or English. Stored as a stable string;
 * an unknown stored value falls back to Phone so a
 * corrupt preference can never strand the UI in a
 * language the user did not choose.
 */
enum class AppLanguage(val stored: String, val localeTag: String?) {
    PHONE("phone", null),
    URDU("urdu", "ur"),
    ENGLISH("english", "en"),
    ;

    companion object {
        fun parse(stored: String?): AppLanguage =
            entries.firstOrNull { it.stored == stored } ?: PHONE
    }
}

/**
 * Apply the saved app language to a base context
 * (v4.32). Phone returns the base untouched. Urdu /
 * English copy the configuration, set locale + layout
 * direction (Urdu RTL, English LTR) and wrap — every
 * other configuration field (font scale, night mode,
 * density) is preserved exactly.
 */
object AppLanguageContext {
    fun wrap(base: Context): Context {
        val stored = base.getSharedPreferences(
            SettingsStore.PREFS_NAME,
            Context.MODE_PRIVATE,
        ).getString(SettingsStore.KEY_APP_LANGUAGE, null)
        val tag = AppLanguage.parse(stored).localeTag
            ?: return base
        val locale = Locale.forLanguageTag(tag)
        val config = Configuration(base.resources.configuration)
        config.setLocale(locale)
        config.setLayoutDirection(locale)
        return base.createConfigurationContext(config)
    }
}
