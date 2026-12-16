// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.core.model

/**
 * Declarative catalogue of user-visible settings, keys and defaults (SETTINGS_SPEC §3).
 * Storage keys follow the "suggested key" column of SETTINGS_SPEC.
 *
 * Phase 1: every entry can be displayed and persisted; effects are wired in later phases.
 * [wired] marks entries whose effect is actually implemented.
 */
enum class SettingScope { GLOBAL, PER_GAME }

sealed interface SettingDef {
    val key: String
    val scope: SettingScope
    val wired: Boolean

    data class Toggle(override val key: String, val default: Boolean, override val scope: SettingScope = SettingScope.GLOBAL, override val wired: Boolean = false) : SettingDef
    data class Range(override val key: String, val default: Int, val min: Int, val max: Int, val step: Int = 1, val unit: String = "", override val scope: SettingScope = SettingScope.GLOBAL, override val wired: Boolean = false) : SettingDef
    data class Choice(override val key: String, val default: String, val options: List<String>, override val scope: SettingScope = SettingScope.GLOBAL, override val wired: Boolean = false) : SettingDef
}

object SettingKeys {
    // §3.1 display
    val filterKey = SettingDef.Choice("filterKey", "raw", listOf("raw", "clear", "crisp", "paper", "night", "lattice", "soft", "crt", "pea", "pocket"), SettingScope.PER_GAME)
    val filterStrength = SettingDef.Range("filterStrength", 100, 0, 100, scope = SettingScope.PER_GAME)
    val quality = SettingDef.Choice("quality", "native", listOf("native", "2x", "4x", "8x", "4k"), SettingScope.PER_GAME)
    val screenMode = SettingDef.Choice("screenMode", "default", listOf("fit", "default", "window", "fill"), SettingScope.PER_GAME)
    val landscapeScale = SettingDef.Range("landscapeScale", 100, 50, 100, unit = "%", scope = SettingScope.PER_GAME)
    val portraitScale = SettingDef.Range("portraitScale", 100, 50, 100, unit = "%", scope = SettingScope.PER_GAME)
    val borderless = SettingDef.Toggle("borderless", false, SettingScope.PER_GAME)
    val offsetX = SettingDef.Range("offsetX", 0, -100, 100, scope = SettingScope.PER_GAME)
    val offsetY = SettingDef.Range("offsetY", 0, -100, 100, scope = SettingScope.PER_GAME)
    val orientation = SettingDef.Choice("orientation", "landscape", listOf("landscape", "portrait", "sensor"), SettingScope.PER_GAME, wired = true)
    val frameStyle = SettingDef.Choice("frameStyle", "goosey", listOf("goosey", "plain"), SettingScope.PER_GAME)
    val fps60 = SettingDef.Toggle("fps60", true)
    /** E4-C (D-105): screenshots as the raw game picture (default) or with the current filter applied. */
    val shotFiltered = SettingDef.Toggle("shotFiltered", false, wired = true)

