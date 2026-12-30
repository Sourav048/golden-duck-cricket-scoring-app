package com.goldenduck.scoring

import androidx.annotation.Keep

/**
 * Lightweight projection returned by aggregate queries in StatsDao.
 * Room maps the query columns directly onto these public fields.
 */
@Keep
class PlayerTotalStat {
    @JvmField
    var playerId: String? = null
    @JvmField
    var playerName: String? = null
    @JvmField
    var photoUri: String? = null // Added for leaderboard photos
    @androidx.room.Ignore
    @JvmField
    var lastSyncedAt: Long = 0L
    @JvmField
    var total: Int = 0
}
