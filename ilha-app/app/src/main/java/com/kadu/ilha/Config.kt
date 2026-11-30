package com.kadu.ilha

import android.content.Context
import android.content.SharedPreferences
import android.graphics.Color

/** Chaves das preferências. As de IA começam com "ai_" (não redesenham a ilha). */
object K {
    const val ENABLED = "enabled"
    const val START_ON_BOOT = "start_on_boot"
    const val PILL_W = "pill_w"
    const val PILL_H = "pill_h"
    const val PANEL_W = "panel_w"
    const val OFF_X = "off_x"
    const val OFF_Y = "off_y"
    const val BELOW_SB = "below_sb"
    const val RADIUS = "radius"
    const val OPACITY = "opacity"
    const val BG = "bg"
    const val ACCENT = "accent"
    const val SHOW_CLOCK = "show_clock"
    const val SHOW_BATTERY = "show_battery"
    const val SHOW_MEDIA = "show_media"
    const val SHOW_POPUP = "show_popup"
    const val SHOW_SLIDERS = "show_sliders"
    const val SHOW_NOTIF_LIST = "show_notif_list"
    const val SHOW_AI = "show_ai"
    const val HAPTICS = "haptics"
    const val TILES = "tiles"
    const val TILE_ORDER = "tile_order"
    const val COLUMNS = "columns"
    const val IOS_STYLE = "ios_style"
    const val PILL_RADIUS = "pill_radius"
    const val THEME = "theme"              // nuvem | classico | adaptativo
    const val FS_AUTOHIDE = "fs_autohide"
    const val FS_T1 = "fs_t1"              // s até mostrar só a hora
    const val FS_T2 = "fs_t2"              // s até sumir
    const val NIGHT_START = "night_start"  // hora em que a ovelhinha fica com sono
    const val NIGHT_END = "night_end"
    const val MASCOT = "mascot"
    const val ATTACH_TOP = "attach_top"
    const val HIDE_STATUSBAR = "hide_statusbar"
    const val TOUCH_PAD = "touch_pad"
    const val BLUR = "blur"
    const val GLASS_TINT = "glass_tint"
    const val AI_GEMINI_KEY = "ai_gemini_key"
    const val AI_GEMINI_MODEL = "ai_gemini_model"
    const val AI_WEB_SEARCH = "ai_web_search"
    const val AI_PERSONA = "ai_persona"
    const val AI_FB_URL = "ai_fb_url"
    const val AI_FB_KEY = "ai_fb_key"
    const val AI_FB_MODEL = "ai_fb_model"

    /** Chaves visuais (usadas no "restaurar padrão"). */
    val VISUAL = listOf(
        PILL_W, PILL_H, PANEL_W, OFF_X, OFF_Y, BELOW_SB, RADIUS, OPACITY, BG, ACCENT,
        SHOW_CLOCK, SHOW_BATTERY, SHOW_MEDIA, SHOW_POPUP, SHOW_SLIDERS, SHOW_NOTIF_LIST,
        SHOW_AI, HAPTICS, TILES, TILE_ORDER, COLUMNS, IOS_STYLE, BLUR, GLASS_TINT,
        PILL_RADIUS, ATTACH_TOP, HIDE_STATUSBAR, TOUCH_PAD, THEME, MASCOT
    )
}

/** Valores padrão. */
object D {
    const val PILL_W = 200
    const val PILL_H = 40
    const val PANEL_W = 460
    const val OFF_X = 0
    const val OFF_Y = 6
    const val RADIUS = 30
    const val OPACITY = 100
    const val PILL_RADIUS = 20
    const val TOUCH_PAD = 16
    const val FS_T1 = 5
    const val FS_T2 = 15
    const val NIGHT_START = 18
    const val NIGHT_END = 6
    const val COLUMNS = 4
    const val BLUR = 30
    const val GLASS_TINT = 35
}

class Config private constructor(p: SharedPreferences) {
    val enabled = p.getBoolean(K.ENABLED, false)
    val startOnBoot = p.getBoolean(K.START_ON_BOOT, true)