    // §3.2 input
    // Batch 6 (F-INP-02 / F-INP-03): order of INPUT_SPEC §4.1 / §4.2; neutral names (D-031, E-19). Global for now (per-game
    // overrides are not built yet, see BATCH6_UI_DIFF).
    val dpadStyle = SettingDef.Choice("dpadStyle", "goosey", listOf("cross", "disc", "stick", "faceted", "disc_cross", "metal", "outline", "goosey"), SettingScope.PER_GAME, wired = true)
    val abStyle = SettingDef.Choice("abStyle", "goosey", listOf("rubber", "rubber_concave", "letters", "shapes", "warm", "pixel", "outline", "goosey"), SettingScope.PER_GAME, wired = true)
    val opacity = SettingDef.Range("opacity", 85, 15, 100, unit = "%", wired = true)
    val buttonAnimations = SettingDef.Toggle("buttonAnimations", true, wired = true)
    val cartridgeRumble = SettingDef.Toggle("cartridgeRumble", false, wired = true)
    val vibrate = SettingDef.Toggle("vibrate", false, wired = true)
    val vibrateLevel = SettingDef.Range("vibrateLevel", 4, 1, 10, wired = true)
    /**
     * P6 (X-AUDIO-03, REVIEW-E5C-03): vibration of the function keys (menu, rewind, NDS swap) and the quick menu.
     * "follow" = the same as the game-key switch [vibrate] (the behaviour before P6), "on", "off".
     */
    val vibrateFunc = SettingDef.Choice("vibrateFunc", "follow", listOf("follow", "on", "off"), wired = true)
    /** P6 (REVIEW-E5D-01): turbo full press cycles per second of emulated time; Phase 5 was about 15. */
    val turboRate = SettingDef.Choice("turboRate", "30", listOf("5", "10", "15", "20", "30"), wired = true)
    val diagonal = SettingDef.Toggle("diagonal", false, wired = true)
    val showHitZones = SettingDef.Toggle("showHitZones", false, wired = true)
    val keysHighRefresh = SettingDef.Toggle("keysHighRefresh", true)
    /**
     * Phase 6 MOTION (X-MOTION-03 / 04): glass-ball look and its feedback. The tilt mode, angles and calibration are one
     * text value ([MotionConfig.KEY]); these are plain settings so they reset / back up with the rest.
     */
    val ballMaterial = SettingDef.Choice("ballMaterial", "ice", listOf("ice", "emerald", "amber", "amethyst", "silver", "obsidian"), wired = true)
    val motionSound = SettingDef.Toggle("motionSound", true, wired = true)
    val motionSoundVolume = SettingDef.Range("motionSoundVolume", 60, 0, 100, unit = "%", wired = true)
    val motionVibrate = SettingDef.Toggle("motionVibrate", false, wired = true)

    // §3.3 speed
    val ffStyle = SettingDef.Choice("ffStyle", "dial", listOf("dial", "segmented"))
    val rewindEnabled = SettingDef.Toggle("rewindEnabled", false, SettingScope.PER_GAME)
    val rewindSeconds = SettingDef.Range("rewindSeconds", 5, 1, 30, unit = "s")
    val holdBoost = SettingDef.Toggle("holdBoost", true, SettingScope.PER_GAME, wired = true)
    val holdRate = SettingDef.Range("holdRate", 4, 2, 16, unit = "×", scope = SettingScope.PER_GAME, wired = true)
    /** E5-B (X-PERF-02): performance mode — scheduling and front-end choices only, never the emulation speed. */
    val powerMode = SettingDef.Choice("powerMode", "balanced", listOf("performance", "balanced", "saver"), wired = true)

    // §3.4 audio
    val volume = SettingDef.Range("volume", 80, 0, 100, unit = "%", wired = true)
    val normalAudio = SettingDef.Toggle("normalAudio", true, wired = true)
    val gbaMusic = SettingDef.Toggle("gbaMusic", false, wired = true)
    val quiet = SettingDef.Range("quiet", 4, 2, 17, unit = "×", wired = true)
    /** E5-C: the one global mute (quick menu, pause menu, controller, settings all switch this same value). */
    val muted = SettingDef.Toggle("muted", false, wired = true)
    /** P6 (REVIEW-E5C-02): audio buffer step; "balanced" = the E5-C behaviour. */
    val audioBuffer = SettingDef.Choice("audioBuffer", "balanced", listOf("low", "balanced", "stable"), wired = true)

    // E5-E recording (X-PLAY-09 / F-RUN-08). Developer's provisional defaults (REVIEW-E5E-02): raw picture ×2, 30 fps,
    // standard quality, with game sound, NDS stacked. Values the device's encoder cannot take are not offered.
    val recSource = SettingDef.Choice("recSource", "raw", listOf("raw", "filtered"), wired = true)
    val recScale = SettingDef.Choice("recScale", "2", listOf("1", "2", "3", "4"), wired = true)
    val recFps = SettingDef.Choice("recFps", "30", listOf("30", "60"), wired = true)
    val recQuality = SettingDef.Choice("recQuality", "standard", listOf("low", "standard", "high"), wired = true)
    val recAudio = SettingDef.Toggle("recAudio", true, wired = true)
    val recNdsLayout = SettingDef.Choice("recNdsLayout", "stacked", listOf("stacked", "side", "pip"), wired = true)

