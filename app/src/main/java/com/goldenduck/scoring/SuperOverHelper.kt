package com.goldenduck.scoring

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.core.content.ContextCompat
import androidx.core.graphics.toColorInt

object SuperOverHelper {

    /**
     * State object to track Super Over progress without contaminating main Match/Innings models.
     */
    data class SuperOverState(
        var isSuperOverActive: Boolean = false,
        var superOverNumber: Int = 1, // 1 for 1st super over, 2 for 2nd, etc.
        var superOverInningsNumber: Int = 1, // 1 for 1st SO innings, 2 for 2nd SO innings
        var battingTeam: String = "",
        var bowlingTeam: String = "",
        var superOver1stInningsRuns: Int = 0,
        var superOverTarget: Int? = null,
        val currentOverEvents: MutableList<String> = mutableListOf(),
        var superOverStriker: Player? = null,
        var superOverNonStriker: Player? = null,
        var superOverBowler: Player? = null,
        var superOverInnings: Innings? = null,
        var superOver1stInnings: Innings? = null,
        var superOver2ndInnings: Innings? = null,
        val allSuperOverInningsHistory: MutableList<Innings> = mutableListOf(),
        val dismissedBatterNames: MutableSet<String> = mutableSetOf(),
        var previousSuperOverBattingFirst: String? = null,
        var superOverWinner: String? = null,
        val lastBowlerByTeam: MutableMap<String, String> = mutableMapOf(),
        var mainMatchPlayerStats: Map<String, Player>? = null,
        // Isolated player stats for the active Super Over innings (never pollutes mainMatchPlayerStats)
        val superOverPlayerStats: MutableMap<String, Player> = mutableMapOf(),
        // Pending penalty runs awarded to the fielding team during 1st Super Over innings
        var pendingPenaltyForSecondInnings: Int = 0,
        // Opening player snapshots per Super Over innings for deterministic MatchEngine rebuild/rollback
        var so1OpeningStrikerName: String? = null,
        var so1OpeningNonStrikerName: String? = null,
        var so1OpeningBowlerName: String? = null,
        var so2OpeningStrikerName: String? = null,
        var so2OpeningNonStrikerName: String? = null,
        var so2OpeningBowlerName: String? = null,
        val soOpeningHistory: MutableList<Triple<String, String?, String>> = mutableListOf(),
        // Cached states for undo support
        val inningsBallsBackup: MutableList<Ball> = mutableListOf()
    )

    var state: SuperOverState = SuperOverState()
    private var activeInningsCompleteDialog: AlertDialog? = null

    /**
     * Determines which team should bat first by default in the upcoming Super Over.
     * 1st Super Over: Team that batted 2nd in the main match.
     * 2nd Super Over: Alternate team (bowls 1st in 1st SO -> bats 1st in 2nd SO).
     * 3rd Super Over: Alternate back again.
     */
    fun getDefaultBattingFirstTeam(mainMatchSecondInningsBattingTeam: String?, teamAName: String, teamBName: String): String {
        return if (state.superOverNumber == 1) {
            mainMatchSecondInningsBattingTeam ?: teamBName
        } else {
            val lastBatFirst = state.previousSuperOverBattingFirst
            if (lastBatFirst != null) {
                if (lastBatFirst.equals(teamAName, ignoreCase = true)) teamBName else teamAName
            } else {
                mainMatchSecondInningsBattingTeam ?: teamBName
            }
        }
    }

    fun reset() {
        state = SuperOverState()
        activeInningsCompleteDialog?.dismiss()
        activeInningsCompleteDialog = null
    }

    fun hasSuperOverData(): Boolean {
        return state.isSuperOverActive ||
            state.superOverWinner != null ||
            state.superOver1stInnings != null ||
            state.superOver2ndInnings != null ||
            state.allSuperOverInningsHistory.isNotEmpty()
    }

    /**
     * Checks if a player has been dismissed in any Super Over of this match.
     * Per cricket rules, a batter who is dismissed in a Super Over cannot bat in any subsequent Super Over.
     */
    fun isBatterDismissedInSuperOver(playerName: String): Boolean {
        return state.dismissedBatterNames.any { it.equals(playerName.trim(), ignoreCase = true) }
    }

    /**
     * Records a dismissal in the Super Over.
     */
    fun recordSuperOverDismissal(playerName: String?) {
        if (!playerName.isNullOrBlank()) {
            state.dismissedBatterNames.add(playerName.trim())
        }
    }

    /**
     * Counts how many eligible batters a team has remaining for Super Over.
     */
    fun getEligibleBatterCount(teamNames: List<String?>?): Int {
        val names = teamNames?.filterNotNull() ?: emptyList()
        return names.count { !isBatterDismissedInSuperOver(it) }
    }

    /**
     * Checks if a team can field the required batters to start a Super Over innings.
     * If ruleEveryPlayerBats is true -> needs at least 1 batter.
     * If ruleEveryPlayerBats is false -> needs at least 2 batters.
     */
    fun canTeamFieldSuperOverBatters(teamNames: List<String?>?, ruleEveryPlayerBats: Boolean): Boolean {
        val minRequired = if (ruleEveryPlayerBats) 1 else 2
        return getEligibleBatterCount(teamNames) >= minRequired
    }

    /**
     * Returns the eligible bowlers for a team in a Super Over.
     * Standard rule: A bowler cannot bowl in consecutive Super Overs for their team if the team has >= 3 players.
     * Small team exception: If team has <= 2 players, any/both players can bowl in consecutive Super Overs.
     */
    fun getEligibleBowlers(bowlingTeam: String, allBowlers: List<String>): List<String> {
        if (allBowlers.size <= 2) {
            return allBowlers
        }
        val lastBowler = state.lastBowlerByTeam[bowlingTeam.trim().uppercase()]
        return if (lastBowler != null) {
            allBowlers.filter { !it.equals(lastBowler, ignoreCase = true) }.ifEmpty { allBowlers }
        } else {
            allBowlers
        }
    }

    /**
     * Formats the team header banner text.
     * e.g. "BLUE TEAM [SUPER OVER]" or "BLUE TEAM [2ND SUPER OVER]"
     */
    fun formatTeamNameWithSuperOver(battingTeam: String, superOverNumber: Int): String {
        val upperTeam = battingTeam.uppercase()
        val tag = when (superOverNumber) {
            1 -> "[SUPER OVER]"
            2 -> "[2ND SUPER OVER]"
            3 -> "[3RD SUPER OVER]"
            else -> "[${superOverNumber}TH SUPER OVER]"
        }
        return "$upperTeam $tag"
    }

    /**
     * Formats the overs text into "Ball: X"
     * e.g., legalBalls = 0 -> "Ball: 0", legalBalls = 4 -> "Ball: 4", legalBalls = 6 -> "Ball: 6"
     */
    fun formatSuperOverBallDisplay(legalBalls: Int): String {
        return "Ball: $legalBalls"
    }

    fun getOrCreateSuperOverPlayer(activity: MainActivity, playerName: String): Player {
        val trimmed = playerName.trim()
        val key = trimmed.lowercase()
        val existing = state.superOverPlayerStats[key]
        if (existing != null) return existing

        val pId = activity.nameToIdMap[trimmed]
            ?: activity.nameToIdMap[playerName]
            ?: activity.playerStatCache[trimmed]?.id
            ?: "local_${java.util.UUID.randomUUID()}"
        activity.nameToIdMap[trimmed] = pId
        return Player(trimmed).apply {
            this.id = pId
            this.gullyId = activity.playerStatCache[trimmed]?.gullyId ?: "local"
        }.also {
            state.superOverPlayerStats[key] = it
        }
    }

    fun syncActivePlayersFromActivity(activity: MainActivity) {
        if (!state.isSuperOverActive) return
        state.superOverStriker = activity.striker
        state.superOverNonStriker = activity.nonStriker
        state.superOverBowler = activity.bowler
    }

    /**
     * Computes max wickets for a Super Over innings:
     * standard cap is 2, reduced for small/depleted rosters so innings never deadlocks.
     */
    fun computeSuperOverMaxWickets(eligibleBatterCount: Int, ruleEveryPlayerBats: Boolean): Int {
        val safeCount = eligibleBatterCount.coerceAtLeast(1)
        return if (ruleEveryPlayerBats) {
            minOf(2, safeCount)
        } else {
            minOf(2, (safeCount - 1).coerceAtLeast(1))
        }
    }

