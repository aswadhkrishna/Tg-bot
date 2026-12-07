package com.adolfstreamx.app.player

import android.content.Context
import android.content.SharedPreferences
import android.graphics.Color

enum class PlaybackEngine(val label: String) {
    MEDIA3("Media3"),
    LIBVLC("LibVLC"),
}

enum class DecoderPreference(val label: String) {
    AUTO("Auto (HW + SW Fallback)"),
    HARDWARE("Hardware"),
    SOFTWARE("Software (LibVLC)"),
}

enum class SubtitleBgMode(val label: String, val bgArgb: Int) {
    NONE("None", Color.TRANSPARENT),
    TRANSLUCENT("Translucent", 0x99000000.toInt()),
    OPAQUE("Opaque", Color.BLACK),
}

enum class SubtitleEdgeMode(val label: String) {
    NONE("None"),
    OUTLINE("Outline"),
    DROP_SHADOW("Shadow"),
}

enum class SubtitleColorPreset(val label: String, val argb: Int) {
    WHITE("White", Color.WHITE),
    YELLOW("Yellow", 0xFFFFEB3B.toInt()),
    CYAN("Cyan", 0xFF80DEEA.toInt()),
    EMERALD("Emerald", 0xFF69F0AE.toInt()),
}

data class SubtitleStyleConfig(
    val textSizeFraction: Float = 0.0533f,
    val textSizeLabel: String = "Normal",
    val textColor: SubtitleColorPreset = SubtitleColorPreset.WHITE,
    val bgMode: SubtitleBgMode = SubtitleBgMode.TRANSLUCENT,
    val edgeMode: SubtitleEdgeMode = SubtitleEdgeMode.OUTLINE,
)

class PlayerPrefsStore(context: Context) {

    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun saveResumePosition(fileId: Int, positionMs: Long, durationMs: Long) {
        if (fileId <= 0 || positionMs < MIN_RESUME_THRESHOLD_MS) return
        val editor = prefs.edit()
        if (durationMs > 0L && positionMs >= (durationMs * 0.97).toLong()) {
            editor.remove("$KEY_RESUME_PREFIX$fileId")
        } else {
            editor.putLong("$KEY_RESUME_PREFIX$fileId", positionMs)
        }
        editor.apply()
    }

    fun getResumePosition(fileId: Int): Long {
        if (fileId <= 0) return 0L
        return prefs.getLong("$KEY_RESUME_PREFIX$fileId", 0L).coerceAtLeast(0L)
    }

    fun clearResumePosition(fileId: Int) {
        prefs.edit().remove("$KEY_RESUME_PREFIX$fileId").apply()
    }

    var aspectRatioMode: AspectRatioMode
        get() {
            val name = prefs.getString(KEY_ASPECT_MODE, AspectRatioMode.FIT.name) ?: AspectRatioMode.FIT.name
            return runCatching { AspectRatioMode.valueOf(name) }.getOrDefault(AspectRatioMode.FIT)
        }
        set(value) {
            prefs.edit().putString(KEY_ASPECT_MODE, value.name).apply()
        }

    var backgroundAudioEnabled: Boolean
        get() = prefs.getBoolean(KEY_BACKGROUND_AUDIO, false)
        set(value) {
            prefs.edit().putBoolean(KEY_BACKGROUND_AUDIO, value).apply()
        }

    var decoderPreference: DecoderPreference
        get() {
            val name = prefs.getString(KEY_DECODER_PREF, DecoderPreference.AUTO.name) ?: DecoderPreference.AUTO.name
            return runCatching { DecoderPreference.valueOf(name) }.getOrDefault(DecoderPreference.AUTO)
        }
        set(value) {
            prefs.edit().putString(KEY_DECODER_PREF, value.name).apply()
        }

    var subtitleStyle: SubtitleStyleConfig
        get() {
            val sizeLabel = prefs.getString(KEY_SUB_SIZE_LABEL, "Normal") ?: "Normal"
            val fraction = when (sizeLabel) {
                "Small" -> 0.040f
                "Large" -> 0.068f
                "Extra Large" -> 0.085f
                else -> 0.0533f
            }
            val color = runCatching {
                SubtitleColorPreset.valueOf(prefs.getString(KEY_SUB_COLOR, SubtitleColorPreset.WHITE.name)!!)
            }.getOrDefault(SubtitleColorPreset.WHITE)
            val bg = runCatching {
                SubtitleBgMode.valueOf(prefs.getString(KEY_SUB_BG, SubtitleBgMode.TRANSLUCENT.name)!!)
            }.getOrDefault(SubtitleBgMode.TRANSLUCENT)
            val edge = runCatching {
                SubtitleEdgeMode.valueOf(prefs.getString(KEY_SUB_EDGE, SubtitleEdgeMode.OUTLINE.name)!!)
            }.getOrDefault(SubtitleEdgeMode.OUTLINE)
            return SubtitleStyleConfig(
                textSizeFraction = fraction,
                textSizeLabel = sizeLabel,
                textColor = color,
                bgMode = bg,
                edgeMode = edge,
            )
        }
        set(value) {
            prefs.edit()
                .putString(KEY_SUB_SIZE_LABEL, value.textSizeLabel)
                .putString(KEY_SUB_COLOR, value.textColor.name)
                .putString(KEY_SUB_BG, value.bgMode.name)
                .putString(KEY_SUB_EDGE, value.edgeMode.name)
                .apply()
        }

    companion object {
        private const val PREFS_NAME = "adolf_streamx_player_prefs"
        private const val KEY_RESUME_PREFIX = "resume_pos_"
        private const val KEY_ASPECT_MODE = "aspect_mode"
        private const val KEY_BACKGROUND_AUDIO = "background_audio"
        private const val KEY_DECODER_PREF = "decoder_preference"
        private const val KEY_SUB_SIZE_LABEL = "sub_size_label"
        private const val KEY_SUB_COLOR = "sub_color"
        private const val KEY_SUB_BG = "sub_bg"
        private const val KEY_SUB_EDGE = "sub_edge"
        private const val MIN_RESUME_THRESHOLD_MS = 3_000L
    }
}
