package com.goldenduck.scoring

import androidx.annotation.Keep

/**
 * Container for heavy match data used during Cloud Sync.
 * Kept as a separate class for robust GSON serialization.
 */
@Keep
class MatchPayload {
    var b1: List<Ball?>? = null
    var b2: List<Ball?>? = null
    var c1: List<CommentaryEntry?>? = null
    var c2: List<CommentaryEntry?>? = null
    var cj: List<CommentaryEntry?>? = null
    var p1: List<PartnershipEvent?>? = null
    var p2: List<PartnershipEvent?>? = null
    var f1: List<FowEvent?>? = null
    var f2: List<FowEvent?>? = null
    
    // Phase 5.1: Include Player Match Stats in the bundle
    var stats: List<PlayerMatchStatEntity?>? = null

    // Super Over state & innings history (backward-compatible compressed payload extension)
    var superOver: SuperOverSnapshot? = null
}

@Keep
class OpeningPlayersRecord {
    var striker: String = ""
    var nonStriker: String? = null
    var bowler: String = ""
}

@Keep
class SuperOverSnapshot {
    var isSuperOverActive: Boolean = false
    var superOverNumber: Int = 1
    var superOverInningsNumber: Int = 1
    var battingTeam: String = ""
    var bowlingTeam: String = ""
    var superOver1stInningsRuns: Int = 0
    var superOverTarget: Int? = null
    var superOver1stInnings: Innings? = null
    var superOver2ndInnings: Innings? = null
    var allSuperOverInningsHistory: List<Innings>? = null
    var dismissedBatterNames: List<String>? = null
    var previousSuperOverBattingFirst: String? = null
    var superOverWinner: String? = null
    var lastBowlerByTeam: Map<String, String>? = null
    var pendingPenaltyForSecondInnings: Int = 0
    var strikerName: String? = null
    var nonStrikerName: String? = null
    var bowlerName: String? = null
    var strikerEntryTime: Long = 0L
    var nonStrikerEntryTime: Long = 0L
    var so1OpeningStrikerName: String? = null
    var so1OpeningNonStrikerName: String? = null
    var so1OpeningBowlerName: String? = null
    var so2OpeningStrikerName: String? = null
    var so2OpeningNonStrikerName: String? = null
    var so2OpeningBowlerName: String? = null
    var soOpeningHistory: List<OpeningPlayersRecord>? = null
}
