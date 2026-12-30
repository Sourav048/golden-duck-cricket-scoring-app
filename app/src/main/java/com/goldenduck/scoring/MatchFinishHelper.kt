package com.goldenduck.scoring

import android.view.View
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import com.google.android.material.button.MaterialButton

object MatchFinishHelper {

    fun showMatchFinishedDialog(
        activity: AppCompatActivity,
        result: String,
        teamAName: String,
        teamBName: String,
        teamANames: List<String?>?,
        teamBNames: List<String?>?,
        secondInningsBattingTeam: String?,
        activeDialog: AlertDialog?,
        onDialogChanged: (AlertDialog?) -> Unit,
        onFinalizeMatch: () -> Unit,
        onTriggerConfetti: () -> Unit,
        onSuperOverPlayersSelected: (striker: String, nonStriker: String?, bowler: String, battingTeam: String) -> Unit
    ) {
        val isSuperOverDecided = result.contains("WON THE SUPER OVER", ignoreCase = true) || result.contains("WON IN SUPER OVER", ignoreCase = true)
        val isTied = !isSuperOverDecided && (result.trim().equals("MATCH TIED", ignoreCase = true) || result.contains("MATCH TIED", ignoreCase = true))
        if (!isTied) {
            onFinalizeMatch()
        }

        val view = activity.layoutInflater.inflate(R.layout.dialog_match_finished, null)
        val tvResult = view.findViewById<TextView>(R.id.tvMatchFinishedResult)
        val btnToast = view.findViewById<MaterialButton>(R.id.btnToastWinner)
        val layoutTieOptions = view.findViewById<LinearLayout>(R.id.layoutTieOptions)
        val btnAcceptTie = view.findViewById<MaterialButton>(R.id.btnAcceptTie)
        val btnContinueSuperOver = view.findViewById<MaterialButton>(R.id.btnContinueSuperOver)

        tvResult.text = result

        val winningTeamFromSO = if (isSuperOverDecided) {
            if (result.contains("[") && result.contains("]")) {
                result.substringAfter("[").substringBefore(" WON THE SUPER OVER").trim()
            } else {
                result.substringBefore(" WON IN SUPER OVER").trim()
            }
        } else null

        val btnText = when {
            result.contains("WON BY") -> {
                val winningTeam = result.substringBefore(" WON BY").trim()
                "TOAST FOR $winningTeam"
            }
            winningTeamFromSO != null -> {
                "TOAST FOR $winningTeamFromSO"
            }
            isTied -> "TOAST FOR BOTH TEAMS"
            else -> "DISMISS"
        }
        btnToast.text = btnText

        if (isTied && !isSuperOverDecided) {
            btnToast.visibility = View.GONE
            layoutTieOptions.visibility = View.VISIBLE
        } else {
            btnToast.visibility = View.VISIBLE
            layoutTieOptions.visibility = View.GONE
        }

        activeDialog?.dismiss()
        val dialog = ThemeManager.createDynamicBuilder(activity)
            .setView(view)
            .setCancelable(false)
            .create()
        onDialogChanged(dialog)

        btnToast.setOnClickListener {
            onFinalizeMatch()
            if (btnText.startsWith("TOAST")) {
                onTriggerConfetti()
            }
            Toast.makeText(activity.applicationContext, "Match Saved Successfully!", Toast.LENGTH_SHORT).show()
            dialog.dismiss()
            onDialogChanged(null)
        }

        btnAcceptTie.setOnClickListener {
            val confirmDialog = ThemeManager.createDynamicBuilder(activity)
                .setTitle(R.string.confirm_tie_title)
                .setMessage(R.string.confirm_tie_message)
                .setCancelable(false)
                .setPositiveButton(R.string.yes) { _, _ ->
                    onFinalizeMatch()
                    layoutTieOptions.visibility = View.GONE
                    btnToast.visibility = View.VISIBLE
                }
                .setNegativeButton(R.string.dismiss, null)
                .create()
            confirmDialog.show()
            ThemeManager.colorizeDialog(confirmDialog)
        }

        btnContinueSuperOver.setOnClickListener {
            dialog.dismiss()
            onDialogChanged(null)

            val mainActivity = activity as? MainActivity
            val ruleEveryPlayerBats = mainActivity?.ruleEveryPlayerBats ?: false

            // Default scheduled batting first team
            val defaultBattingTeam = SuperOverHelper.getDefaultBattingFirstTeam(
                mainMatchSecondInningsBattingTeam = secondInningsBattingTeam,
                teamAName = teamAName,
                teamBName = teamBName
            )
            val isTeamABattingFirst = defaultBattingTeam.equals(teamAName, ignoreCase = true)
            val scheduledBattingRoster = if (isTeamABattingFirst) teamANames else teamBNames
            val scheduledBowlingTeam = if (isTeamABattingFirst) teamBName else teamAName

            // If the team scheduled to bat first cannot field batters -> They lose immediately!
            if (!SuperOverHelper.canTeamFieldSuperOverBatters(scheduledBattingRoster, ruleEveryPlayerBats)) {
                SuperOverHelper.state.superOverWinner = scheduledBowlingTeam
                SuperOverHelper.state.isSuperOverActive = false
                val finalResult = "MATCH TIED[${scheduledBowlingTeam.uppercase()} WON THE SUPER OVER]"

                val curInn = mainActivity?.match?.currentInnings
                val ballStr = if (SuperOverHelper.hasSuperOverData()) {
                    "Ball ${curInn?.legalBalls?.coerceAtLeast(1) ?: 6}"
                } else {
                    curInn?.oversDisplay ?: "0.0"
                }
                curInn?.addCommentary(ballStr, "$defaultBattingTeam has no eligible batters to start the Super Over.", null, "FACT")
                curInn?.addCommentary(ballStr, finalResult, null, "FACT")
                curInn?.addCommentary(ballStr, "MATCH OVER", null, "SETUP_FACT")
                if (mainActivity != null) {
                    SuperOverHelper.syncSuperOverCommentary(mainActivity)
                    mainActivity.viewModel?.updateCommentary(mainActivity.commentary)
                    mainActivity.isFinished = true
                    mainActivity.showMatchFinishedDialog()
                }
                return@setOnClickListener
            }

            showSuperOverBattingTeamDialog(
                activity = activity,
                teamAName = teamAName,
                teamBName = teamBName,
                secondInningsBattingTeam = secondInningsBattingTeam,
                onDismiss = {
                    // Takes back to the Accept Tie / Continue with Super Over dialog
                    showMatchFinishedDialog(
                        activity = activity,
                        result = result,
                        teamAName = teamAName,
                        teamBName = teamBName,
                        teamANames = teamANames,
                        teamBNames = teamBNames,
                        secondInningsBattingTeam = secondInningsBattingTeam,
                        activeDialog = null,
                        onDialogChanged = onDialogChanged,
                        onFinalizeMatch = onFinalizeMatch,
                        onTriggerConfetti = onTriggerConfetti,
                        onSuperOverPlayersSelected = onSuperOverPlayersSelected
                    )
                },
                onProceed = { battingTeam ->
                    val isChosenTeamA = battingTeam.equals(teamAName, ignoreCase = true)
                    val chosenRoster = if (isChosenTeamA) teamANames else teamBNames
                    val chosenOpponent = if (isChosenTeamA) teamBName else teamAName

                    if (!SuperOverHelper.canTeamFieldSuperOverBatters(chosenRoster, ruleEveryPlayerBats)) {
                        SuperOverHelper.state.superOverWinner = chosenOpponent
                        SuperOverHelper.state.isSuperOverActive = false
                        val finalResult = "MATCH TIED[${chosenOpponent.uppercase()} WON THE SUPER OVER]"

                        val curInn = mainActivity?.match?.currentInnings
                        val ballStr = if (SuperOverHelper.hasSuperOverData()) {
                            "Ball ${curInn?.legalBalls?.coerceAtLeast(1) ?: 6}"
                        } else {
                            curInn?.oversDisplay ?: "0.0"
                        }
                        curInn?.addCommentary(ballStr, "$battingTeam has no eligible batters to start the Super Over.", null, "FACT")
                        curInn?.addCommentary(ballStr, finalResult, null, "FACT")
                        curInn?.addCommentary(ballStr, "MATCH OVER", null, "SETUP_FACT")
                        if (mainActivity != null) {
                            SuperOverHelper.syncSuperOverCommentary(mainActivity)
                            mainActivity.viewModel?.updateCommentary(mainActivity.commentary)
                            mainActivity.isFinished = true
                            mainActivity.showMatchFinishedDialog()
                        }
                        return@showSuperOverBattingTeamDialog
                    }

                    promptSuperOverPlayers(
                        activity = activity,
                        battingTeam = battingTeam,
                        teamAName = teamAName,
                        teamBName = teamBName,
                        teamANames = teamANames,
                        teamBNames = teamBNames,
                        ruleEveryPlayerBats = ruleEveryPlayerBats,
                        onComplete = { striker, nonStriker, bowler ->
                            onSuperOverPlayersSelected(striker, nonStriker, bowler, battingTeam)
                        }
                    )
                }
            )
        }

        dialog.show()
        ThemeManager.colorizeDialog(dialog)
    }