    /**
     * Starts the Super Over with selected players.
     */
    fun startSuperOver(
        activity: MainActivity,
        strikerName: String,
        nonStrikerName: String?,
        bowlerName: String,
        battingTeam: String,
        teamAName: String,
        teamBName: String
    ) {
        val bowlingTeam = if (battingTeam.equals(teamAName, ignoreCase = true)) teamBName else teamAName

        // Snapshot main match player stats before Super Over begins so main match scorecard remains frozen
        if (state.mainMatchPlayerStats == null) {
            state.mainMatchPlayerStats = activity.playerStatCache.mapNotNull { (k, v) ->
                if (k != null) k to v.copy() else null
            }.toMap()
        }

        // Fresh isolated player stats for this Super Over innings
        state.superOverPlayerStats.clear()

        val battingRoster = if (battingTeam.equals(teamAName, ignoreCase = true)) activity.teamANames else activity.teamBNames
        val eligibleCount = getEligibleBatterCount(battingRoster)
        val computedMaxWickets = computeSuperOverMaxWickets(eligibleCount, activity.ruleEveryPlayerBats)

        // In Super Over: 1 over, max 2 wickets (capped by eligible batters)
        val soInnings = Innings(battingTeam, bowlingTeam, 1, computedMaxWickets)
        if (state.superOverInningsNumber == 2) {
            if (state.pendingPenaltyForSecondInnings > 0) {
                soInnings.addPenalty(state.pendingPenaltyForSecondInnings)
                state.pendingPenaltyForSecondInnings = 0
            }
            if (state.superOverTarget != null) {
                soInnings.target = state.superOverTarget
            }
        }

        val now = System.currentTimeMillis()
        val sPlayer = getOrCreateSuperOverPlayer(activity, strikerName).apply {
            entryTime = now
        }
        val nsPlayer = nonStrikerName?.let { nsName ->
            getOrCreateSuperOverPlayer(activity, nsName).apply {
                entryTime = now
            }
        }
        val bPlayer = getOrCreateSuperOverPlayer(activity, bowlerName)

        state.isSuperOverActive = true
        state.battingTeam = battingTeam
        state.bowlingTeam = bowlingTeam
        state.lastBowlerByTeam[bowlingTeam.trim().uppercase()] = bowlerName.trim()
        state.superOverStriker = sPlayer
        state.superOverNonStriker = nsPlayer
        state.superOverBowler = bPlayer
        state.superOverInnings = soInnings
        if (state.superOverInningsNumber == 1) {
            state.superOver1stInnings = soInnings
            state.previousSuperOverBattingFirst = battingTeam
            state.pendingPenaltyForSecondInnings = 0
            state.so1OpeningStrikerName = sPlayer.name
            state.so1OpeningNonStrikerName = nsPlayer?.name
            state.so1OpeningBowlerName = bPlayer.name
            state.so2OpeningStrikerName = null
            state.so2OpeningNonStrikerName = null
            state.so2OpeningBowlerName = null
        } else {
            state.superOver2ndInnings = soInnings
            state.so2OpeningStrikerName = sPlayer.name
            state.so2OpeningNonStrikerName = nsPlayer?.name
            state.so2OpeningBowlerName = bPlayer.name
        }
        soInnings.startNewPartnership(sPlayer.name, nsPlayer?.name ?: "N/A")
        state.currentOverEvents.clear()

        // Add Super Over Commentary Entries (matching main match structure)
        val soNumStr = when (state.superOverNumber) {
            1 -> "SUPER OVER"
            2 -> "2ND SUPER OVER"
            3 -> "3RD SUPER OVER"
            else -> "${state.superOverNumber}TH SUPER OVER"
        }

        if (state.superOverInningsNumber == 1) {
            // Tie Announcement + 1st Innings Header
            soInnings.addCommentary("Ball 1", "MATCH TIED! Moving to $soNumStr to decide the winner.", null, "FACT")
            soInnings.addCommentary("Ball 1", "$soNumStr - 1ST INNINGS", null, "SETUP_FACT")
            soInnings.addCommentary("Ball 1", "$battingTeam bats first. Rules: 1 Over (6 Balls), Max $computedMaxWickets Wickets.", null, "FACT")
            val introMsg = if (nsPlayer != null) {
                "${sPlayer.name} and ${nsPlayer.name} are at the crease. ${sPlayer.name} is on strike. ${bPlayer.name} will bowl the Super Over."
            } else {
                "${sPlayer.name} is at the crease and will be on strike. ${bPlayer.name} will bowl the Super Over."
            }
            soInnings.addCommentary("Ball 1", introMsg, null, "SETUP_FACT")
        } else {
            // 2nd Innings Header + Target Announcement
            soInnings.addCommentary("Ball 1", "$soNumStr - 2ND INNINGS", null, "SETUP_FACT")
            val target = state.superOverTarget ?: (state.superOver1stInningsRuns + 1)
            soInnings.addCommentary("Ball 1", "Target: $target Runs in 6 Balls for $battingTeam to win.", null, "FACT")
            val introMsg = if (nsPlayer != null) {
                "${sPlayer.name} and ${nsPlayer.name} are at the crease to chase $target runs. ${sPlayer.name} on strike. ${bPlayer.name} will bowl."
            } else {
                "${sPlayer.name} is at the crease to chase $target runs and will be on strike. ${bPlayer.name} will bowl."
            }
            soInnings.addCommentary("Ball 1", introMsg, null, "SETUP_FACT")
        }

        // Assign to activity for live scoring and clear any leaked main-match transient flags
        activity.striker = sPlayer
        activity.nonStriker = nsPlayer
        activity.bowler = bPlayer
        activity.currentBowlerInSpell = bPlayer.name
        activity.isFreeHitActive = false
        activity.pendingBatsmanReplacementEnd = null
        activity.isOverCompleteDialogShowing = false
        activity.isOverTransitionPending = false

        // Overwrite match.currentInnings for live view
        activity.match?.let { m ->
            m.currentInnings = soInnings
        }

        activity.isFinished = false
        activity.reconstructCurrentOverState()
        state.currentOverEvents.clear()
        state.currentOverEvents.addAll(activity.overBallsList.filterNotNull())

        // Sync unified commentary with main match history preserved
        syncSuperOverCommentary(activity)

        activity.updateUI()
        activity.viewModel?.let { vm ->
            vm.updateScore(soInnings.totalRuns, soInnings.totalWickets)
            vm.updateOverBalls(activity.overBallsList)
            vm.updateCommentary(activity.commentary)
            vm.striker.value = sPlayer
            vm.nonStriker.value = nsPlayer
            vm.bowler.value = bPlayer
        }
        if (activity.isScorer) {
            activity.saveMatchToDatabase(isFinished = false, isAbandoned = false, isLive = true)
        }
    }

    /**
     * Rebuilds unified commentary: All past Super Overs + Super Over 2nd innings + Super Over 1st innings + Main Match 2nd innings + Main Match 1st innings.
     */
    fun syncSuperOverCommentary(match: Match?, commentaryList: MutableList<CommentaryEntry?>) {
        val m = match ?: return
        commentaryList.clear()

        // 1. Current Super Over 2nd Innings (most recent)
        state.superOver2ndInnings?.let { so2 ->
            commentaryList.addAll(so2.commentary.filterNotNull())
        }
        // 2. Current Super Over 1st Innings
        state.superOver1stInnings?.let { so1 ->
            commentaryList.addAll(so1.commentary.filterNotNull())
        }
        // 3. Past Super Overs (most recent first)
        for (i in state.allSuperOverInningsHistory.indices.reversed()) {
            val pastInn = state.allSuperOverInningsHistory[i]
            commentaryList.addAll(pastInn.commentary.filterNotNull())
        }
        // 4. Main Match 2nd Innings
        m.secondInnings?.let { i2 ->
            commentaryList.addAll(i2.commentary.filterNotNull())
        }
        // 5. Main Match 1st Innings
        m.firstInnings?.let { i1 ->
            commentaryList.addAll(i1.commentary.filterNotNull())
        }
    }

    fun syncSuperOverCommentary(activity: MainActivity) {
        syncSuperOverCommentary(activity.match, activity.commentary)
    }

