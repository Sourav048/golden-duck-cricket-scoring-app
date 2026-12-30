package com.goldenduck.scoring

/**
 * Centralized points calculator for Player of the Match (POTM) and Overall Rankings.
 * Standardizes weights across Kotlin calculations and StatsDao SQL queries.
 *
 * Point Breakdown per Action:
 * - Batting:
 *   - Runs: 1 pt per run scored
 *   - Boundaries: +2 bonus pts per 4 (6 pts total), +4 bonus pts per 6 (10 pts total)
 *   - Milestones: +6 pts (20s), +14 pts (30s), +28 pts (50s), +40 pts (80s), +50 pts (100s)
 *   - Strike Rate (min 6 balls): +6 pts if SR >= 150, -5 pts if SR < 100
 *   - Dismissals: -10 pts for a duck (0 runs out), -2 pts for any other dismissal
 * - Bowling:
 *   - Wicket: 18 pts | Maiden Over: 8 pts | Dot Ball: 1 pt
 *   - Economy (min 6 balls): +3 pts if Econ <= 4.0, -5 pts if Econ 9.0–11.99, -10 pts if Econ >= 12.0
 *   - Conceded Penalties: -1 pt per 4, -2 pts per 6, -1 pt per wide, -2 pts per no-ball
 * - Fielding:
 *   - Catch: 8 pts | Stumping: 12 pts | Run Out: 12 pts
 */
object PointsCalculator {
    const val RUN_PTS = 1.0                      // 1 point per run scored
    const val FOUR_BONUS_PTS = 2.0               // 2 bonus points for a boundary 4 (total 6 pts)
    const val SIX_BONUS_PTS = 4.0                // 4 bonus points for a boundary 6 (total 10 pts)
    const val FAST_SR_BONUS_PTS = 6.0            // +6 points for SR >= 150 (min 6 balls)
    const val SLOW_SR_PENALTY_PTS = 5.0          // -5 points for SR < 100 (min 6 balls)
    const val DISMISSAL_PENALTY_PTS = 2.0        // -2 points when dismissed (>0 runs)
    const val DUCK_PENALTY_PTS = 10.0            // -10 points for a duck (0 runs & out)

    const val WICKET_PTS = 18.0                  // 18 points per bowler wicket
    const val MAIDEN_PTS = 8.0                   // 8 points per maiden over
    const val DOT_BALL_PTS = 1.0                 // 1 point per dot ball bowled
    const val TIGHT_ECON_BONUS_PTS = 3.0         // +3 points for Economy <= 4.0 (min 6 balls)
    const val EXPENSIVE_ECON_PENALTY_PTS = 5.0   // -5 points for Economy 9.0–11.99 (min 6 balls)
    const val VERY_EXPENSIVE_ECON_PENALTY_PTS = 10.0 // -10 points for Economy >= 12.0 (min 6 balls)
    const val FOUR_CONCEDED_PENALTY_PTS = 1.0    // -1 point per boundary 4 conceded
    const val SIX_CONCEDED_PENALTY_PTS = 2.0     // -2 points per boundary 6 conceded
    const val WIDE_CONCEDED_PENALTY_PTS = 1.0    // -1 point per wide conceded
    const val NO_BALL_CONCEDED_PENALTY_PTS = 2.0 // -2 points per no-ball conceded

    const val CATCH_PTS = 8.0                    // 8 points per catch taken
    const val STUMPING_PTS = 12.0                // 12 points per stumping
    const val RUN_OUT_PTS = 12.0                 // 12 points per run out

    fun calculateMilestoneBonus(runsScored: Int): Double {
        return when {
            runsScored >= 100 -> 50.0
            runsScored >= 80 -> 40.0
            runsScored >= 50 -> 28.0
            runsScored >= 30 -> 14.0
            runsScored >= 20 -> 6.0
            else -> 0.0
        }
    }

    fun calculateStrikeRateModifier(runsScored: Int, ballsFaced: Int): Double {
        if (ballsFaced < 6) return 0.0
        return when {
            runsScored * 100 >= ballsFaced * 150 -> FAST_SR_BONUS_PTS
            runsScored < ballsFaced -> -SLOW_SR_PENALTY_PTS
            else -> 0.0
        }
    }

