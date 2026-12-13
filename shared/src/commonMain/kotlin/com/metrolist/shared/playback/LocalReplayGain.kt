package com.metrolist.shared.playback

import com.metrolist.shared.db.MusicDatabase
import com.metrolist.shared.youtube.playback.PlaybackResource

private const val REPLAY_GAIN_REFERENCE_LUFS = -18.0

internal fun localReplayGainLoudness(
    trackGainDb: Double?,
    albumGainDb: Double?,
): Double? {
    val gainDb = trackGainDb?.takeIf(Double::isFinite) ?: albumGainDb?.takeIf(Double::isFinite) ?: return null
    return REPLAY_GAIN_REFERENCE_LUFS - gainDb
}

/** iTunes Sound Check stores per-channel energy relative to 1000. Use the louder channel. */
internal fun soundCheckGainDb(tag: String?): Double? {
    val fields = tag?.trim()?.split(Regex("\\s+")) ?: return null
    if (fields.size != 10 || fields.any { it.length != 8 || it.toUIntOrNull(16) == null }) return null
    val energy = maxOf(fields[0].toUInt(16), fields[1].toUInt(16)).toDouble()
    if (energy <= 0.0) return null
    return -10.0 * kotlin.math.log10(energy / 1000.0)
}

/** Supplies the loudness estimate for a local file to the player's normalization settings. */
suspend fun MusicDatabase.withLocalReplayGain(resource: PlaybackResource): PlaybackResource {
    if (resource.perceptualLoudnessDb != null || resource.loudnessDb != null) return resource
    val song = dao().songEntitiesByIds(listOf(resource.videoId)).firstOrNull()?.takeIf { it.isLocal } ?: return resource
    val loudness = localReplayGainLoudness(song.replayGainTrackDb, song.replayGainAlbumDb)
        ?: soundCheckGainDb(song.iTunNorm)?.let { REPLAY_GAIN_REFERENCE_LUFS - it }
        ?: return resource
    return resource.copy(perceptualLoudnessDb = loudness)
}
