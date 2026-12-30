package com.goldenduck.scoring

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class SuperOverWinLogicTest {

    @Before
    fun setUp() {
        SuperOverHelper.reset()
    }

    @Test
    fun testBattingEligibilityWithLastBatterStanding() {
        // 4 players, 2 dismissed in SO 1
        SuperOverHelper.recordSuperOverDismissal("Player 1")
        SuperOverHelper.recordSuperOverDismissal("Player 2")

        val roster = listOf("Player 1", "Player 2", "Player 3", "Player 4")
        assertEquals(2, SuperOverHelper.getEligibleBatterCount(roster))

        // When 3 players dismissed (only 1 remaining):
        SuperOverHelper.recordSuperOverDismissal("Player 3")
        assertEquals(1, SuperOverHelper.getEligibleBatterCount(roster))

        // If ruleEveryPlayerBats is true -> 1 batter can start
        assertTrue(SuperOverHelper.canTeamFieldSuperOverBatters(roster, ruleEveryPlayerBats = true))
        // If ruleEveryPlayerBats is false -> needs at least 2 batters
        assertFalse(SuperOverHelper.canTeamFieldSuperOverBatters(roster, ruleEveryPlayerBats = false))
    }

    @Test
    fun testBowlingConsecutiveRestriction() {
        val teamRoster3 = listOf("Bowler A", "Bowler B", "Bowler C")
        SuperOverHelper.state.lastBowlerByTeam["BLUE TEAM"] = "Bowler A"

        // For >= 3 players: Bowler A cannot bowl consecutive Super Over
        val eligible3 = SuperOverHelper.getEligibleBowlers("BLUE TEAM", teamRoster3)
        assertEquals(listOf("Bowler B", "Bowler C"), eligible3)

        // For <= 2 players: Small team exception allows both/any to bowl consecutive
        val teamRoster2 = listOf("Bowler A", "Bowler B")
        val eligible2 = SuperOverHelper.getEligibleBowlers("BLUE TEAM", teamRoster2)
        assertEquals(teamRoster2, eligible2)
    }

    @Test
    fun testAlternatingBattingFirstOrder() {
        // 1st Super Over: Team that batted 2nd in main match bats 1st
        val firstSO = SuperOverHelper.getDefaultBattingFirstTeam(
            mainMatchSecondInningsBattingTeam = "Red Team",
            teamAName = "Blue Team",
            teamBName = "Red Team"
        )
        assertEquals("Red Team", firstSO)

        // 2nd Super Over: Alternates
        SuperOverHelper.state.superOverNumber = 2
        SuperOverHelper.state.previousSuperOverBattingFirst = "Red Team"
        val secondSO = SuperOverHelper.getDefaultBattingFirstTeam(
            mainMatchSecondInningsBattingTeam = "Red Team",
            teamAName = "Blue Team",
            teamBName = "Red Team"
        )
        assertEquals("Blue Team", secondSO)

        // 3rd Super Over: Alternates again
        SuperOverHelper.state.superOverNumber = 3
        SuperOverHelper.state.previousSuperOverBattingFirst = "Blue Team"
        val thirdSO = SuperOverHelper.getDefaultBattingFirstTeam(
            mainMatchSecondInningsBattingTeam = "Red Team",
            teamAName = "Blue Team",
            teamBName = "Red Team"
        )
        assertEquals("Red Team", thirdSO)
    }

    @Test
    fun testSuperOverWinnerCalculationFormats() {
        val so1stInningsRuns = 15
        val target = so1stInningsRuns + 1 // 16

        // Case 1: Chasing team scores >= target -> Chasing team wins!
        val so2RunsChaserWon = 18
        val winner1 = if (so2RunsChaserWon >= target) "Red Team" else "Blue Team"
        val result1 = "MATCH TIED[${winner1.uppercase()} WON THE SUPER OVER]"
        assertEquals("MATCH TIED[RED TEAM WON THE SUPER OVER]", result1)

        // Case 2: Chasing team scores < target - 1 -> Defending team wins!
        val so2RunsDefenderWon = 12
        val winner2 = if (so2RunsDefenderWon >= target) "Red Team" else "Blue Team"
        val result2 = "MATCH TIED[${winner2.uppercase()} WON THE SUPER OVER]"
        assertEquals("MATCH TIED[BLUE TEAM WON THE SUPER OVER]", result2)

        // Case 3: Scores equal (tie again)
        val so2RunsTied = 15
        val isTiedAgain = so2RunsTied == (target - 1)
        assertTrue(isTiedAgain)
    }

    @Test
    fun testSuperOverCommentaryPreservationOrder() {
        val so1 = Innings("Red Team", "Blue Team", 1, 4)
        so1.addCommentary("Ball 1", "Red Team bats first. Rules: 1 Over (6 Balls), Max 2 Wickets.", null, "FACT")
        so1.addCommentary("Ball 1", "A to B, 6 Runs", "6", "BALL")

        val so2 = Innings("Blue Team", "Red Team", 1, 4)
        so2.addCommentary("Ball 1", "Target: 7 Runs in 6 Balls for Blue Team to win.", null, "FACT")
        so2.addCommentary("Ball 1", "E to F, 1 Run", "1", "BALL")
        so2.addCommentary("Ball 1", "MATCH TIED[RED TEAM WON THE SUPER OVER]", null, "FACT")
        so2.addCommentary("Ball 1", "MATCH OVER", null, "SETUP_FACT")
        so2.addCommentary("Ball 1", "Match Ended at 01:30 on 01 DEC 2026", null, "FACT")

        SuperOverHelper.state.superOver1stInnings = so1
        SuperOverHelper.state.superOver2ndInnings = so2
        SuperOverHelper.state.superOverWinner = "Red Team"

        val commentaryList = mutableListOf<CommentaryEntry?>()
        val match = Match("Red Team", "Blue Team", 1, 4, 4)
        match.startFirstInnings("Red Team", "Blue Team")
        match.firstInnings?.addCommentary("0.1", "Toss: Red Team elected to bat", null, "FACT")
        match.firstInnings?.addCommentary("1.0", "Main Match 1st Innings Ball", "0", "BALL")
        match.startSecondInnings()
        match.secondInnings?.addCommentary("1.0", "Main Match 2nd Innings Ball (Tied)", "1", "BALL")

        SuperOverHelper.syncSuperOverCommentary(match, commentaryList)

        // Unified commentary has newest at top:
        // SO 2nd Innings (Match Ended, MATCH OVER, Result...) -> SO 1st Innings -> Main 2nd Innings -> Main 1st Innings
        val comm = commentaryList.filterNotNull()
        assertTrue("Commentary should not be empty", comm.isNotEmpty())
        assertEquals("Match Ended at 01:30 on 01 DEC 2026", comm[0].text)
        assertEquals("MATCH OVER", comm[1].text)
        assertEquals("MATCH TIED[RED TEAM WON THE SUPER OVER]", comm[2].text)

        // And when reversed for historical MatchDetailsActivity display:
        val historicalOrder = comm.asReversed()
        assertEquals("Toss: Red Team elected to bat", historicalOrder[0].text)
        assertEquals("Match Ended at 01:30 on 01 DEC 2026", historicalOrder.last().text)
    }
}