    fun calculateDismissalModifier(runsScored: Int, isOut: Boolean): Double {
        if (!isOut) return 0.0
        return if (runsScored == 0) -DUCK_PENALTY_PTS else -DISMISSAL_PENALTY_PTS
    }

    fun calculateEconomyModifier(runsConceded: Int, ballsBowled: Int): Double {
        if (ballsBowled < 6) return 0.0
        return when {
            runsConceded * 6 >= ballsBowled * 12 -> -VERY_EXPENSIVE_ECON_PENALTY_PTS
            runsConceded * 6 >= ballsBowled * 9 -> -EXPENSIVE_ECON_PENALTY_PTS
            runsConceded * 6 <= ballsBowled * 4 -> TIGHT_ECON_BONUS_PTS
            else -> 0.0
        }
    }

    fun calculatePlayerMatchPoints(
        runsScored: Int,
        fours: Int,
        sixes: Int,
        wicketsTaken: Int,
        maidens: Int,
        dotBalls: Int,
        catches: Int,
        stumpings: Int,
        runOuts: Int,
        foursConceded: Int = 0,
        sixesConceded: Int = 0,
        widesConceded: Int = 0,
        noBallsConceded: Int = 0,
        ballsFaced: Int = 0,
        isOut: Boolean = false,
        runsConceded: Int = 0,
        ballsBowled: Int = 0,
    ): Double {
        val battingPoints = (runsScored * RUN_PTS) +
            (fours * FOUR_BONUS_PTS) +
            (sixes * SIX_BONUS_PTS) +
            calculateMilestoneBonus(runsScored) +
            calculateStrikeRateModifier(runsScored, ballsFaced) +
            calculateDismissalModifier(runsScored, isOut)
        val bowlingPoints = (
            (wicketsTaken * WICKET_PTS) +
                (maidens * MAIDEN_PTS) +
                (dotBalls * DOT_BALL_PTS) +
                calculateEconomyModifier(runsConceded, ballsBowled)
            ) -
            (foursConceded * FOUR_CONCEDED_PENALTY_PTS) -
            (sixesConceded * SIX_CONCEDED_PENALTY_PTS) -
            (widesConceded * WIDE_CONCEDED_PENALTY_PTS) -
            (noBallsConceded * NO_BALL_CONCEDED_PENALTY_PTS)
        val fieldingPoints = (catches * CATCH_PTS) +
            (stumpings * STUMPING_PTS) +
            (runOuts * RUN_OUT_PTS)
        return battingPoints + bowlingPoints + fieldingPoints
    }

    fun calculatePlayerPoints(p: Player): Double {
        return calculatePlayerMatchPoints(
            runsScored = p.runsScored,
            fours = p.fours,
            sixes = p.sixes,
            wicketsTaken = p.wicketsTaken,
            maidens = p.maidens,
            dotBalls = p.dotBalls,
            catches = p.catches,
            stumpings = p.stumpings,
            runOuts = p.runOuts,
            foursConceded = p.foursConceded,
            sixesConceded = p.sixesConceded,
            widesConceded = p.widesConceded,
            noBallsConceded = p.noBallsConceded,
            ballsFaced = p.ballsFaced,
            isOut = p.isOut,
            runsConceded = p.runsConceded,
            ballsBowled = p.ballsBowled,
        )
    }

    fun calculatePlayerStatPoints(s: PlayerMatchStatEntity): Double {
        return calculatePlayerMatchPoints(
            runsScored = s.runsScored,
            fours = s.fours,
            sixes = s.sixes,
            wicketsTaken = s.wicketsTaken,
            maidens = s.maidens,
            dotBalls = s.dotBalls,
            catches = s.catches,
            stumpings = s.stumpings,
            runOuts = s.runOuts,
            foursConceded = s.foursConceded,
            sixesConceded = s.sixesConceded,
            widesConceded = s.widesConceded,
            noBallsConceded = s.noBallsConceded,
            ballsFaced = s.ballsFaced,
            isOut = s.isOut,
            runsConceded = s.runsConceded,
            ballsBowled = s.ballsBowled,
        )
    }
}