    /**
     * Handles Super Over innings completion.
     */
    fun handleSuperOverInningsComplete(activity: MainActivity, innings: Innings) {
        val soNumStr = when (state.superOverNumber) {
            1 -> "SUPER OVER"
            2 -> "2ND SUPER OVER"
            3 -> "3RD SUPER OVER"
            else -> "${state.superOverNumber}TH SUPER OVER"
        }

        if (state.superOverInningsNumber == 1) {
            // 1st Innings Complete -> Add commentary and show innings complete dialog
            state.superOver1stInningsRuns = innings.totalRuns
            val targetRuns = innings.totalRuns + 1
            state.superOverTarget = targetRuns

            val teamName = innings.battingTeam ?: "Team"
            val scoreMsg = "$teamName scored ${innings.totalRuns}/${innings.totalWickets} Runs in 6 Balls"
            val targetMsg = "Target: $targetRuns Runs in 6 Balls"

            innings.addCommentary("Ball 6", scoreMsg, null, "FACT")
            innings.addCommentary("Ball 6", targetMsg, null, "FACT")
            syncSuperOverCommentary(activity)
            activity.viewModel?.updateCommentary(activity.commentary)
            if (activity.isScorer) {
                activity.saveMatchToDatabase(isFinished = false, isAbandoned = false, isLive = true)
            }

            val view = activity.layoutInflater.inflate(R.layout.dialog_innings_complete, null)
            view.findViewById<TextView>(R.id.tvInningsCompleteTitle)?.text = "$soNumStr - 1ST INNINGS"
            view.findViewById<TextView>(R.id.tvInningsCompleteScore)?.text = scoreMsg
            view.findViewById<TextView>(R.id.tvInningsCompleteTarget)?.text = targetMsg

            activeInningsCompleteDialog?.dismiss()
            val dialog = ThemeManager.createDynamicBuilder(activity)
                .setView(view)
                .setCancelable(false)
                .create()
            activeInningsCompleteDialog = dialog

            view.findViewById<View>(R.id.btnNextInningsDialog)?.setOnClickListener {
                dialog.dismiss()
                activeInningsCompleteDialog = null
                startSuperOverSecondInnings(activity)
            }
            view.findViewById<View>(R.id.btnDismissDialog)?.setOnClickListener {
                dialog.dismiss()
                activeInningsCompleteDialog = null
            }

            dialog.show()
            ThemeManager.colorizeDialog(dialog)
        } else {
            // 2nd Innings Complete -> Super Over finished!
            val target = innings.target ?: (state.superOver1stInningsRuns + 1)
            val isTiedAgain = innings.totalRuns == (target - 1)

            if (isTiedAgain) {
                innings.addCommentary("Ball 6", "MATCH TIED", null, "FACT")
                innings.addCommentary("Ball 6", "$soNumStr TIED! Proceeding to next Super Over.", null, "FACT")
                syncSuperOverCommentary(activity)
                activity.viewModel?.updateCommentary(activity.commentary)

                // Archive the completed Super Over innings before advancing
                state.superOver1stInnings?.let {
                    state.allSuperOverInningsHistory.add(it)
                    state.soOpeningHistory.add(
                        Triple(
                            state.so1OpeningStrikerName ?: "",
                            state.so1OpeningNonStrikerName,
                            state.so1OpeningBowlerName ?: ""
                        )
                    )
                }
                state.superOver2ndInnings?.let {
                    state.allSuperOverInningsHistory.add(it)
                    state.soOpeningHistory.add(
                        Triple(
                            state.so2OpeningStrikerName ?: "",
                            state.so2OpeningNonStrikerName,
                            state.so2OpeningBowlerName ?: ""
                        )
                    )
                }

                state.superOverNumber++
                state.superOverInningsNumber = 1
                state.superOver1stInningsRuns = 0
                state.superOverTarget = null
                state.superOver1stInnings = null
                state.superOver2ndInnings = null
                state.so1OpeningStrikerName = null
                state.so1OpeningNonStrikerName = null
                state.so1OpeningBowlerName = null
                state.so2OpeningStrikerName = null
                state.so2OpeningNonStrikerName = null
                state.so2OpeningBowlerName = null
                state.isSuperOverActive = false
                if (activity.isScorer) {
                    activity.saveMatchToDatabase(isFinished = false, isAbandoned = false, isLive = true)
                }
                activity.showMatchFinishedDialog()
            } else {
                val winner = if (innings.totalRuns >= target) innings.battingTeam else innings.bowlingTeam
                state.superOverWinner = winner
                val finalResult = "MATCH TIED[${winner?.uppercase()} WON THE SUPER OVER]"

                val ballStr = "Ball ${innings.legalBalls.coerceAtLeast(1)}"
                innings.addCommentary(ballStr, finalResult, null, "FACT")
                innings.addCommentary(ballStr, "MATCH OVER", null, "SETUP_FACT")
                val now = System.currentTimeMillis()
                val timeStr = java.text.SimpleDateFormat("HH:mm", java.util.Locale.getDefault()).format(java.util.Date(now))
                val dateStr = java.text.SimpleDateFormat("dd MMM yyyy", java.util.Locale.getDefault()).format(java.util.Date(now)).uppercase()
                innings.addCommentary(ballStr, "Match Ended at $timeStr on $dateStr", null, "FACT")
                syncSuperOverCommentary(activity)
                activity.viewModel?.updateCommentary(activity.commentary)

                state.isSuperOverActive = false
                activity.isFinished = true
                activity.showMatchFinishedDialog()
            }
        }
    }

    /**
     * Starts the 2nd Innings of the Super Over.
     */
    internal fun startSuperOverSecondInnings(activity: MainActivity) {
        state.superOverInningsNumber = 2
        val newBattingTeam = state.bowlingTeam

        val teamAName = activity.match?.teamA ?: "Team A"
        val teamBName = activity.match?.teamB ?: "Team B"

        val isTeamABatting = newBattingTeam.equals(teamAName, ignoreCase = true)
        val chasingTeamRoster = if (isTeamABatting) activity.teamANames else activity.teamBNames

        // Check if chasing team has eligible batters according to Last Batter Standing toggle
        if (!canTeamFieldSuperOverBatters(chasingTeamRoster, activity.ruleEveryPlayerBats)) {
            // Chasing team cannot field batters -> Defending team wins!
            val defendingTeam = if (isTeamABatting) teamBName else teamAName
            state.superOverWinner = defendingTeam
            val finalResult = "MATCH TIED[${defendingTeam.uppercase()} WON THE SUPER OVER]"

            val curInn = state.superOverInnings ?: state.superOver1stInnings
            val ballStr = "Ball ${curInn?.legalBalls?.coerceAtLeast(1) ?: 6}"
            curInn?.addCommentary(ballStr, "$newBattingTeam has no eligible batters to chase.", null, "FACT")
            curInn?.addCommentary(ballStr, finalResult, null, "FACT")
            curInn?.addCommentary(ballStr, "MATCH OVER", null, "SETUP_FACT")
            val now = System.currentTimeMillis()
            val timeStr = java.text.SimpleDateFormat("HH:mm", java.util.Locale.getDefault()).format(java.util.Date(now))
            val dateStr = java.text.SimpleDateFormat("dd MMM yyyy", java.util.Locale.getDefault()).format(java.util.Date(now)).uppercase()
            curInn?.addCommentary(ballStr, "Match Ended at $timeStr on $dateStr", null, "FACT")
            syncSuperOverCommentary(activity)
            activity.viewModel?.updateCommentary(activity.commentary)

            state.isSuperOverActive = false
            activity.isFinished = true
            activity.showMatchFinishedDialog()
            return
        }

        MatchFinishHelper.promptSuperOverPlayers(
            activity = activity,
            battingTeam = newBattingTeam,
            teamAName = teamAName,
            teamBName = teamBName,
            teamANames = activity.teamANames,
            teamBNames = activity.teamBNames,
            ruleEveryPlayerBats = activity.ruleEveryPlayerBats,
            onComplete = { striker, nonStriker, bowler ->
                startSuperOver(
                    activity = activity,
                    strikerName = striker,
                    nonStrikerName = nonStriker,
                    bowlerName = bowler,
                    battingTeam = newBattingTeam,
                    teamAName = teamAName,
                    teamBName = teamBName
                )
            }
        )
    }

    fun canUndoCompletedSuperOver(): Boolean {
        return state.superOver2ndInnings != null ||
            state.superOver1stInnings != null ||
            state.allSuperOverInningsHistory.isNotEmpty()
    }

    private fun stripTrailingSuperOverEndCommentary(innings: Innings) {
        while (innings.commentary.isNotEmpty()) {
            val top = innings.commentary.firstOrNull()?.text ?: break
            val isEndBanner = top.startsWith("Match Ended at ", ignoreCase = true) ||
                top.equals("MATCH OVER", ignoreCase = true) ||
                top.startsWith("MATCH TIED", ignoreCase = true) ||
                top.contains("Proceeding to next Super Over", ignoreCase = true) ||
                top.startsWith("Target: ", ignoreCase = true) ||
                top.contains("Runs in 6 Balls", ignoreCase = true) ||
                top.contains("no eligible batters", ignoreCase = true)
            if (isEndBanner) {
                innings.commentary.removeAt(0)
            } else {
                break
            }
        }
    }

    private fun isRetiredHurtBall(ball: Ball): Boolean {
        return ball.wicketDetail?.dismissalType == DismissalType.RETIRED_HURT ||
            (ball.wicketDetail == null && ball.dismissalInfo?.trim().equals("retired hurt", ignoreCase = true))
    }

    private fun reconcileDismissedBatters(activity: MainActivity) {
        val dismissed = mutableSetOf<String>()
        val allInnings = state.allSuperOverInningsHistory + listOfNotNull(state.superOver1stInnings, state.superOver2ndInnings)
        for (inn in allInnings) {
            for (b in inn.balls) {
                if (!b.isWicket) continue
                if (isRetiredHurtBall(b)) continue
                val outName = b.outPlayerName
                    ?: b.wicketDetail?.dismissedPlayerId?.let { id -> activity.getPlayerById(id)?.name }
                    ?: b.batsmanName
                if (!outName.isNullOrBlank()) {
                    dismissed.add(outName.trim())
                }
            }
        }
        state.dismissedBatterNames.clear()
        state.dismissedBatterNames.addAll(dismissed)
    }

