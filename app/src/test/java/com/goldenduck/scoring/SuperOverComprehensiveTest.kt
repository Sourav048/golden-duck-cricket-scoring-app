package com.goldenduck.scoring

import com.google.gson.Gson
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class SuperOverComprehensiveTest {

    @Before
    fun setUp() {
        SuperOverHelper.reset()
    }

    private fun makeBall(
        runs: Int,
        type: BallType,
        batsman: String,
        bowler: String,
        batRuns: Int = if (type == BallType.NORMAL) runs else 0,
        nonStriker: String? = null,
        isWicket: Boolean = false,
        outPlayer: String? = null,
        dismissalInfo: String? = null,
        batsmanId: String? = null,
        nonStrikerId: String? = null,
        bowlerId: String? = null,
        wicketDetail: WicketDetail? = null
    ): Ball = Ball(runs, type, isWicket, batsman, bowler, batRuns, nonStriker).apply {
        this.outPlayerName = outPlayer
        this.dismissalInfo = dismissalInfo
        this.batsmanId = batsmanId
        this.nonStrikerId = nonStrikerId
        this.bowlerId = bowlerId
        this.wicketDetail = wicketDetail
    }

    @Test
    fun computeSuperOverMaxWickets_handlesNormalAndSmallSquads() {
        // Standard full squads always cap at 2 wickets
        assertEquals(2, SuperOverHelper.computeSuperOverMaxWickets(5, ruleEveryPlayerBats = false))
        assertEquals(2, SuperOverHelper.computeSuperOverMaxWickets(5, ruleEveryPlayerBats = true))

        // 2 eligible batters: without Last Batter Standing -> 1 wicket ends innings; with LBS -> 2 wickets
        assertEquals(1, SuperOverHelper.computeSuperOverMaxWickets(2, ruleEveryPlayerBats = false))
        assertEquals(2, SuperOverHelper.computeSuperOverMaxWickets(2, ruleEveryPlayerBats = true))

        // 1 eligible batter (LBS or depleted): never 0 wickets (always at least 1)
        assertEquals(1, SuperOverHelper.computeSuperOverMaxWickets(1, ruleEveryPlayerBats = true))
        assertEquals(1, SuperOverHelper.computeSuperOverMaxWickets(1, ruleEveryPlayerBats = false))
    }

    @Test
    fun rebuildInningsPlayerStats_computesAccurateSoStatsWithoutPollutingMainStats() {
        // Freeze main match stats separately
        val mainVirat = Player("Virat").apply {
            id = "p1"
            runsScored = 72
            ballsFaced = 40
            fours = 8
            sixes = 2
        }
        val mainBumrah = Player("Bumrah").apply {
            id = "p3"
            ballsBowled = 24
            runsConceded = 28
            wicketsTaken = 2
        }
        SuperOverHelper.state.mainMatchPlayerStats = mapOf(
            "Virat" to mainVirat.copy(),
            "Bumrah" to mainBumrah.copy()
        )

        val so1 = Innings("Blue Team", "Red Team", 1, 2)
        so1.balls = arrayListOf(
            makeBall(6, BallType.NORMAL, "Virat", "Bumrah", batRuns = 6, nonStriker = "Rohit", batsmanId = "p1", nonStrikerId = "p2", bowlerId = "p3"),
            makeBall(1, BallType.WIDE, "Virat", "Bumrah", batRuns = 0, nonStriker = "Rohit", batsmanId = "p1", nonStrikerId = "p2", bowlerId = "p3"),
            makeBall(
                0, BallType.NORMAL, "Virat", "Bumrah", batRuns = 0, nonStriker = "Rohit",
                isWicket = true, outPlayer = "Virat", dismissalInfo = "b Bumrah",
                batsmanId = "p1", nonStrikerId = "p2", bowlerId = "p3",
                wicketDetail = WicketDetail(dismissedPlayerId = "p1", dismissalType = DismissalType.BOWLED, bowlerId = "p3", isStrikerEnd = true)
            ),
            makeBall(4, BallType.NORMAL, "Surya", "Bumrah", batRuns = 4, nonStriker = "Rohit", batsmanId = "p4", nonStrikerId = "p2", bowlerId = "p3")
        )
        so1.recalculateState()

        val nameToId: Map<String?, String?> = mapOf("Virat" to "p1", "Rohit" to "p2", "Bumrah" to "p3", "Surya" to "p4")
        val rebuilt = SuperOverHelper.rebuildInningsPlayerStats(
            innings = so1,
            nameToIdMap = nameToId,
            isRuleRunsOnWide = true,
            isRuleFreeHit = true,
            openingStriker = "Virat",
            openingNonStriker = "Rohit",
            openingBowler = "Bumrah",
            teamRosterNames = listOf("Virat", "Rohit", "Surya", "Bumrah")
        )

        val soVirat = rebuilt.playerStats["p1"]!!
        val soBumrah = rebuilt.playerStats["p3"]!!
        val soSurya = rebuilt.playerStats["p4"]!!

        assertEquals(6, soVirat.runsScored)
        assertEquals(2, soVirat.ballsFaced)
        assertEquals(1, soVirat.sixes)
        assertTrue(soVirat.isOut)
        assertEquals("b Bumrah", soVirat.dismissalInfo)

        assertEquals(4, soSurya.runsScored)
        assertEquals(1, soSurya.ballsFaced)
        assertEquals(1, soSurya.fours)
        assertFalse(soSurya.isOut)

        assertEquals(3, soBumrah.ballsBowled)
        assertEquals(11, soBumrah.runsConceded)
        assertEquals(1, soBumrah.wicketsTaken)
        assertEquals(1, soBumrah.widesConceded)

        // Main match stats remain completely unchanged
        assertEquals(72, SuperOverHelper.state.mainMatchPlayerStats!!["Virat"]!!.runsScored)
        assertEquals(24, SuperOverHelper.state.mainMatchPlayerStats!!["Bumrah"]!!.ballsBowled)
    }

    @Test
    fun undoSimulationViaMatchEngine_restoresFreeHitStrikerAndBowlerStats() {
        val initialPlayers = mapOf(
            "p1" to Player("Batter1").apply { id = "p1" },
            "p2" to Player("Batter2").apply { id = "p2" },
            "p3" to Player("Bowler1").apply { id = "p3" }
        )
        val baseState = MatchState(
            innings = Innings("Blue Team", "Red Team", 1, 2),
            playerStats = initialPlayers,
            currentStrikerName = "Batter1",
            currentNonStrikerName = "Batter2",
            currentBowlerName = "Bowler1",
            currentStrikerId = "p1",
            currentNonStrikerId = "p2",
            currentBowlerId = "p3",
            isRuleRunsOnWide = true,
            isRuleFreeHit = true
        )

        // Ball 1: No-ball with 1 run off bat (total 2 runs) -> activates Free Hit & swaps strike to Batter2
        val nbBall = makeBall(2, BallType.NO_BALL, "Batter1", "Bowler1", batRuns = 1, nonStriker = "Batter2", batsmanId = "p1", nonStrikerId = "p2", bowlerId = "p3")
        // Ball 2: Legal dot ball bowled to Batter2 (consumes Free Hit)
        val dotBall = makeBall(0, BallType.NORMAL, "Batter2", "Bowler1", batRuns = 0, nonStriker = "Batter1", batsmanId = "p2", nonStrikerId = "p1", bowlerId = "p3")

        val afterTwoBalls = MatchEngine.rebuildState(
            baseState,
            listOf(
                ScoringEvent.BallBowled(nbBall, "Batter1", "Bowler1", facingBatsmanId = "p1", bowlerId = "p3", nonStrikerId = "p2"),
                ScoringEvent.BallBowled(dotBall, "Batter2", "Bowler1", facingBatsmanId = "p2", bowlerId = "p3", nonStrikerId = "p1")
            )
        )
        assertFalse(afterTwoBalls.isFreeHitActive)
        assertEquals(1, afterTwoBalls.innings.legalBalls)
        assertEquals(2, afterTwoBalls.innings.totalRuns)

        // Undo Ball 2 -> rebuild from remaining events -> Free Hit & Batter2 strike must return cleanly
        val afterUndo = MatchEngine.rebuildState(
            baseState,
            listOf(
                ScoringEvent.BallBowled(nbBall, "Batter1", "Bowler1", facingBatsmanId = "p1", bowlerId = "p3", nonStrikerId = "p2")
            )
        )
        assertTrue(afterUndo.isFreeHitActive)
        assertEquals("Batter2", afterUndo.currentStrikerName)
        assertEquals("Batter1", afterUndo.currentNonStrikerName)
        assertEquals(0, afterUndo.innings.legalBalls)
        assertEquals(2, afterUndo.innings.totalRuns)
        assertEquals(1, afterUndo.playerStats["p1"]!!.runsScored)
    }

    @Test
    fun snapshotAndMatchEntityRoundTrip_preservesActiveAndHistoricalSuperOver() {
        val archivedSo1 = Innings("Red Team", "Blue Team", 1, 2).apply {
            balls = arrayListOf(makeBall(6, BallType.NORMAL, "R1", "B1", batRuns = 6, nonStriker = "R2"))
            recalculateState()
        }
        val archivedSo2 = Innings("Blue Team", "Red Team", 1, 2).apply {
            target = 7
            balls = arrayListOf(makeBall(6, BallType.NORMAL, "B1", "R3", batRuns = 6, nonStriker = "B2"))
            recalculateState()
        }
        val currentSo2Inn1 = Innings("Blue Team", "Red Team", 1, 2).apply {
            balls = arrayListOf(
                makeBall(4, BallType.NORMAL, "B2", "R2", batRuns = 4, nonStriker = "B3"),
                makeBall(1, BallType.WIDE, "B2", "R2", batRuns = 0, nonStriker = "B3")
            )
            recalculateState()
        }

        SuperOverHelper.state.apply {
            isSuperOverActive = true
            superOverNumber = 2
            superOverInningsNumber = 1
            battingTeam = "Blue Team"
            bowlingTeam = "Red Team"
            previousSuperOverBattingFirst = "Blue Team"
            allSuperOverInningsHistory.addAll(listOf(archivedSo1, archivedSo2))
            soOpeningHistory.add(Triple("R1", "R2", "B1"))
            soOpeningHistory.add(Triple("B1", "B2", "R3"))
            superOver1stInnings = currentSo2Inn1
            superOverInnings = currentSo2Inn1
            so1OpeningStrikerName = "B2"
            so1OpeningNonStrikerName = "B3"
            so1OpeningBowlerName = "R2"
            dismissedBatterNames.add("R1")
            lastBowlerByTeam["RED TEAM"] = "R2"
            pendingPenaltyForSecondInnings = 5
            superOverStriker = Player("B2")
            superOverNonStriker = Player("B3")
            superOverBowler = Player("R2")
        }

        val snapshot = SuperOverHelper.toSnapshot(strikerEntryTime = 12345L, nonStrikerEntryTime = 67890L)
        val payload = MatchPayload().apply { superOver = snapshot }

        // Simulate MatchPayload JSON round-trip (same serialization used by MatchCompressor)
        val gson = Gson()
        val restoredPayload = gson.fromJson(gson.toJson(payload), MatchPayload::class.java)
        assertNotNull(restoredPayload.superOver)

        val entity = MatchEntity().apply {
            teamAName = "Blue Team"
            teamBName = "Red Team"
            firstInningsTeam = "Blue Team"
            secondInningsTeam = "Red Team"
            teamAPlayerCount = 4
            teamBPlayerCount = 4
            teamANames = arrayListOf("B1", "B2", "B3", "B4")
            teamBNames = arrayListOf("R1", "R2", "R3", "R4")
            superOverSnapshot = restoredPayload.superOver
        }

        val match = entity.toMatch()
        assertNotNull(match.superOverSnapshot)
        assertNotNull(match.currentInnings)
        assertEquals("Blue Team", match.currentInnings?.battingTeam)
        assertEquals(5, match.currentInnings?.totalRuns)

        // Restore into clean SuperOverHelper
        SuperOverHelper.reset()
        SuperOverHelper.restoreFromSnapshot(
            snapshot = match.superOverSnapshot,
            teamANames = entity.teamANames,
            teamBNames = entity.teamBNames,
            nameToIdMap = emptyMap(),
            isRuleRunsOnWide = true,
            isRuleFreeHit = true
        )

        assertTrue(SuperOverHelper.state.isSuperOverActive)
        assertEquals(2, SuperOverHelper.state.superOverNumber)
        assertEquals(2, SuperOverHelper.state.allSuperOverInningsHistory.size)
        assertEquals(5, SuperOverHelper.state.pendingPenaltyForSecondInnings)
        assertEquals("R2", SuperOverHelper.state.lastBowlerByTeam["RED TEAM"])
        assertTrue(SuperOverHelper.isBatterDismissedInSuperOver("R1"))
        assertEquals("B2", SuperOverHelper.state.superOverStriker?.name)
        assertEquals(4, SuperOverHelper.state.superOverStriker?.runsScored)
        assertEquals(listOf("4", "WD"), SuperOverHelper.state.currentOverEvents)

        // Ordered scorecard/overs tabs reflect archived SO1 + active SO2
        val orderedTabs = SuperOverHelper.getOrderedSuperOverInnings(match)
        assertEquals(3, orderedTabs.size)
        assertEquals("Red Team (SO)", SuperOverHelper.formatSuperOverTabLabel(orderedTabs[0]))
        assertEquals("Blue Team (SO)", SuperOverHelper.formatSuperOverTabLabel(orderedTabs[1]))
        assertEquals("Blue Team (SO2)", SuperOverHelper.formatSuperOverTabLabel(orderedTabs[2]))

        // Verify cloneForDisplay preserves superOverSnapshot
        val displayClone = entity.cloneForDisplay()
        assertNotNull(displayClone.superOverSnapshot)
        assertSame(entity.superOverSnapshot, displayClone.superOverSnapshot)
    }

    @Test
    fun formatOverBallEvents_handlesExtrasWicketsAndPenalties() {
        val inn = Innings("Blue", "Red", 1, 2).apply {
            balls = arrayListOf(
                makeBall(0, BallType.NORMAL, "A", "B"),
                makeBall(1, BallType.WIDE, "A", "B"),
                makeBall(3, BallType.NO_BALL, "A", "B", batRuns = 2),
                makeBall(1, BallType.NORMAL, "A", "B", batRuns = 1, isWicket = true),
                makeBall(2, BallType.BYE, "A", "B"),
                makeBall(1, BallType.LEG_BYE, "A", "B"),
                makeBall(5, BallType.PENALTY, "PENALTY", "PENALTY")
            )
        }
        val formatted = SuperOverHelper.formatOverBallEvents(inn, isRuleRunsOnWide = true)
        assertEquals(listOf("0", "WD", "2NB", "1W", "2B", "1LB", "P5"), formatted)

        val formattedNoWidePenalty = SuperOverHelper.formatOverBallEvents(inn, isRuleRunsOnWide = false)
        assertEquals(listOf("0", "1WD", "3NB", "1W", "2B", "1LB", "P5"), formattedNoWidePenalty)
    }

    @Test
    fun formatOverBallEvents_skipsZeroRunPenaltyPlaceholdersAndEmitsRetirements() {
        val inn = Innings("Blue", "Red", 1, 2).apply {
            balls = arrayListOf(
                makeBall(4, BallType.NORMAL, "A", "Z", batRuns = 4, nonStriker = "B", batsmanId = "pA", nonStrikerId = "pB", bowlerId = "pZ"),
                // 0-run placeholder penalty markers (pending_penalty / target_penalty)
                makeBall(0, BallType.PENALTY, "PENALTY", "Z", dismissalInfo = "pending_penalty:5"),
                // Retired hurt & Retired out markers
                Ball(0, BallType.PENALTY, false, "A", "Z", 0, "B").apply {
                    outPlayerName = "A"
                    dismissalInfo = "retired hurt"
                    wicketDetail = WicketDetail(dismissedPlayerId = "pA", dismissalType = DismissalType.RETIRED_HURT)
                },
                Ball(0, BallType.PENALTY, true, "C", "Z", 0, "B").apply {
                    outPlayerName = "C"
                    dismissalInfo = "retired out"
                    wicketDetail = WicketDetail(dismissedPlayerId = "pC", dismissalType = DismissalType.RETIRED_OUT)
                },
                // Real 5-run penalty
                makeBall(5, BallType.PENALTY, "PENALTY", "Z")
            )
        }

        val formatted = SuperOverHelper.formatOverBallEvents(inn, isRuleRunsOnWide = true)
        assertEquals(listOf("4", "RH", "RO", "P5"), formatted)
    }

    @Test
    fun retiredHurt_keepsSuperOverAliveUntilSecondActiveWicketAndSupportsReturn() {
        val inn = Innings("Blue", "Red", 1, 2)
        val p1 = Player("A").apply { id = "p1"; entryTime = 100L }

        // Ball 1: 1 run
        inn.balls.add(makeBall(1, BallType.NORMAL, "A", "Z", batRuns = 1, nonStriker = "B", batsmanId = "p1", nonStrikerId = "p2", bowlerId = "pZ"))
        // Retire A hurt (not a wicket)
        inn.recordRetired(p1, isWicket = false, info = "retired hurt", sName = "B", nsName = "A", bName = "Z")
        inn.recalculateState()
        assertEquals(1, inn.retiredHurtCount)
        assertEquals(0, inn.totalWickets)
        assertFalse(inn.isComplete)

        // Two wickets fall (B bowled, C bowled) -> totalWickets == 2, EXCEPT retiredHurtCount == 1 so A can still return!
        inn.balls.add(
            makeBall(
                0, BallType.NORMAL, "B", "Z", batRuns = 0, nonStriker = "C",
                isWicket = true, outPlayer = "B", dismissalInfo = "b Z",
                batsmanId = "p2", nonStrikerId = "p3", bowlerId = "pZ",
                wicketDetail = WicketDetail(dismissedPlayerId = "p2", dismissalType = DismissalType.BOWLED, bowlerId = "pZ", isStrikerEnd = true)
            )
        )
        inn.balls.add(
            makeBall(
                0, BallType.NORMAL, "C", "Z", batRuns = 0, nonStriker = null,
                isWicket = true, outPlayer = "C", dismissalInfo = "b Z",
                batsmanId = "p3", nonStrikerId = null, bowlerId = "pZ",
                wicketDetail = WicketDetail(dismissedPlayerId = "p3", dismissalType = DismissalType.BOWLED, bowlerId = "pZ", isStrikerEnd = true)
            )
        )
        inn.recalculateState()
        assertEquals(2, inn.totalWickets)
        assertEquals(1, inn.retiredHurtCount)
        assertFalse("Innings stays open while a retired-hurt batter has not returned", inn.isComplete)

        // A returns and faces a delivery -> retiredHurtCount drops to 0, innings still only ends on A's wicket or 6 balls
        inn.balls.add(makeBall(4, BallType.NORMAL, "A", "Z", batRuns = 4, nonStriker = null, batsmanId = "p1", nonStrikerId = null, bowlerId = "pZ"))
        inn.recalculateState()
        assertEquals(0, inn.retiredHurtCount)
        assertEquals(2, inn.totalWickets)
        // maxWickets reached and no retired hurt left -> completes!
        assertTrue(inn.isComplete)
    }

    @Test
    fun subsequentSuperOverRules_eligibilityAlternationAndBowlerRotationWorkCorrectly() {
        val teamA = listOf("A1", "A2", "A3", "A4")
        val teamB = listOf("B1", "B2", "B3")

        // Main match 2nd innings batted by Team B -> 1st SO defaults to Team B batting first
        SuperOverHelper.state.superOverNumber = 1
        assertEquals("Team B", SuperOverHelper.getDefaultBattingFirstTeam("Team B", "Team A", "Team B"))

        // After 1st SO where Team B batted first -> 2nd SO alternates to Team A
        SuperOverHelper.state.superOverNumber = 2
        SuperOverHelper.state.previousSuperOverBattingFirst = "Team B"
        assertEquals("Team A", SuperOverHelper.getDefaultBattingFirstTeam("Team B", "Team A", "Team B"))

        // After 2nd SO where Team A batted first -> 3rd SO alternates back to Team B
        SuperOverHelper.state.superOverNumber = 3
        SuperOverHelper.state.previousSuperOverBattingFirst = "Team A"
        assertEquals("Team B", SuperOverHelper.getDefaultBattingFirstTeam("Team B", "Team A", "Team B"))

        // Dismissals in prior SOs block batters from subsequent SOs
        SuperOverHelper.recordSuperOverDismissal("B1")
        SuperOverHelper.recordSuperOverDismissal("B2")
        assertTrue(SuperOverHelper.isBatterDismissedInSuperOver("b1"))
        assertEquals(1, SuperOverHelper.getEligibleBatterCount(teamB))
        assertFalse(SuperOverHelper.canTeamFieldSuperOverBatters(teamB, ruleEveryPlayerBats = false))
        assertTrue(SuperOverHelper.canTeamFieldSuperOverBatters(teamB, ruleEveryPlayerBats = true))

        // Bowler rotation: >= 3 bowlers excludes previous SO's bowler; <= 2 allows repeat
        SuperOverHelper.state.lastBowlerByTeam["TEAM A"] = "A1"
        assertEquals(listOf("A2", "A3", "A4"), SuperOverHelper.getEligibleBowlers("Team A", teamA))
        assertEquals(listOf("A1", "A2"), SuperOverHelper.getEligibleBowlers("Team A", listOf("A1", "A2")))
    }

    @Test
    fun allExtrasAndDismissalTypes_rebuildAccuratelyInSuperOverAndSupport2ndInningsChase() {
        val nameToId = mapOf<String?, String?>(
            "Bat1" to "a1", "Bat2" to "a2", "Bat3" to "a3",
            "Bowl1" to "b1", "Keep1" to "b2", "Field1" to "b3"
        )
        val so1 = Innings("Team A", "Team B", 1, 2)
        // 1) Wide + 1 ran (2 runs, wide penalty=1)
        so1.balls.add(makeBall(2, BallType.WIDE, "Bat1", "Bowl1", batRuns = 0, nonStriker = "Bat2", batsmanId = "a1", nonStrikerId = "a2", bowlerId = "b1"))
        // 2) No-ball + 4 bat runs (total 5 runs, free hit next)
        so1.balls.add(makeBall(5, BallType.NO_BALL, "Bat2", "Bowl1", batRuns = 4, nonStriker = "Bat1", batsmanId = "a2", nonStrikerId = "a1", bowlerId = "b1"))
        // 3) Ball 1 legal: 1 Bye
        so1.balls.add(makeBall(1, BallType.BYE, "Bat2", "Bowl1", batRuns = 0, nonStriker = "Bat1", batsmanId = "a2", nonStrikerId = "a1", bowlerId = "b1"))
        // 4) Ball 2 legal: 2 Leg Byes
        so1.balls.add(makeBall(2, BallType.LEG_BYE, "Bat1", "Bowl1", batRuns = 0, nonStriker = "Bat2", batsmanId = "a1", nonStrikerId = "a2", bowlerId = "b1"))
        // 5) Ball 3 legal: Run Out at non-striker end (Bat2 out, 1 run completed before out)
        so1.balls.add(
            makeBall(
                1, BallType.NORMAL, "Bat1", "Bowl1", batRuns = 1, nonStriker = "Bat2",
                isWicket = true, outPlayer = "Bat2", dismissalInfo = "Run Out (Field1)",
                batsmanId = "a1", nonStrikerId = "a2", bowlerId = "b1",
                wicketDetail = WicketDetail(
                    dismissedPlayerId = "a2",
                    dismissalType = DismissalType.RUN_OUT,
                    bowlerId = "b1",
                    primaryFielderId = "b3",
                    isStrikerEnd = false
                )
            )
        )
        // 6) Ball 4 legal: Bat3 comes in and hits 6
        so1.balls.add(makeBall(6, BallType.NORMAL, "Bat3", "Bowl1", batRuns = 6, nonStriker = "Bat1", batsmanId = "a3", nonStrikerId = "a1", bowlerId = "b1"))
        // 7) Ball 5 legal: Stumped Keep1 b Bowl1
        so1.balls.add(
            makeBall(
                0, BallType.NORMAL, "Bat3", "Bowl1", batRuns = 0, nonStriker = "Bat1",
                isWicket = true, outPlayer = "Bat3", dismissalInfo = "st Keep1 b Bowl1",
                batsmanId = "a3", nonStrikerId = "a1", bowlerId = "b1",
                wicketDetail = WicketDetail(
                    dismissedPlayerId = "a3",
                    dismissalType = DismissalType.STUMPED,
                    bowlerId = "b1",
                    primaryFielderId = "b2",
                    isStrikerEnd = true
                )
            )
        )
        so1.recalculateState()

        // 2 wickets fell with maxWickets = 2 -> innings completes after Ball 5
        assertEquals(17, so1.totalRuns)
        assertEquals(2, so1.totalWickets)
        assertEquals(5, so1.legalBalls)
        assertTrue(so1.isComplete)
        assertEquals(2, so1.wides)
        assertEquals(1, so1.noBalls)
        assertEquals(1, so1.byes)
        assertEquals(2, so1.legByes)

        val rebuilt = SuperOverHelper.rebuildInningsPlayerStats(
            innings = so1,
            nameToIdMap = nameToId,
            isRuleRunsOnWide = true,
            isRuleFreeHit = true,
            openingStriker = "Bat1",
            openingNonStriker = "Bat2",
            openingBowler = "Bowl1",
            teamRosterNames = listOf("Bat1", "Bat2", "Bat3", "Bowl1", "Keep1", "Field1")
        )

        val bat1 = rebuilt.playerStats["a1"]!!
        val bat2 = rebuilt.playerStats["a2"]!!
        val bat3 = rebuilt.playerStats["a3"]!!
        val bowl1 = rebuilt.playerStats["b1"]!!
        val keep1 = rebuilt.playerStats["b2"]!!
        val field1 = rebuilt.playerStats["b3"]!!

        assertEquals(1, bat1.runsScored)
        assertEquals(4, bat2.runsScored)
        assertTrue(bat2.isOut)
        assertEquals(6, bat3.runsScored)
        assertTrue(bat3.isOut)

        // Bowler: 2 (wide) + 5 (NB+4) + 1 (run out run) + 6 (six) = 14 conceded (byes/leg-byes excluded)
        assertEquals(14, bowl1.runsConceded)
        // Stumping counts for bowler + keeper; Run Out does NOT count as bowler wicket
        assertEquals(1, bowl1.wicketsTaken)
        assertEquals(5, bowl1.ballsBowled)
        assertEquals(1, keep1.stumpings)
        assertEquals(1, field1.runOuts)

        // Now verify 2nd SO chase completion when target reached on ball 4
        val so2 = Innings("Team B", "Team A", 1, 2).apply { target = 18 }
        so2.addPenalty(5) // Carried-over penalty from SO1
        so2.balls.add(makeBall(6, BallType.NORMAL, "Keep1", "Bat1", batRuns = 6, nonStriker = "Field1"))
        so2.balls.add(makeBall(6, BallType.NORMAL, "Keep1", "Bat1", batRuns = 6, nonStriker = "Field1"))
        so2.balls.add(makeBall(1, BallType.NORMAL, "Keep1", "Bat1", batRuns = 1, nonStriker = "Field1"))
        so2.recalculateState()
        assertEquals(18, so2.totalRuns)
        assertTrue(so2.isComplete)
        assertEquals(5, so2.penalties)
    }

    @Test
    fun orderedTabs_handlesMultipleSuperOversForScorecardAndOvers() {
        val m = Match("Blue", "Red", 5, 5, 5).apply {
            restoreInnings(Innings("Blue", "Red", 5, 4), Innings("Red", "Blue", 5, 4))
        }
        val so1a = Innings("Red", "Blue", 1, 2)
        val so1b = Innings("Blue", "Red", 1, 2)
        val so2a = Innings("Blue", "Red", 1, 2)
        SuperOverHelper.state.apply {
            superOverNumber = 2
            allSuperOverInningsHistory.addAll(listOf(so1a, so1b))
            soOpeningHistory.add(Triple("R1", "R2", "B1"))
            soOpeningHistory.add(Triple("B1", "B2", "R1"))
            superOver1stInnings = so2a
            so1OpeningStrikerName = "B3"
            so1OpeningNonStrikerName = "B4"
            so1OpeningBowlerName = "R2"
        }

        val entries = SuperOverHelper.getOrderedSuperOverInnings(m)
        assertEquals(3, entries.size)
        assertEquals("Red (SO)", SuperOverHelper.formatSuperOverTabLabel(entries[0]))
        assertEquals("Blue (SO)", SuperOverHelper.formatSuperOverTabLabel(entries[1]))
        assertEquals("Blue (SO2)", SuperOverHelper.formatSuperOverTabLabel(entries[2]))
        assertEquals("B3", entries[2].openingStriker)
    }
}

