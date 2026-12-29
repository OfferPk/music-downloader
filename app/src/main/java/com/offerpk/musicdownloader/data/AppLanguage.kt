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

    /**
     * The locale the app actually speaks (v4.39): the
     * chosen Urdu/English wins over the phone locale;
     * Phone follows the phone exactly as before.
     */
    fun effectiveLocale(
        phoneLocale: Locale = Locale.getDefault(),
    ): Locale = localeTag?.let { Locale.forLanguageTag(it) }
        ?: phoneLocale

    fun isUrdu(
        phoneLocale: Locale = Locale.getDefault(),
    ): Boolean = effectiveLocale(phoneLocale).language == "ur"
}

/**
 * Effective app language for code with no Context in
 * hand (v4.39): Format/UpdateLogic defaults, radio tags,
 * dates and the AI prompt used the PHONE locale, so an
 * Urdu app on an English phone still spoke English in
 * those corners (and the reverse). [AppLanguageContext]
 * notes the saved choice on every wrap and
 * [SettingsStore] notes it on every change; readers ask
 * here instead of Locale.getDefault(). Before any wrap
 * (unit tests, very early code) the choice is Phone, so
 * behaviour is exactly the old phone-locale default.
 */
object EffectiveAppLanguage {

    @Volatile
    private var chosen: AppLanguage? = null

    fun noteChosen(language: AppLanguage) {
        chosen = language
    }

    /** Test-only: forget the noted choice (back to Phone). */
    fun resetForTest() {
        chosen = null
    }

    fun chosen(): AppLanguage = chosen ?: AppLanguage.PHONE

    fun locale(
        phoneLocale: Locale = Locale.getDefault(),
    ): Locale = chosen().effectiveLocale(phoneLocale)

    fun isUrdu(
        phoneLocale: Locale = Locale.getDefault(),
    ): Boolean = chosen().isUrdu(phoneLocale)

    fun languageTag(
        phoneLocale: Locale = Locale.getDefault(),
    ): String = locale(phoneLocale).toLanguageTag()

    /**
     * Effective locale straight from the saved choice —
     * for unwrapped contexts (widget receiver, services)
     * whose resources still follow the phone. Also notes
     * the choice for the context-free readers above.
     */
    fun locale(context: Context): Locale {
        val stored = context.getSharedPreferences(
            SettingsStore.PREFS_NAME,
            Context.MODE_PRIVATE,
        ).getString(SettingsStore.KEY_APP_LANGUAGE, null)
        val language = AppLanguage.parse(stored)
        noteChosen(language)
        return language.effectiveLocale()
    }

    fun isUrdu(context: Context): Boolean =
        locale(context).language == "ur"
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
        val language = AppLanguage.parse(stored)
        // v4.39: context-free readers (Format, dates,
        // radio tags) follow this same choice.
        EffectiveAppLanguage.noteChosen(language)
        val tag = language.localeTag ?: return base
        val locale = Locale.forLanguageTag(tag)
        val config = Configuration(base.resources.configuration)
        config.setLocale(locale)
        config.setLayoutDirection(locale)
        return base.createConfigurationContext(config)
    }
}