    private fun showSuperOverBattingTeamDialog(
        activity: AppCompatActivity,
        teamAName: String,
        teamBName: String,
        secondInningsBattingTeam: String?,
        onDismiss: () -> Unit,
        onProceed: (battingTeam: String) -> Unit
    ) {
        val view = activity.layoutInflater.inflate(R.layout.dialog_super_over_batting_team, null)
        val rbTeam1 = view.findViewById<RadioButton>(R.id.rbTeam1)
        val rbTeam2 = view.findViewById<RadioButton>(R.id.rbTeam2)
        val btnDismiss = view.findViewById<MaterialButton>(R.id.btnDismissSuperOver)
        val btnProceed = view.findViewById<MaterialButton>(R.id.btnProceedSuperOver)

        rbTeam1.text = teamAName
        rbTeam2.text = teamBName

        // Determine default batting team:
        // 1st Super Over: Team that batted second in main match.
        // Subsequent Super Overs: Alternates (e.g. 2nd SO bowls 1st, 3rd SO bats 1st, etc.)
        val defaultBattingTeam = SuperOverHelper.getDefaultBattingFirstTeam(
            mainMatchSecondInningsBattingTeam = secondInningsBattingTeam,
            teamAName = teamAName,
            teamBName = teamBName
        )

        if (defaultBattingTeam.equals(teamBName, ignoreCase = true)) {
            rbTeam2.isChecked = true
        } else {
            rbTeam1.isChecked = true
        }

        val dialog = ThemeManager.createDynamicBuilder(activity)
            .setView(view)
            .setCancelable(false)
            .create()

        btnDismiss.setOnClickListener {
            dialog.dismiss()
            onDismiss()
        }

        btnProceed.setOnClickListener {
            val selectedTeam = if (rbTeam2.isChecked) teamBName else teamAName
            dialog.dismiss()
            onProceed(selectedTeam)
        }

        dialog.show()
        ThemeManager.colorizeDialog(dialog)
    }

