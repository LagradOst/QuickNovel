package com.lagradost.quicknovel.network

import android.content.Context
import android.content.SharedPreferences
import androidx.preference.PreferenceManager

fun CloudflareSettings.Companion.from(preferences: SharedPreferences): CloudflareSettings {
    val values: Map<String, Any?> = runCatching { preferences.all }.getOrNull() ?: emptyMap()
    return fromValues(values)
}

fun CloudflareSettings.Companion.from(context: Context): CloudflareSettings =
    from(PreferenceManager.getDefaultSharedPreferences(context))

fun CloudflareSettings.Companion.fromPreferences(preferences: SharedPreferences): CloudflareSettings =
    from(preferences)
