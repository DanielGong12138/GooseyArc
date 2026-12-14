// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.core.data

import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaFormat
import xyz.goosegba.arc.core.model.EncoderCaps

/**
 * E5-E: what this device's system encoders take (H.264 video with flexible YUV input, AAC-LC sound). Read once from
 * MediaCodecList; no third-party code, no permission. Only these sizes / rates are offered to the player.
 */
object DeviceEncoderCaps : EncoderCaps {
    private val video: MediaCodecInfo.VideoCapabilities? by lazy { find(MediaFormat.MIMETYPE_VIDEO_AVC)?.let { info ->
        val c = info.getCapabilitiesForType(MediaFormat.MIMETYPE_VIDEO_AVC)
        if (MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible in c.colorFormats) c.videoCapabilities else null
    } }
    private val aac: MediaCodecInfo.AudioCapabilities? by lazy {
        find(MediaFormat.MIMETYPE_AUDIO_AAC)?.getCapabilitiesForType(MediaFormat.MIMETYPE_AUDIO_AAC)?.audioCapabilities
    }

    /** Name of the video encoder used (for the record of a run). */
    val videoEncoderName: String? by lazy { find(MediaFormat.MIMETYPE_VIDEO_AVC)?.name }

    private fun find(mime: String): MediaCodecInfo? = runCatching {
        MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.firstOrNull { i -> i.isEncoder && i.supportedTypes.any { it.equals(mime, true) } }
    }.getOrNull()

    val available: Boolean get() = video != null

    override fun supports(width: Int, height: Int, fps: Int): Boolean {
        val v = video ?: return false
        return runCatching { v.areSizeAndRateSupported(width, height, fps.toDouble()) }.getOrDefault(false)
    }

    override val bitrate: IntRange get() = video?.bitrateRange?.let { it.lower..it.upper } ?: 300_000..300_000

    override val audioRates: Set<Int> by lazy {
        val a = aac ?: return@lazy emptySet()
        listOf(8000, 11025, 16000, 22050, 24000, 32000, 44100, 48000).filter { runCatching { a.isSampleRateSupported(it) }.getOrDefault(false) }.toSet()
    }
}