    private fun reconcileLastBowlerByTeam(activity: MainActivity) {
        state.lastBowlerByTeam.clear()
        val ordered = state.allSuperOverInningsHistory + listOfNotNull(state.superOver1stInnings, state.superOver2ndInnings)
        for (inn in ordered) {
            val bTeam = inn.bowlingTeam?.trim()?.uppercase() ?: continue
            val bName = inn.balls.lastOrNull { it.type != BallType.PENALTY }?.bowlerName
                ?: if (inn === state.superOverInnings) activity.bowler?.name else null
            if (!bName.isNullOrBlank()) {
                state.lastBowlerByTeam[bTeam] = bName.trim()
            }
        }
    }

    private fun rebuildSuperOverInningsState(
        activity: MainActivity,
        innings: Innings,
        isSo1: Boolean,
        undoneBall: Ball? = null
    ): MatchState {
        val savedTarget = innings.target
        val currentBalls = ArrayList(innings.balls)

        val openingTriple = if (isSo1) {
            Triple(state.so1OpeningStrikerName, state.so1OpeningNonStrikerName, state.so1OpeningBowlerName)
        } else {
            Triple(state.so2OpeningStrikerName, state.so2OpeningNonStrikerName, state.so2OpeningBowlerName)
        }
        val firstPlayableBall = currentBalls.firstOrNull { it.type != BallType.PENALTY }
            ?: if (undoneBall?.type != BallType.PENALTY) undoneBall else null

        val initStrikerName = openingTriple.first?.takeIf { it.isNotBlank() }
            ?: firstPlayableBall?.batsmanName
            ?: activity.striker?.name
        val initNonStrikerName = openingTriple.second?.takeIf { it.isNotBlank() && it != initStrikerName }
            ?: firstPlayableBall?.nonStrikerName?.takeIf { it != initStrikerName }
            ?: activity.nonStriker?.name?.takeIf { it != initStrikerName }
        val initBowlerName = openingTriple.third?.takeIf { it.isNotBlank() }
            ?: firstPlayableBall?.bowlerName
            ?: activity.bowler?.name

        val initialPlayers = mutableMapOf<String, Player>()
        val rosterNames = (activity.teamANames ?: emptyList()) + (activity.teamBNames ?: emptyList())
        rosterNames.forEach { raw ->
            val trimmed = raw?.trim()
            if (!trimmed.isNullOrBlank()) {
                val prev = state.superOverPlayerStats[trimmed.lowercase()]
                val pId = prev?.id
                    ?: activity.nameToIdMap[trimmed]
                    ?: activity.nameToIdMap[raw]
                    ?: activity.playerStatCache[trimmed]?.id
                    ?: "local_${java.util.UUID.randomUUID()}"
                activity.nameToIdMap[trimmed] = pId
                val fresh = Player(trimmed).apply {
                    id = pId
                    gullyId = prev?.gullyId ?: activity.playerStatCache[trimmed]?.gullyId ?: "local"
                    entryTime = prev?.entryTime ?: 0L
                    exitTime = prev?.exitTime ?: 0L
                    minutesPlayed = prev?.minutesPlayed ?: 0
                }
                initialPlayers[pId] = fresh
            }
        }

        fun resolveInitPlayer(name: String?): Player? {
            if (name.isNullOrBlank()) return null
            val trimmed = name.trim()
            return initialPlayers.values.find { it.name.equals(trimmed, ignoreCase = true) }
                ?: getOrCreateSuperOverPlayer(activity, trimmed).let { base ->
                    Player(trimmed).apply {
                        id = base.id
                        gullyId = base.gullyId
                    }.also { p -> initialPlayers[p.id ?: trimmed] = p }
                }
        }

        val initStrikerPlayer = resolveInitPlayer(initStrikerName)
        val initNonStrikerPlayer = resolveInitPlayer(initNonStrikerName)
        val initBowlerPlayer = resolveInitPlayer(initBowlerName)

        val m = activity.match
        val initialState = MatchState(
            innings = Innings(innings.battingTeam, innings.bowlingTeam, 1, innings.maxWickets),
            playerStats = initialPlayers,
            currentStrikerName = initStrikerPlayer?.name,
            currentNonStrikerName = initNonStrikerPlayer?.name,
            currentBowlerName = initBowlerPlayer?.name,
            currentStrikerId = initStrikerPlayer?.id,
            currentNonStrikerId = initNonStrikerPlayer?.id,
            currentBowlerId = initBowlerPlayer?.id,
            isRuleRunsOnWide = m?.ruleRunsOnWide ?: activity.isRuleRunsOnWide,
            isRuleFreeHit = m?.ruleFreeHit ?: activity.isRuleFreeHit
        )

        val events = currentBalls.mapNotNull { ball ->
            if (ball.type == BallType.PENALTY) {
                val retiredHurt = ball.wicketDetail?.dismissalType == DismissalType.RETIRED_HURT ||
                    (ball.wicketDetail == null && ball.dismissalInfo?.contains("retired hurt", ignoreCase = true) == true)
                val retiredOut = ball.wicketDetail?.dismissalType == DismissalType.RETIRED_OUT ||
                    (ball.wicketDetail == null && ball.dismissalInfo?.contains("retired out", ignoreCase = true) == true)
                if (retiredHurt || retiredOut) {
                    ScoringEvent.PlayerRetired(
                        playerName = ball.wicketDetail?.dismissedPlayerId?.let { activity.getPlayerById(it)?.name }
                            ?: ball.outPlayerName ?: ball.batsmanName ?: "Batsman",
                        isHurt = retiredHurt,
                        dismissalText = if (retiredHurt) "retired hurt" else "retired out",
                        playerId = ball.wicketDetail?.dismissedPlayerId
                    )
                } else if (ball.runs > 0) {
                    ScoringEvent.PenaltyAdded(runs = ball.runs, teamName = innings.battingTeam)
                } else {
                    null
                }
            } else {
                ScoringEvent.BallBowled(
                    ball = ball,
                    facingBatsmanName = ball.batsmanName,
                    bowlerName = ball.bowlerName,
                    outPlayerName = ball.outPlayerName,
                    fielderName = ball.fielderName,
                    isStrikerEnd = ball.wicketDetail?.isStrikerEnd ?: true,
                    facingBatsmanId = ball.batsmanId,
                    bowlerId = ball.bowlerId,
                    nonStrikerId = ball.nonStrikerId,
                    outPlayerId = ball.wicketDetail?.dismissedPlayerId ?: ball.outPlayerName,
                    primaryFielderName = ball.wicketDetail?.primaryFielderId?.let { activity.getPlayerById(it)?.name ?: it },
                    secondaryFielderName = ball.wicketDetail?.secondaryFielderId?.let { activity.getPlayerById(it)?.name ?: it },
                    isExplicitSolo = (ball.nonStrikerName == null && ball.nonStrikerId == null)
                )
            }
        }

        val rebuilt = MatchEngine.rebuildState(initialState, events)

        innings.balls.clear()
        innings.balls.addAll(currentBalls)
        innings.fallOfWickets.clear()
        innings.fallOfWickets.addAll(rebuilt.innings.fallOfWickets)
        innings.partnerships.clear()
        innings.partnerships.addAll(rebuilt.innings.partnerships)
        if (innings.partnerships.isEmpty() && initStrikerName != null) {
            innings.startNewPartnership(initStrikerName, initNonStrikerName ?: "N/A")
        }
        innings.target = savedTarget
        innings.recalculateState()

        state.superOverPlayerStats.clear()
        rebuilt.playerStats.values.forEach { p ->
            val key = p.name?.trim()?.lowercase()
            if (!key.isNullOrBlank()) {
                state.superOverPlayerStats[key] = p
            }
        }

        return rebuilt
    }

