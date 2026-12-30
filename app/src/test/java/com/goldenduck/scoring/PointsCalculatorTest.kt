package com.goldenduck.scoring

import org.junit.Assert.assertEquals
import org.junit.Test

class PointsCalculatorTest {

    @Test
    fun milestoneBonusTiersMatchBalancedWeights() {
        assertEquals(0.0, PointsCalculator.calculateMilestoneBonus(0), 0.001)
        assertEquals(0.0, PointsCalculator.calculateMilestoneBonus(19), 0.001)
        assertEquals(6.0, PointsCalculator.calculateMilestoneBonus(20), 0.001)
        assertEquals(6.0, PointsCalculator.calculateMilestoneBonus(29), 0.001)
        assertEquals(14.0, PointsCalculator.calculateMilestoneBonus(30), 0.001)
        assertEquals(14.0, PointsCalculator.calculateMilestoneBonus(49), 0.001)
        assertEquals(28.0, PointsCalculator.calculateMilestoneBonus(50), 0.001)
        assertEquals(28.0, PointsCalculator.calculateMilestoneBonus(79), 0.001)
        assertEquals(40.0, PointsCalculator.calculateMilestoneBonus(80), 0.001)
        assertEquals(40.0, PointsCalculator.calculateMilestoneBonus(99), 0.001)
        assertEquals(50.0, PointsCalculator.calculateMilestoneBonus(100), 0.001)
    }

    @Test
    fun battingDismissalsAndSlowStrikeRateArePunished() {
        val duck = PointsCalculator.calculatePlayerMatchPoints(
            runsScored = 0,
            fours = 0,
            sixes = 0,
            wicketsTaken = 0,
            maidens = 0,
            dotBalls = 0,
            catches = 0,
            stumpings = 0,
            runOuts = 0,
            ballsFaced = 1,
            isOut = true,
        )
        assertEquals(-10.0, duck, 0.001)

        val slowDismissal = PointsCalculator.calculatePlayerMatchPoints(
            runsScored = 6,
            fours = 0,
            sixes = 0,
            wicketsTaken = 0,
            maidens = 0,
            dotBalls = 0,
            catches = 0,
            stumpings = 0,
            runOuts = 0,
            ballsFaced = 12,
            isOut = true,
        )
        // 6 runs - 5 slow SR - 2 dismissal = -1
        assertEquals(-1.0, slowDismissal, 0.001)
    }

    @Test
    fun bowlingRewardsAndSevereEconomyPenaltiesWorkAsExpected() {
        val terribleOver = PointsCalculator.calculatePlayerMatchPoints(
            runsScored = 0,
            fours = 0,
            sixes = 0,
            wicketsTaken = 0,
            maidens = 0,
            dotBalls = 1,
            catches = 0,
            stumpings = 0,
            runOuts = 0,
            foursConceded = 2,
            sixesConceded = 2,
            widesConceded = 1,
            noBallsConceded = 1,
            runsConceded = 22,
            ballsBowled = 6,
        )
        // 1 dot - 10 (Econ >= 12) - 2 (4s) - 4 (6s) - 1 (wd) - 2 (nb) = -18
        assertEquals(-18.0, terribleOver, 0.001)

        val economicalWicketSpell = PointsCalculator.calculatePlayerMatchPoints(
            runsScored = 0,
            fours = 0,
            sixes = 0,
            wicketsTaken = 2,
            maidens = 1,
            dotBalls = 9,
            catches = 0,
            stumpings = 0,
            runOuts = 0,
            foursConceded = 1,
            sixesConceded = 0,
            widesConceded = 0,
            noBallsConceded = 0,
            runsConceded = 6,
            ballsBowled = 12,
        )
        // 2*18 + 1*8 + 9*1 + 3 (Econ <= 4) - 1 (4s) = 36 + 8 + 9 + 3 - 1 = 55
        assertEquals(55.0, economicalWicketSpell, 0.001)
    }

    @Test
    fun playerAndStatCalculatorsMatchAndPreservePotmOutcome() {
        val krishna = Player("Krishna").apply {
            runsScored = 51
            ballsFaced = 21
            fours = 3
            sixes = 6
            isOut = false
            ballsBowled = 18
            runsConceded = 16
            dotBalls = 12
            foursConceded = 3
            sixesConceded = 0
        }
        val sourav = Player("Sourav Sharma").apply {
            runsScored = 54
            ballsFaced = 32
            fours = 6
            sixes = 4
            isOut = false
            ballsBowled = 12
            runsConceded = 14
            dotBalls = 8
            foursConceded = 0
            sixesConceded = 2
        }

        val krishnaStat = PlayerMatchStatEntity.fromPlayer(krishna, "m1", "Harkesh Renegades")
        val souravStat = PlayerMatchStatEntity.fromPlayer(sourav, "m1", "Sushant Hurricanes")

        assertEquals(124.0, PointsCalculator.calculatePlayerPoints(krishna), 0.001)
        assertEquals(120.0, PointsCalculator.calculatePlayerPoints(sourav), 0.001)
        assertEquals(
            PointsCalculator.calculatePlayerPoints(krishna),
            PointsCalculator.calculatePlayerStatPoints(krishnaStat),
            0.001,
        )
        assertEquals(
            PointsCalculator.calculatePlayerPoints(sourav),
            PointsCalculator.calculatePlayerStatPoints(souravStat),
            0.001,
        )
    }
}