    // Phase 7 / E7 (X-TOOL-03 / 04): screen text assist. Only these four values are saved (never the captured picture or
    // the text). Language tags are BCP-47; the list must be declared before the keys that use it (object init order).
    val assistLangs = listOf("ja", "en", "zh-CN", "zh-TW", "ko", "fr", "de", "es")
    val assistSources = listOf("auto") + assistLangs
    val assistSrcLang = SettingDef.Choice("assistSrcLang", "auto", assistSources, wired = true)
    val assistDstLang = SettingDef.Choice("assistDstLang", "zh-CN", assistLangs, wired = true)
    /** System TextToSpeech rate and pitch in percent (100 = the engine's normal). */
    val ttsRate = SettingDef.Range("ttsRate", 100, 50, 200, step = 10, unit = "%", wired = true)
    val ttsPitch = SettingDef.Range("ttsPitch", 100, 50, 200, step = 10, unit = "%", wired = true)

    // §3.5 app
    val lang = SettingDef.Choice("lang", "system", Languages.tags, wired = true)
    val reduceMotion = SettingDef.Toggle("reduceMotion", false, wired = true)
    val quickStart = SettingDef.Toggle("quickStart", false, wired = true)
    /** Reset Game (D-103): ask "重置游戏？" before every reset, whatever the entry. On by default. */
    val resetConfirm = SettingDef.Toggle("resetConfirm", true, wired = true)
    val mobile = SettingDef.Toggle("mobile", false)

    /** Default fast-forward stops (F-SPD-03) and the 24 selectable speeds. */
    val ffStopsDefault = listOf(1.0, 2.0, 3.0, 5.0, 8.0)
    val ffSpeeds = listOf(0.2, 0.25, 0.3, 0.4, 0.5, 0.6, 0.75, 1.0, 1.25, 1.5, 1.75, 2.0, 2.5, 3.0, 3.5, 4.0, 5.0, 6.0, 7.0, 8.0, 10.0, 12.0, 14.0, 16.0)

    val all: List<SettingDef> = listOf(
        filterKey, filterStrength, quality, screenMode, landscapeScale, portraitScale, borderless, offsetX, offsetY,
        orientation, frameStyle, fps60, dpadStyle, abStyle, opacity, buttonAnimations, cartridgeRumble, vibrate, vibrateLevel, vibrateFunc, diagonal, showHitZones,
        keysHighRefresh, ffStyle, rewindEnabled, rewindSeconds, holdBoost, holdRate, volume, normalAudio, gbaMusic, quiet, muted, audioBuffer, turboRate,
        lang, reduceMotion, quickStart, mobile, resetConfirm, shotFiltered, powerMode,
        recSource, recScale, recFps, recQuality, recAudio, recNdsLayout,
        ballMaterial, motionSound, motionSoundVolume, motionVibrate,
        assistSrcLang, assistDstLang, ttsRate, ttsPitch,
    )
}

/** F-LANG-01 language list. Tags are BCP-47; "system" = follow system. */
object Languages {
    val tags = listOf("system", "zh-CN", "zh-TW", "en-GB", "en-US", "ja", "es", "fr", "de", "ru")
    /** Languages with complete translations in this build (others fall back per DECISIONS D-017). */
    val translated = setOf("zh-CN", "en-US")
    val endonyms = mapOf(
        "zh-CN" to "简体中文", "zh-TW" to "繁體中文", "en-GB" to "English (UK)", "en-US" to "English (US)",
        "ja" to "日本語", "es" to "Español", "fr" to "Français", "de" to "Deutsch", "ru" to "Русский",
    )
}
