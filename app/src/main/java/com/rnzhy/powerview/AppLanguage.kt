package com.rnzhy.powerview

import android.app.Activity
import android.app.Application
import android.app.LocaleManager
import android.content.Context
import android.content.res.Configuration
import android.os.Build
import android.os.LocaleList
import kotlinx.coroutines.flow.MutableStateFlow
import java.util.Locale

class HertzFlowApp : Application() {
    override fun onCreate() {
        super.onCreate()
        AppLanguage.refresh(this, resources.configuration)
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        AppLanguage.refresh(this, newConfig)
    }
}

internal fun useEnglish(choice: String, system: String) = choice.ifEmpty { system } != "zh"

internal object AppLanguage {
    val english = MutableStateFlow(false)
    private fun prefs(context: Context) = context.getSharedPreferences("language", Context.MODE_PRIVATE)

    fun preference(context: Context): String {
        if (Build.VERSION.SDK_INT >= 33) {
            val locales = context.getSystemService(LocaleManager::class.java).applicationLocales
            return if (locales.isEmpty) "" else locales[0].language
        }
        return prefs(context).getString("locale", "").orEmpty()
    }

    fun refresh(context: Context, config: Configuration) {
        val choice = preference(context)
        english.value = useEnglish(choice, config.locales[0].language)
    }

    fun wrap(context: Context): Context {
        if (Build.VERSION.SDK_INT >= 33) return context
        val choice = preference(context)
        if (choice.isEmpty()) return context
        return context.createConfigurationContext(Configuration(context.resources.configuration).apply {
            setLocale(Locale.forLanguageTag(choice))
        })
    }

    fun choose(activity: Activity, tag: String) {
        if (preference(activity) == tag) return
        if (Build.VERSION.SDK_INT >= 33) {
            activity.getSystemService(LocaleManager::class.java).applicationLocales =
                if (tag.isEmpty()) LocaleList.getEmptyLocaleList() else LocaleList.forLanguageTags(tag)
        } else {
            prefs(activity).edit().putString("locale", tag).apply()
            refresh(activity, activity.applicationContext.resources.configuration)
            activity.recreate()
        }
    }
}

internal val inEnglish get() = AppLanguage.english.value
