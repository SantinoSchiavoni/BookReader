package com.bookapp.estantes.ui

import android.content.Context
import android.content.SharedPreferences

enum class LightingMode(val key: String) {
    DAYLIGHT("daylight"),
    WARM("warm");

    fun toggled(): LightingMode = if (this == DAYLIGHT) WARM else DAYLIGHT

    companion object {
        fun fromKey(key: String?): LightingMode =
            if (key == WARM.key) WARM else DAYLIGHT
    }
}

enum class SortOrder(val key: String, val label: String) {
    TITLE("title", "Título (A–Z)"),
    AUTHOR("author", "Autor"),
    RECENT("recent", "Más nuevos primero"),
    LAST_READ("last_read", "Últimos leídos");

    companion object {
        fun fromKey(key: String?): SortOrder =
            values().firstOrNull { it.key == key } ?: TITLE
    }
}

enum class ViewMode(val key: String) {
    SHELVES("shelves"),
    LIST("list");

    fun toggled(): ViewMode = if (this == SHELVES) LIST else SHELVES

    companion object {
        fun fromKey(key: String?): ViewMode =
            if (key == LIST.key) LIST else SHELVES
    }
}

/** Persistencia liviana de preferencias visuales de Estantes. */
class UiPreferences(context: Context) {
    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    var lightingMode: LightingMode
        get() = LightingMode.fromKey(prefs.getString(KEY_LIGHTING, LightingMode.DAYLIGHT.key))
        set(value) {
            prefs.edit().putString(KEY_LIGHTING, value.key).apply()
        }

    var sortOrder: SortOrder
        get() = SortOrder.fromKey(prefs.getString(KEY_SORT, SortOrder.TITLE.key))
        set(value) {
            prefs.edit().putString(KEY_SORT, value.key).apply()
        }

    var viewMode: ViewMode
        get() = ViewMode.fromKey(prefs.getString(KEY_VIEW_MODE, ViewMode.SHELVES.key))
        set(value) {
            prefs.edit().putString(KEY_VIEW_MODE, value.key).apply()
        }

    /** Último tamaño de la escena de estantes, «ancho × 100000 + alto»; 0 si todavía no hay. */
    var sceneSize: Long
        get() = prefs.getLong(KEY_SCENE, 0L)
        set(value) {
            if (value != sceneSize) prefs.edit().putLong(KEY_SCENE, value).apply()
        }

    companion object {
        private const val PREFS_NAME = "estantes_ui_prefs"
        private const val KEY_LIGHTING = "lighting_mode"
        private const val KEY_SORT = "sort_order"
        private const val KEY_VIEW_MODE = "view_mode"
        private const val KEY_SCENE = "scene_size"
    }
}