    internal fun promptSuperOverPlayers(
        activity: AppCompatActivity,
        battingTeam: String,
        teamAName: String,
        teamBName: String,
        teamANames: List<String?>?,
        teamBNames: List<String?>?,
        ruleEveryPlayerBats: Boolean = false,
        onComplete: (striker: String, nonStriker: String?, bowler: String) -> Unit
    ) {
        val isTeamABatting = battingTeam.equals(teamAName, ignoreCase = true)
        val allBatters = (if (isTeamABatting) teamANames else teamBNames)?.filterNotNull() ?: emptyList()
        // Filter out batters who were dismissed in any previous Super Over
        val batters = allBatters.filter { !SuperOverHelper.isBatterDismissedInSuperOver(it) }
        val bowlers = (if (isTeamABatting) teamBNames else teamANames)?.filterNotNull() ?: emptyList()

        if (batters.isEmpty() || bowlers.isEmpty()) {
            Toast.makeText(activity.applicationContext, "No eligible batters available", Toast.LENGTH_SHORT).show()
            return
        }

        val battersArr = batters.toTypedArray()

        // Step 1: Select Striker
        val strikerDialog = ThemeManager.createDynamicBuilder(activity)
            .setTitle(activity.getString(R.string.select_striker))
            .setItems(battersArr) { _, w ->
                val sName = battersArr[w]

                val remaining = batters.filter { it != sName }.toMutableList()
                if (ruleEveryPlayerBats || remaining.isEmpty()) {
                    remaining.add(0, "None (Play Alone)")
                }
                val remainingArr = remaining.toTypedArray()

                // Step 2: Select Non-Striker
                val nonStrikerDialog = ThemeManager.createDynamicBuilder(activity)
                    .setTitle(activity.getString(R.string.select_non_striker))
                    .setItems(remainingArr) { _, w2 ->
                        val nsName = remainingArr[w2]
                        val nonStriker = if (nsName == "None (Play Alone)") null else nsName

                        val bowlingTeamName = if (isTeamABatting) teamBName else teamAName
                        val eligibleBowlers = SuperOverHelper.getEligibleBowlers(bowlingTeamName, bowlers)
                        val bowlersArr = eligibleBowlers.toTypedArray()

                        // Step 3: Select Bowler
                        val bowlerDialog = ThemeManager.createDynamicBuilder(activity)
                            .setTitle(activity.getString(R.string.select_bowler))
                            .setItems(bowlersArr) { _, w3 ->
                                val bName = bowlersArr[w3]
                                onComplete(sName, nonStriker, bName)
                            }
                            .setCancelable(false)
                            .create()
                        bowlerDialog.show()
                        ThemeManager.colorizeDialog(bowlerDialog)
                    }
                    .setCancelable(false)
                    .create()
                nonStrikerDialog.show()
                ThemeManager.colorizeDialog(nonStrikerDialog)
            }
            .setCancelable(false)
            .create()
        strikerDialog.show()
        ThemeManager.colorizeDialog(strikerDialog)
    }
}
