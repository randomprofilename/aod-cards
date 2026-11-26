package com.aodcards

import android.content.Context
import android.content.res.Configuration

enum class CardTheme(val preference: String, val label: Int) {
    LIGHT("light", R.string.card_theme_light),
    DARK("dark", R.string.card_theme_dark),
    SYSTEM("system", R.string.card_theme_system);

    fun colorContext(context: Context): Context {
        val nightMode = when (this) {
            LIGHT -> Configuration.UI_MODE_NIGHT_NO
            DARK -> Configuration.UI_MODE_NIGHT_YES
            SYSTEM -> return context
        }
        val uiMode = context.resources.configuration.uiMode
        if ((uiMode and Configuration.UI_MODE_NIGHT_MASK) == nightMode) return context
        val override = Configuration().apply {
            this.uiMode = (uiMode and Configuration.UI_MODE_NIGHT_MASK.inv()) or nightMode
        }
        return context.createConfigurationContext(override)
    }
}