    val pillW = p.getInt(K.PILL_W, D.PILL_W)
    val pillH = p.getInt(K.PILL_H, D.PILL_H)
    val panelW = p.getInt(K.PANEL_W, D.PANEL_W)
    val offX = p.getInt(K.OFF_X, D.OFF_X)
    val offY = p.getInt(K.OFF_Y, D.OFF_Y)
    val belowStatusBar = p.getBoolean(K.BELOW_SB, true)
    val radius = p.getInt(K.RADIUS, D.RADIUS)
    val opacity = p.getInt(K.OPACITY, D.OPACITY)
    val bg = p.getInt(K.BG, DEFAULT_BG)
    val accent = p.getInt(K.ACCENT, DEFAULT_ACCENT)

    val showClock = p.getBoolean(K.SHOW_CLOCK, true)
    val showBattery = p.getBoolean(K.SHOW_BATTERY, true)
    val showMedia = p.getBoolean(K.SHOW_MEDIA, true)
    val showPopup = p.getBoolean(K.SHOW_POPUP, true)
    val showSliders = p.getBoolean(K.SHOW_SLIDERS, true)
    val showNotifList = p.getBoolean(K.SHOW_NOTIF_LIST, true)
    val showAi = p.getBoolean(K.SHOW_AI, true)
    val haptics = p.getBoolean(K.HAPTICS, true)

    val tiles: List<String> = (p.getString(K.TILES, null) ?: Tiles.DEFAULT)
        .split(',').map { it.trim() }.filter { Tiles.byId(it) != null }
    val columns = p.getInt(K.COLUMNS, D.COLUMNS)
    val theme = p.getString(K.THEME, "nuvem") ?: "nuvem"
    val mascot = p.getBoolean(K.MASCOT, true)
    val fsAutoHide = p.getBoolean(K.FS_AUTOHIDE, true)
    val fsT1 = p.getInt(K.FS_T1, D.FS_T1)
    val fsT2 = p.getInt(K.FS_T2, D.FS_T2)
    val nightStart = p.getInt(K.NIGHT_START, D.NIGHT_START)
    val nightEnd = p.getInt(K.NIGHT_END, D.NIGHT_END)
    val pillRadius = p.getInt(K.PILL_RADIUS, D.PILL_RADIUS)
    val attachTop = p.getBoolean(K.ATTACH_TOP, false)
    // faixa preta sobre a barra de status: removida a pedido
    val hideStatusBar = false
    val touchPad = p.getInt(K.TOUCH_PAD, D.TOUCH_PAD)
    val blur = p.getInt(K.BLUR, D.BLUR)
    val glassTint = p.getInt(K.GLASS_TINT, D.GLASS_TINT)

    val geminiKey = p.getString(K.AI_GEMINI_KEY, "") ?: ""
    val geminiModel = p.getString(K.AI_GEMINI_MODEL, DEFAULT_MODEL) ?: DEFAULT_MODEL
    val webSearch = p.getBoolean(K.AI_WEB_SEARCH, true)
    val persona = p.getString(K.AI_PERSONA, DEFAULT_PERSONA) ?: DEFAULT_PERSONA
    val fbUrl = p.getString(K.AI_FB_URL, DEFAULT_FB_URL) ?: DEFAULT_FB_URL
    val fbKey = p.getString(K.AI_FB_KEY, "") ?: ""
    val fbModel = p.getString(K.AI_FB_MODEL, DEFAULT_FB_MODEL) ?: DEFAULT_FB_MODEL

    companion object {
        val DEFAULT_BG: Int = Color.BLACK
        val DEFAULT_ACCENT: Int = Color.parseColor("#3D8BFF")
        const val DEFAULT_MODEL = "gemini-flash-latest"
        const val DEFAULT_FB_URL = "https://api.groq.com/openai/v1"
        const val DEFAULT_FB_MODEL = "openai/gpt-oss-120b"
        const val DEFAULT_PERSONA =
            "Você é a Ilha, uma assistente simpática, curiosa e direta, com um toque de bom humor. " +
                "Ajuda com dúvidas rápidas, pesquisas, ideias e lembretes do dia a dia."

        fun prefs(ctx: Context): SharedPreferences =
            ctx.getSharedPreferences("ilha", Context.MODE_PRIVATE)

        fun load(ctx: Context): Config = Config(prefs(ctx))
    }
}
