package com.metrolist.shared.storage

import com.metrolist.shared.db.MusicDatabase
import com.metrolist.shared.db.entities.toSongItem
import com.metrolist.shared.model.SongItem
import com.metrolist.shared.settings.BlockedContent
import kotlin.random.Random
import kotlin.time.Clock

data class MixFile(val id: String, val bytes: Long, val lastPlayed: Long, val automatic: Boolean)

/** Only the automatic pool is charged to this budget. Downloads and ordinary cache entries are never victims. */
fun smartMixEvictions(files: List<MixFile>, budget: Long, incoming: Long = 0): Set<String> {
    require(budget >= 0 && incoming in 0..budget)
    val pool = files.filter { it.automatic }
    var excess = pool.sumOf { it.bytes } - (budget - incoming)
    if (excess <= 0L) return emptySet()
    return buildSet {
        for (file in pool.sortedWith(compareBy({ it.lastPlayed }, { it.id }))) {
            add(file.id)
            excess -= file.bytes
            if (excess <= 0L) break
        }
    }
}

suspend fun MusicDatabase.smartMixSongs(): List<SongItem> {
    val day = Clock.System.now().epochSeconds / 86_400L
    val pool = dao().smartMixCandidates().map { it.toSongItem() }
    return BlockedContent.filterSongs(pool).shuffled(Random(day))
}