    private fun reopenCompletedOrTiedSuperOverIfNeeded(activity: MainActivity): Boolean {
        if (state.isSuperOverActive) return false

        // Case 1: Super Over tied again & archived to history -> pop last 2 innings back to active SO2
        if (state.superOver2ndInnings == null && state.superOver1stInnings == null && state.allSuperOverInningsHistory.size >= 2) {
            val so2 = state.allSuperOverInningsHistory.removeAt(state.allSuperOverInningsHistory.size - 1)
            val so1 = state.allSuperOverInningsHistory.removeAt(state.allSuperOverInningsHistory.size - 1)
            val so2Open = if (state.soOpeningHistory.isNotEmpty()) state.soOpeningHistory.removeAt(state.soOpeningHistory.size - 1) else null
            val so1Open = if (state.soOpeningHistory.isNotEmpty()) state.soOpeningHistory.removeAt(state.soOpeningHistory.size - 1) else null

            stripTrailingSuperOverEndCommentary(so2)
            so2.completionTime = 0L

            state.superOverNumber = (state.superOverNumber - 1).coerceAtLeast(1)
            state.superOverInningsNumber = 2
            state.superOver1stInnings = so1
            state.superOver2ndInnings = so2
            state.superOverInnings = so2
            state.superOver1stInningsRuns = so1.totalRuns
            state.superOverTarget = so2.target ?: (so1.totalRuns + 1)
            state.battingTeam = so2.battingTeam ?: ""
            state.bowlingTeam = so2.bowlingTeam ?: ""
            state.superOverWinner = null
            state.isSuperOverActive = true
            state.previousSuperOverBattingFirst = so1.battingTeam

            so1Open?.let {
                state.so1OpeningStrikerName = it.first
                state.so1OpeningNonStrikerName = it.second
                state.so1OpeningBowlerName = it.third
            }
            so2Open?.let {
                state.so2OpeningStrikerName = it.first
                state.so2OpeningNonStrikerName = it.second
                state.so2OpeningBowlerName = it.third
            }

            activity.match?.currentInnings = so2
            activity.isFinished = false
            activity.tvFinalResultBanner?.visibility = View.GONE
            return true
        }

        // Case 2: Super Over 2nd Innings finished with a winner
        val so2 = state.superOver2ndInnings
        if (so2 != null) {
            stripTrailingSuperOverEndCommentary(so2)
            so2.completionTime = 0L
            state.superOverWinner = null
            state.superOverInningsNumber = 2
            state.superOverInnings = so2
            state.battingTeam = so2.battingTeam ?: ""
            state.bowlingTeam = so2.bowlingTeam ?: ""
            state.isSuperOverActive = true
            activity.match?.currentInnings = so2
            activity.isFinished = false
            activity.tvFinalResultBanner?.visibility = View.GONE
            return true
        }

        // Case 3: Ended via no-eligible-batters forfeit after SO1
        val so1 = state.superOver1stInnings
        if (so1 != null && state.superOverWinner != null) {
            stripTrailingSuperOverEndCommentary(so1)
            so1.completionTime = 0L
            state.superOverWinner = null
            state.superOverInningsNumber = 1
            state.superOverTarget = null
            state.superOver1stInningsRuns = 0
            state.superOverInnings = so1
            state.battingTeam = so1.battingTeam ?: ""
            state.bowlingTeam = so1.bowlingTeam ?: ""
            state.isSuperOverActive = true
            activity.match?.currentInnings = so1
            activity.isFinished = false
            activity.tvFinalResultBanner?.visibility = View.GONE
            rebuildSuperOverInningsState(activity, so1, isSo1 = true)
            return true
        }

        return false
    }

    /**
     * Handles Undo during active (or just-completed) Super Over deterministically via MatchEngine.
     */
    fun handleUndo(activity: MainActivity) {
        reopenCompletedOrTiedSuperOverIfNeeded(activity)
        val innings = state.superOverInnings ?: return

        // If 1st Super Over innings started with 0 balls, allow returning to tied match screen
        if (state.superOverInningsNumber == 1 && innings.balls.isEmpty()) {
            val confirmDialog = ThemeManager.createDynamicBuilder(activity)
                .setTitle("Cancel Super Over?")
                .setMessage("No balls have been bowled in this Super Over. Do you want to cancel it and return to the Match Result dialog?")
                .setPositiveButton("Yes") { _, _ ->
                    val m = activity.match
                    val mainLastInnings = m?.secondInnings ?: m?.firstInnings
                    m?.currentInnings = mainLastInnings
                    state.isSuperOverActive = false
                    state.superOverInnings = null
                    state.superOver1stInnings = null
                    state.superOver2ndInnings = null
                    state.superOverTarget = null
                    state.superOver1stInningsRuns = 0
                    state.pendingPenaltyForSecondInnings = 0
                    state.superOverPlayerStats.clear()
                    state.currentOverEvents.clear()
                    state.so1OpeningStrikerName = null
                    state.so1OpeningNonStrikerName = null
                    state.so1OpeningBowlerName = null
                    reconcileDismissedBatters(activity)
                    reconcileLastBowlerByTeam(activity)

                    activity.recalculateMatchState()
                    syncSuperOverCommentary(activity)
                    activity.isFinished = true
                    activity.updateUI()
                    activity.viewModel?.let { vm ->
                        mainLastInnings?.let { vm.updateScore(it.totalRuns, it.totalWickets) }
                        vm.updateOverBalls(activity.overBallsList)
                        vm.updateCommentary(activity.commentary)
                    }
                    activity.showMatchFinishedDialog()
                }
                .setNegativeButton("No", null)
                .create()
            confirmDialog.show()
            ThemeManager.colorizeDialog(confirmDialog)
            return
        }

        // If 2nd innings started but no balls bowled (ignoring carried-over penalty if user wants SO1 rollback)
        val hasPlayableBallInSo2 = innings.balls.any { it.type != BallType.PENALTY }
        if (state.superOverInningsNumber == 2 && !hasPlayableBallInSo2) {
            val i1 = state.superOver1stInnings
            if (i1 != null && i1.balls.isNotEmpty()) {
                val confirmDialog = ThemeManager.createDynamicBuilder(activity)
                    .setTitle("Re-open 1st Innings?")
                    .setMessage("Do you want to cancel the 2nd Innings start and undo the last ball of the 1st Innings of the Super Over?")
                    .setPositiveButton("Yes") { _, _ ->
                        stripTrailingSuperOverEndCommentary(i1)
                        i1.completionTime = 0L
                        state.superOverInningsNumber = 1
                        state.superOver2ndInnings = null
                        state.superOverTarget = null
                        state.superOver1stInningsRuns = 0
                        state.so2OpeningStrikerName = null
                        state.so2OpeningNonStrikerName = null
                        state.so2OpeningBowlerName = null
                        state.superOverInnings = i1
                        activity.match?.currentInnings = i1
                        state.battingTeam = i1.battingTeam ?: ""
                        state.bowlingTeam = i1.bowlingTeam ?: ""
                        state.pendingPenaltyForSecondInnings = i1.balls
                            .filter { it.dismissalInfo?.startsWith("pending_penalty:") == true }
                            .sumOf { it.dismissalInfo?.substringAfter("pending_penalty:")?.toIntOrNull() ?: 0 }

                        // Rebuild SO1 players before popping SO1's last ball
                        val rebuiltSo1 = rebuildSuperOverInningsState(activity, i1, isSo1 = true)
                        activity.striker = rebuiltSo1.currentStrikerName?.let { getOrCreateSuperOverPlayer(activity, it) }
                        activity.nonStriker = rebuiltSo1.currentNonStrikerName?.let { getOrCreateSuperOverPlayer(activity, it) }
                        activity.bowler = rebuiltSo1.currentBowlerName?.let { getOrCreateSuperOverPlayer(activity, it) }
                        activity.isFreeHitActive = rebuiltSo1.isFreeHitActive
                        syncActivePlayersFromActivity(activity)
                        reconcileLastBowlerByTeam(activity)

                        handleUndo(activity)
                    }
                    .setNegativeButton("No", null)
                    .create()
                confirmDialog.show()
                ThemeManager.colorizeDialog(confirmDialog)
                return
            }
        }

        if (innings.balls.isEmpty()) return

        val prevStriker = activity.striker
        val prevNonStriker = activity.nonStriker
        val prevBowler = activity.bowler

        // Pop last ball
        val lastBall = innings.balls.removeAt(innings.balls.size - 1)

        // Reverse special cross-innings penalty effects if needed
        if (lastBall.dismissalInfo?.startsWith("pending_penalty:") == true) {
            state.pendingPenaltyForSecondInnings = innings.balls
                .filter { it.dismissalInfo?.startsWith("pending_penalty:") == true }
                .sumOf { it.dismissalInfo?.substringAfter("pending_penalty:")?.toIntOrNull() ?: 0 }
        }
        if (lastBall.dismissalInfo?.startsWith("target_penalty:") == true) {
            val pRuns = lastBall.dismissalInfo?.substringAfter("target_penalty:")?.toIntOrNull() ?: 0
            state.superOver1stInnings?.let { so1 ->
                val pIdx = so1.balls.indexOfLast { it.type == BallType.PENALTY && it.runs == pRuns }
                if (pIdx != -1) {
                    so1.balls.removeAt(pIdx)
                    so1.recalculateState()
                }
                state.superOver1stInningsRuns = so1.totalRuns
                val newTarget = (so1.totalRuns + 1).coerceAtLeast(1)
                state.superOverTarget = newTarget
                innings.target = newTarget
            }
        }

        // Remove commentary for the undone ball
        innings.removeLastBallCommentary(lastBall)
        syncSuperOverCommentary(activity)

        // Rebuild full Super Over innings state deterministically via MatchEngine
        val isSo1 = (state.superOverInningsNumber == 1)
        val newState = rebuildSuperOverInningsState(activity, innings, isSo1 = isSo1, undoneBall = lastBall)

        activity.isFreeHitActive = newState.isFreeHitActive

        val isPenalty = lastBall.type == BallType.PENALTY
        val isRetirement = lastBall.wicketDetail?.dismissalType == DismissalType.RETIRED_HURT ||
            lastBall.wicketDetail?.dismissalType == DismissalType.RETIRED_OUT ||
            (lastBall.type == BallType.PENALTY && lastBall.dismissalInfo?.contains("retired", ignoreCase = true) == true)
        val isDummyBall = isPenalty || isRetirement

        activity.striker = newState.currentStrikerName?.let { getOrCreateSuperOverPlayer(activity, it) }
            ?: if (isPenalty && !isRetirement) prevStriker?.name?.let { getOrCreateSuperOverPlayer(activity, it) } else null
        activity.nonStriker = newState.currentNonStrikerName?.let { getOrCreateSuperOverPlayer(activity, it) }
            ?: if (isPenalty && !isRetirement) prevNonStriker?.name?.let { getOrCreateSuperOverPlayer(activity, it) } else null

        if (!isDummyBall && activity.striker == null && lastBall.batsmanName != null) {
            val candidate = getOrCreateSuperOverPlayer(activity, lastBall.batsmanName!!)
            if (!candidate.isOut && candidate.name != activity.nonStriker?.name) {
                activity.striker = candidate
            }
        }
        if (!isDummyBall && activity.nonStriker == null && lastBall.nonStrikerName != null) {
            val candidate = getOrCreateSuperOverPlayer(activity, lastBall.nonStrikerName!!)
            if (!candidate.isOut && candidate.name != activity.striker?.name) {
                activity.nonStriker = candidate
            }
        }
        if (activity.striker?.name == activity.nonStriker?.name) {
            activity.nonStriker = null
        }

        val resolvedBowlerName = when {
            !isDummyBall && !lastBall.bowlerName.isNullOrBlank() && lastBall.bowlerName != "FIELD" && lastBall.bowlerName != "RETIRED" ->
                lastBall.bowlerName
            !newState.currentBowlerName.isNullOrBlank() ->
                newState.currentBowlerName
            else ->
                innings.balls.lastOrNull { it.type != BallType.PENALTY }?.bowlerName ?: prevBowler?.name
        }
        activity.bowler = resolvedBowlerName?.let { getOrCreateSuperOverPlayer(activity, it) }

        val now = System.currentTimeMillis()
        activity.striker?.let { if (it.entryTime == 0L && !it.isOut) it.entryTime = now }
        activity.nonStriker?.let { if (it.entryTime == 0L && !it.isOut) it.entryTime = now }

        syncActivePlayersFromActivity(activity)
        reconcileDismissedBatters(activity)
        reconcileLastBowlerByTeam(activity)

        activity.currentBowlerInSpell = innings.balls.lastOrNull { it.type != BallType.PENALTY }?.bowlerName
            ?: activity.bowler?.name

        innings.completionTime = 0L
        activity.isFinished = false
        activity.tvFinalResultBanner?.visibility = View.GONE

        // Reconstruct over stats and balls list
        activity.reconstructCurrentOverState(showLastCompletedIfBoundary = false)
        state.currentOverEvents.clear()
        state.currentOverEvents.addAll(activity.overBallsList.filterNotNull())

        activity.updateUI()
        activity.viewModel?.let { vm ->
            vm.updateScore(innings.totalRuns, innings.totalWickets)
            vm.updateOverBalls(activity.overBallsList)
            vm.updateCommentary(activity.commentary)
            vm.striker.value = activity.striker
            vm.nonStriker.value = activity.nonStriker
            vm.bowler.value = activity.bowler
        }
        activity.saveMatchToDatabase(isFinished = false, isAbandoned = activity.isAbandoned, isLive = true)
    }

    /**
     * Renders the dynamic 6-to-9 expandable/shrinkable/swipable blocks into layoutSuperOverBalls.
     */
    fun renderSuperOverBallBlocks(
        context: Context,
        container: LinearLayout,
        scrollView: HorizontalScrollView,
        ballEvents: List<String>
    ) {
        container.removeAllViews()

        val totalBallsRecorded = ballEvents.size
        // Total slots to show: at least 6, or totalBallsRecorded if greater (e.g. 7, 8, 9, 10...)
        val totalSlots = totalBallsRecorded.coerceAtLeast(6)

        val marginPx = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, 3f, context.resources.displayMetrics).toInt()
        val totalMarginsCount = totalSlots - 1
        val rawWidth = scrollView.width.takeIf { it > 0 }
            ?: (context.resources.displayMetrics.widthPixels - TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, 48f, context.resources.displayMetrics).toInt())
        val availableWidth = rawWidth

        // Calculate block width based on count:
        // <= 6: width fits 6 blocks
        // 7 to 9: shrinks proportionally to fit 7..9 blocks
        // > 9: fixed width for 9 blocks, scrolls horizontally
        val divisor = when {
            totalSlots <= 6 -> 6
            totalSlots in 7..9 -> totalSlots
            else -> 9
        }
        val calculatedBlockWidth = ((availableWidth - (totalMarginsCount * marginPx * 2)) / divisor).coerceAtLeast(
            TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, 32f, context.resources.displayMetrics).toInt()
        )

        val cornerRadiusPx = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, 8f, context.resources.displayMetrics)

        // Exact palette colors matching normal ball icons
        val colorWicket = "#B71C1C".toColorInt()
        val colorSix = "#2E7D32".toColorInt()
        val colorFour = "#EF6C00".toColorInt()
        val colorWide = "#FFB300".toColorInt()
        val colorNB = "#5E35B1".toColorInt()
        val colorB = "#546E7A".toColorInt()
        val colorLB = "#3949AB".toColorInt()
        val colorPenalty = "#D81B60".toColorInt()
        val neutralBg = ContextCompat.getColor(context, R.color.btn_stat_bg)

        for (i in 0 until totalSlots) {
            val event = ballEvents.getOrNull(i)

            val tv = TextView(context).apply {
                gravity = Gravity.CENTER
                textSize = if (event != null && event.length > 2) 11f else 13f
                setTypeface(null, Typeface.BOLD)

                if (event != null) {
                    val bgColor = when {
                        event.startsWith("P") -> colorPenalty
                        event == "RH" || event == "RO" || event.endsWith("W") || event == "W" -> colorWicket
                        event == "6" -> colorSix
                        event == "4" -> colorFour
                        event.contains("WD") -> colorWide
                        event.contains("NB") -> colorNB
                        event.contains("B") -> colorB
                        event.contains("LB") -> colorLB
                        else -> neutralBg
                    }

                    val isColored = event.startsWith("P") || event == "4" || event == "6" ||
                                    event.contains("WD") || event.contains("NB") ||
                                    event == "W" || event == "RO" || event == "RH" || event.endsWith("W") ||
                                    event.contains("B") || event.contains("LB")

                    val textColor = if (isColored) Color.WHITE else ThemeManager.getContrastColor(bgColor)

                    text = if (event == "0") "•" else event
                    setTextColor(textColor)

                    background = GradientDrawable().apply {
                        shape = GradientDrawable.RECTANGLE
                        cornerRadius = cornerRadiusPx
                        setColor(bgColor)
                    }
                    alpha = 1.0f
                } else {
                    text = (i + 1).toString()
                    setTextColor(ContextCompat.getColor(context, R.color.text_primary))
                    alpha = 0.45f
                    background = ContextCompat.getDrawable(context, R.drawable.bg_super_over_ball_block)
                }

                val lp = LinearLayout.LayoutParams(calculatedBlockWidth, LinearLayout.LayoutParams.MATCH_PARENT).apply {
                    setMargins(marginPx, 0, marginPx, 0)
                }
                layoutParams = lp
            }
            container.addView(tv)
        }

        // If beyond 9 balls, automatically smooth scroll to the end
        if (totalSlots > 9) {
            scrollView.post {
                scrollView.fullScroll(View.FOCUS_RIGHT)
            }
        }
    }

    fun formatOverBallEvents(innings: Innings?, isRuleRunsOnWide: Boolean): List<String> {
        if (innings == null || innings.balls.isEmpty()) return emptyList()
        val widePenalty = if (isRuleRunsOnWide) 1 else 0
        val nbPenalty = if (isRuleRunsOnWide) 1 else 0
        val events = mutableListOf<String>()
        for (b in innings.balls) {
            val event = when {
                b.dismissalInfo?.trim().equals("retired hurt", ignoreCase = true) ||
                    b.wicketDetail?.dismissalType == DismissalType.RETIRED_HURT -> "RH"
                b.dismissalInfo?.trim().equals("retired out", ignoreCase = true) ||
                    b.wicketDetail?.dismissalType == DismissalType.RETIRED_OUT -> "RO"
                b.type == BallType.PENALTY && b.runs > 0 -> "P${b.runs}"
                b.type == BallType.PENALTY -> null
                b.isWicket -> {
                    val runsRan = when (b.type) {
                        BallType.WIDE -> (b.runs - widePenalty).coerceAtLeast(0)
                        BallType.NO_BALL -> (b.runs - nbPenalty).coerceAtLeast(0)
                        else -> b.runs
                    }
                    if (runsRan <= 0) "W" else "${runsRan}W"
                }
                b.type == BallType.BYE -> if (b.runs == 0) "." else "${b.runs}B"
                b.type == BallType.LEG_BYE -> if (b.runs == 0) "." else "${b.runs}LB"
                b.type == BallType.WIDE -> {
                    val runsRan = (b.runs - widePenalty).coerceAtLeast(0)
                    if (runsRan <= 0) "WD" else "${runsRan}WD"
                }
                b.type == BallType.NO_BALL -> {
                    val totalOffNb = (b.runs - nbPenalty).coerceAtLeast(0)
                    if (totalOffNb == 0) "NB" else "${totalOffNb}NB"
                }
                else -> b.runs.toString()
            }
            if (event != null) {
                events.add(event)
            }
        }
        return events
    }

    fun rebuildInningsPlayerStats(
        innings: Innings,
        nameToIdMap: Map<String?, String?>?,
        isRuleRunsOnWide: Boolean,
        isRuleFreeHit: Boolean,
        openingStriker: String? = null,
        openingNonStriker: String? = null,
        openingBowler: String? = null,
        teamRosterNames: List<String?>? = null
    ): MatchState {
        val currentBalls = ArrayList(innings.balls)
        val firstPlayable = currentBalls.firstOrNull { it.type != BallType.PENALTY }
        val initStrikerName = openingStriker?.takeIf { it.isNotBlank() } ?: firstPlayable?.batsmanName
        val initNonStrikerName = openingNonStriker?.takeIf { it.isNotBlank() && it != initStrikerName }
            ?: firstPlayable?.nonStrikerName?.takeIf { it != initStrikerName }
        val initBowlerName = openingBowler?.takeIf { it.isNotBlank() } ?: firstPlayable?.bowlerName

        val idToName = mutableMapOf<String, String>()
        nameToIdMap?.forEach { (name, id) ->
            if (!name.isNullOrBlank() && !id.isNullOrBlank()) {
                idToName[id] = name.trim()
            }
        }
        currentBalls.forEach { b ->
            b.batsmanId?.let { id -> b.batsmanName?.let { idToName[id] = it } }
            b.nonStrikerId?.let { id -> b.nonStrikerName?.let { idToName[id] = it } }
            b.bowlerId?.let { id -> b.bowlerName?.let { idToName[id] = it } }
        }

        val initialPlayers = mutableMapOf<String, Player>()
        fun addSeedPlayer(rawName: String?) {
            val trimmed = rawName?.trim() ?: return
            if (trimmed.isEmpty()) return
            val pId = nameToIdMap?.get(trimmed) ?: nameToIdMap?.get(rawName) ?: trimmed
            if (!initialPlayers.containsKey(pId)) {
                initialPlayers[pId] = Player(trimmed).apply { id = pId }
            }
        }
        teamRosterNames?.forEach { addSeedPlayer(it) }
        addSeedPlayer(initStrikerName)
        addSeedPlayer(initNonStrikerName)
        addSeedPlayer(initBowlerName)
        currentBalls.forEach { b ->
            addSeedPlayer(b.batsmanName)
            addSeedPlayer(b.nonStrikerName)
            addSeedPlayer(b.bowlerName)
            addSeedPlayer(b.outPlayerName)
        }

        val initStriker = initStrikerName?.let { sName ->
            initialPlayers.values.find { it.name.equals(sName.trim(), ignoreCase = true) }
        }
        val initNonStriker = initNonStrikerName?.let { nsName ->
            initialPlayers.values.find { it.name.equals(nsName.trim(), ignoreCase = true) }
        }
        val initBowler = initBowlerName?.let { bName ->
            initialPlayers.values.find { it.name.equals(bName.trim(), ignoreCase = true) }
        }

        val initialState = MatchState(
            innings = Innings(innings.battingTeam, innings.bowlingTeam, 1, innings.maxWickets),
            playerStats = initialPlayers,
            currentStrikerName = initStriker?.name,
            currentNonStrikerName = initNonStriker?.name,
            currentBowlerName = initBowler?.name,
            currentStrikerId = initStriker?.id,
            currentNonStrikerId = initNonStriker?.id,
            currentBowlerId = initBowler?.id,
            isRuleRunsOnWide = isRuleRunsOnWide,
            isRuleFreeHit = isRuleFreeHit
        )

        val events = currentBalls.mapNotNull { ball ->
            if (ball.type == BallType.PENALTY) {
                val retiredHurt = ball.wicketDetail?.dismissalType == DismissalType.RETIRED_HURT ||
                    (ball.wicketDetail == null && ball.dismissalInfo?.contains("retired hurt", ignoreCase = true) == true)
                val retiredOut = ball.wicketDetail?.dismissalType == DismissalType.RETIRED_OUT ||
                    (ball.wicketDetail == null && ball.dismissalInfo?.contains("retired out", ignoreCase = true) == true)
                if (retiredHurt || retiredOut) {
                    ScoringEvent.PlayerRetired(
                        playerName = ball.wicketDetail?.dismissedPlayerId?.let { idToName[it] }
                            ?: ball.outPlayerName ?: ball.batsmanName ?: "Batsman",
                        isHurt = retiredHurt,
                        dismissalText = if (retiredHurt) "retired hurt" else "retired out",
                        playerId = ball.wicketDetail?.dismissedPlayerId
                    )
                } else if (ball.runs > 0) {
                    ScoringEvent.PenaltyAdded(runs = ball.runs, teamName = innings.battingTeam)
                } else {
                    null
                }
            } else {
                ScoringEvent.BallBowled(
                    ball = ball,
                    facingBatsmanName = ball.batsmanName,
                    bowlerName = ball.bowlerName,
                    outPlayerName = ball.outPlayerName,
                    fielderName = ball.fielderName,
                    isStrikerEnd = ball.wicketDetail?.isStrikerEnd ?: true,
                    facingBatsmanId = ball.batsmanId,
                    bowlerId = ball.bowlerId,
                    nonStrikerId = ball.nonStrikerId,
                    outPlayerId = ball.wicketDetail?.dismissedPlayerId ?: ball.outPlayerName,
                    primaryFielderName = ball.wicketDetail?.primaryFielderId?.let { idToName[it] ?: it },
                    secondaryFielderName = ball.wicketDetail?.secondaryFielderId?.let { idToName[it] ?: it },
                    isExplicitSolo = (ball.nonStrikerName == null && ball.nonStrikerId == null)
                )
            }
        }

        return MatchEngine.rebuildState(initialState, events)
    }

    fun toSnapshot(strikerEntryTime: Long = 0L, nonStrikerEntryTime: Long = 0L): SuperOverSnapshot {
        return SuperOverSnapshot().apply {
            isSuperOverActive = state.isSuperOverActive
            superOverNumber = state.superOverNumber
            superOverInningsNumber = state.superOverInningsNumber
            battingTeam = state.battingTeam
            bowlingTeam = state.bowlingTeam
            superOver1stInningsRuns = state.superOver1stInningsRuns
            superOverTarget = state.superOverTarget
            superOver1stInnings = state.superOver1stInnings
            superOver2ndInnings = state.superOver2ndInnings
            allSuperOverInningsHistory = ArrayList(state.allSuperOverInningsHistory)
            dismissedBatterNames = ArrayList(state.dismissedBatterNames)
            previousSuperOverBattingFirst = state.previousSuperOverBattingFirst
            superOverWinner = state.superOverWinner
            lastBowlerByTeam = HashMap(state.lastBowlerByTeam)
            pendingPenaltyForSecondInnings = state.pendingPenaltyForSecondInnings
            strikerName = state.superOverStriker?.name
            nonStrikerName = state.superOverNonStriker?.name
            bowlerName = state.superOverBowler?.name
            this.strikerEntryTime = strikerEntryTime
            this.nonStrikerEntryTime = nonStrikerEntryTime
            so1OpeningStrikerName = state.so1OpeningStrikerName
            so1OpeningNonStrikerName = state.so1OpeningNonStrikerName
            so1OpeningBowlerName = state.so1OpeningBowlerName
            so2OpeningStrikerName = state.so2OpeningStrikerName
            so2OpeningNonStrikerName = state.so2OpeningNonStrikerName
            so2OpeningBowlerName = state.so2OpeningBowlerName
            soOpeningHistory = state.soOpeningHistory.map { triple ->
                OpeningPlayersRecord().apply {
                    striker = triple.first
                    nonStriker = triple.second
                    bowler = triple.third
                }
            }
        }
    }

    fun restoreFromSnapshot(
        snapshot: SuperOverSnapshot?,
        mainPlayerStats: Map<String?, Player>? = null,
        teamANames: List<String?>? = null,
        teamBNames: List<String?>? = null,
        nameToIdMap: Map<String?, String?>? = null,
        isRuleRunsOnWide: Boolean = true,
        isRuleFreeHit: Boolean = true
    ) {
        reset()
        if (snapshot == null) return

        state.isSuperOverActive = snapshot.isSuperOverActive
        state.superOverNumber = snapshot.superOverNumber.coerceAtLeast(1)
        state.superOverInningsNumber = snapshot.superOverInningsNumber.coerceIn(1, 2)
        state.battingTeam = snapshot.battingTeam
        state.bowlingTeam = snapshot.bowlingTeam
        state.superOver1stInningsRuns = snapshot.superOver1stInningsRuns
        state.superOverTarget = snapshot.superOverTarget
        state.superOver1stInnings = snapshot.superOver1stInnings?.also { it.recalculateState() }
        state.superOver2ndInnings = snapshot.superOver2ndInnings?.also { it.recalculateState() }
        snapshot.allSuperOverInningsHistory?.forEach { inn ->
            inn.recalculateState()
            state.allSuperOverInningsHistory.add(inn)
        }
        snapshot.dismissedBatterNames?.let { state.dismissedBatterNames.addAll(it) }
        state.previousSuperOverBattingFirst = snapshot.previousSuperOverBattingFirst
        state.superOverWinner = snapshot.superOverWinner
        snapshot.lastBowlerByTeam?.let { state.lastBowlerByTeam.putAll(it) }
        state.pendingPenaltyForSecondInnings = snapshot.pendingPenaltyForSecondInnings
        state.so1OpeningStrikerName = snapshot.so1OpeningStrikerName
        state.so1OpeningNonStrikerName = snapshot.so1OpeningNonStrikerName
        state.so1OpeningBowlerName = snapshot.so1OpeningBowlerName
        state.so2OpeningStrikerName = snapshot.so2OpeningStrikerName
        state.so2OpeningNonStrikerName = snapshot.so2OpeningNonStrikerName
        state.so2OpeningBowlerName = snapshot.so2OpeningBowlerName
        snapshot.soOpeningHistory?.forEach { rec ->
            state.soOpeningHistory.add(Triple(rec.striker, rec.nonStriker, rec.bowler))
        }
        if (mainPlayerStats != null) {
            state.mainMatchPlayerStats = mainPlayerStats.mapNotNull { (k, v) ->
                if (k != null) k to v.copy() else null
            }.toMap()
        }

        val activeInn = if (state.superOverInningsNumber == 2) {
            state.superOver2ndInnings ?: state.superOver1stInnings
        } else {
            state.superOver1stInnings
        }
        state.superOverInnings = activeInn

        if (activeInn != null) {
            val isSo1 = (activeInn === state.superOver1stInnings)
            val openS = if (isSo1) state.so1OpeningStrikerName else state.so2OpeningStrikerName
            val openNS = if (isSo1) state.so1OpeningNonStrikerName else state.so2OpeningNonStrikerName
            val openB = if (isSo1) state.so1OpeningBowlerName else state.so2OpeningBowlerName

            val roster = ((teamANames ?: emptyList()) + (teamBNames ?: emptyList())).filterNotNull()
            val rebuilt = rebuildInningsPlayerStats(
                innings = activeInn,
                nameToIdMap = nameToIdMap,
                isRuleRunsOnWide = isRuleRunsOnWide,
                isRuleFreeHit = isRuleFreeHit,
                openingStriker = openS ?: snapshot.strikerName,
                openingNonStriker = openNS ?: snapshot.nonStrikerName,
                openingBowler = openB ?: snapshot.bowlerName,
                teamRosterNames = roster
            )

            activeInn.fallOfWickets.clear()
            activeInn.fallOfWickets.addAll(rebuilt.innings.fallOfWickets)
            activeInn.partnerships.clear()
            activeInn.partnerships.addAll(rebuilt.innings.partnerships)
            activeInn.recalculateState()

            state.superOverPlayerStats.clear()
            rebuilt.playerStats.values.forEach { p ->
                val key = p.name?.trim()?.lowercase()
                if (!key.isNullOrBlank()) {
                    state.superOverPlayerStats[key] = p
                }
            }

            fun resolvePlayer(name: String?): Player? {
                if (name.isNullOrBlank()) return null
                return state.superOverPlayerStats[name.trim().lowercase()]
                    ?: Player(name.trim()).also { p ->
                        p.id = nameToIdMap?.get(name.trim()) ?: p.id
                        state.superOverPlayerStats[name.trim().lowercase()] = p
                    }
            }

            state.superOverStriker = resolvePlayer(snapshot.strikerName ?: rebuilt.currentStrikerName)
            state.superOverNonStriker = resolvePlayer(snapshot.nonStrikerName ?: rebuilt.currentNonStrikerName)
                ?.takeIf { it.name != state.superOverStriker?.name }
            state.superOverBowler = resolvePlayer(snapshot.bowlerName ?: rebuilt.currentBowlerName)
            state.currentOverEvents.clear()
            state.currentOverEvents.addAll(formatOverBallEvents(activeInn, isRuleRunsOnWide))
        }
    }

    data class SuperOverInningsEntry(
        val innings: Innings,
        val superOverNumber: Int,
        val inningsInSo: Int,
        val openingStriker: String? = null,
        val openingNonStriker: String? = null,
        val openingBowler: String? = null
    )

    /**
     * Returns all Super Over innings in chronological order (1st SO 1st inn, 1st SO 2nd inn, 2nd SO 1st inn, ...).
     * Reads from active [state] when Super Over data is loaded, otherwise falls back to [match?.superOverSnapshot].
     */
    fun getOrderedSuperOverInnings(match: Match?): List<SuperOverInningsEntry> {
        val result = mutableListOf<SuperOverInningsEntry>()
        val seen = HashSet<Innings>()

        if (hasSuperOverData()) {
            val history = state.allSuperOverInningsHistory
            for (i in history.indices) {
                val inn = history[i]
                if (!seen.add(inn)) continue
                val soNum = (i / 2) + 1
                val innInSo = (i % 2) + 1
                val open = state.soOpeningHistory.getOrNull(i)
                result.add(
                    SuperOverInningsEntry(
                        innings = inn,
                        superOverNumber = soNum,
                        inningsInSo = innInSo,
                        openingStriker = open?.first,
                        openingNonStriker = open?.second,
                        openingBowler = open?.third
                    )
                )
            }
            val currentSoNum = state.superOverNumber.coerceAtLeast((history.size / 2) + 1)
            state.superOver1stInnings?.let { so1 ->
                if (seen.add(so1)) {
                    result.add(
                        SuperOverInningsEntry(
                            innings = so1,
                            superOverNumber = currentSoNum,
                            inningsInSo = 1,
                            openingStriker = state.so1OpeningStrikerName,
                            openingNonStriker = state.so1OpeningNonStrikerName,
                            openingBowler = state.so1OpeningBowlerName
                        )
                    )
                }
            }
            state.superOver2ndInnings?.let { so2 ->
                if (seen.add(so2)) {
                    result.add(
                        SuperOverInningsEntry(
                            innings = so2,
                            superOverNumber = currentSoNum,
                            inningsInSo = 2,
                            openingStriker = state.so2OpeningStrikerName,
                            openingNonStriker = state.so2OpeningNonStrikerName,
                            openingBowler = state.so2OpeningBowlerName
                        )
                    )
                }
            }
            return result
        }

        val snap = match?.superOverSnapshot ?: return emptyList()
        val history = snap.allSuperOverInningsHistory ?: emptyList()
        for (i in history.indices) {
            val inn = history[i]
            if (!seen.add(inn)) continue
            val soNum = (i / 2) + 1
            val innInSo = (i % 2) + 1
            val open = snap.soOpeningHistory?.getOrNull(i)
            result.add(
                SuperOverInningsEntry(
                    innings = inn,
                    superOverNumber = soNum,
                    inningsInSo = innInSo,
                    openingStriker = open?.striker,
                    openingNonStriker = open?.nonStriker,
                    openingBowler = open?.bowler
                )
            )
        }
        val currentSoNum = snap.superOverNumber.coerceAtLeast((history.size / 2) + 1)
        snap.superOver1stInnings?.let { so1 ->
            if (seen.add(so1)) {
                result.add(
                    SuperOverInningsEntry(
                        innings = so1,
                        superOverNumber = currentSoNum,
                        inningsInSo = 1,
                        openingStriker = snap.so1OpeningStrikerName,
                        openingNonStriker = snap.so1OpeningNonStrikerName,
                        openingBowler = snap.so1OpeningBowlerName
                    )
                )
            }
        }
        snap.superOver2ndInnings?.let { so2 ->
            if (seen.add(so2)) {
                result.add(
                    SuperOverInningsEntry(
                        innings = so2,
                        superOverNumber = currentSoNum,
                        inningsInSo = 2,
                        openingStriker = snap.so2OpeningStrikerName,
                        openingNonStriker = snap.so2OpeningNonStrikerName,
                        openingBowler = snap.so2OpeningBowlerName
                    )
                )
            }
        }
        return result
    }

    fun formatSuperOverTabLabel(entry: SuperOverInningsEntry): String {
        val team = entry.innings.battingTeam?.trim()?.takeIf { it.isNotEmpty() } ?: "Team"
        val suffix = if (entry.superOverNumber <= 1) "SO" else "SO${entry.superOverNumber}"
        return "$team ($suffix)"
    }
}
