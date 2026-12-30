package com.goldenduck.scoring

import androidx.appcompat.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.util.Log
import android.util.TypedValue
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.webkit.ValueCallback
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.RelativeLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.addCallback
import androidx.activity.enableEdgeToEdge
import androidx.core.graphics.toColorInt
import androidx.core.view.OnApplyWindowInsetsListener
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.fragment.app.Fragment
import androidx.lifecycle.ViewModelProvider
import androidx.recyclerview.widget.RecyclerView
import androidx.viewpager2.adapter.FragmentStateAdapter
import androidx.viewpager2.widget.ViewPager2
import com.goldenduck.scoring.AppDatabase.Companion.getInstance
import com.goldenduck.scoring.RankingRegistry.applyPrestige
import com.github.jinatonic.confetti.CommonConfetti
import com.google.android.material.button.MaterialButton
import com.google.android.material.color.MaterialColors
import com.google.android.material.tabs.TabLayout
import com.google.android.material.tabs.TabLayoutMediator
import com.google.android.material.tabs.TabLayoutMediator.TabConfigurationStrategy
import com.google.firebase.firestore.ListenerRegistration
import kotlin.math.floor
import java.text.SimpleDateFormat
import java.util.ArrayList
import java.util.Date
import java.util.HashMap
import java.util.LinkedHashSet
import java.util.Locale
import java.util.UUID

class MainActivity : BaseActivity(), ScoringProvider {
    private var scoreText: TextView? = null
    private var oversText: TextView? = null
    private var tvCurrentTeamName: TextView? = null
    private var tvAnalysisLabel: TextView? = null
    private var tvRateValue: TextView? = null
    private var tvRateLabel: TextView? = null
    internal var tvFinalResultBanner: TextView? = null
    private var layoutLiveHeader: View? = null
    private var viewPager: ViewPager2? = null
    private var tabLayout: TabLayout? = null

    override var match: Match? = null
    override var striker: Player? = null
    override var nonStriker: Player? = null
    override var bowler: Player? = null

    private var teamAName: String? = null
    private var teamBName: String? = null
    private var venue: String? = null
    private var ballType: String? = null
    private var overs = 0
    override var isRuleRunsOnWide: Boolean = false
        private set
    override var isRuleFreeHit: Boolean = false
        private set
    override var isRuleRunsOnBye: Boolean = false
        private set
    override var isRuleOverthrow: Boolean = false
        private set
    var ruleEveryPlayerBats = false
        internal set

    override var teamANames: ArrayList<String?>? = null
    override var teamBNames: ArrayList<String?>? = null
    private var teamAPhotos: ArrayList<String?>? = null
    private var teamBPhotos: ArrayList<String?>? = null
    private var teamAIds: ArrayList<String?>? = null
    private var teamBIds: ArrayList<String?>? = null
    internal val playerStatCache: MutableMap<String?, Player> = HashMap()
    override val nameToIdMap: MutableMap<String?, String?> = HashMap()
    override val photoMap: MutableMap<String?, String?> = HashMap()
    override val commentary: MutableList<CommentaryEntry?> = ArrayList()

    private var nextBatsmanIdx = 2
    private var teamABatting = true
    override var isFreeHitActive: Boolean = false
        internal set
    override var isOverCompleteDialogShowing = false
    override var isOverTransitionPending = false
    private var isOverCompleteMaiden = false
    internal var pendingBatsmanReplacementEnd: Boolean? = null
    private var activeBatsmanSelectionDialog: androidx.appcompat.app.AlertDialog? = null
    override val isBatsmanReplacementPending: Boolean
        get() = pendingBatsmanReplacementEnd != null
    private var activeOverSummaryDialog: androidx.appcompat.app.AlertDialog? = null
    private var activeInningsCompleteDialog: androidx.appcompat.app.AlertDialog? = null
    private var activeMatchFinishedDialog: androidx.appcompat.app.AlertDialog? = null

    private var overRuns = 0
    private var overBowlerRuns = 0
    private var overWickets = 0
    override val overBallsList: MutableList<String?> = ArrayList()
    internal var currentBowlerInSpell: String? = null

    private var liveFragment: LiveScoringFragment? = null
    private var scorecardFragment: ScorecardFragment? = null
    private var commentaryFragment: CommentaryFragment? = null
    private var oversFragment: OversFragment? = null
    private var squadFragment: SquadFragment? = null

    private var currentMatchId: String? = null
    private var currentRevision: Long = 0L
    var viewModel: ScoringViewModel? = null
    private var db: AppDatabase? = null
    private var isLiveScoringActive = true
    override var isScorer: Boolean = true
        private set
    override var isFinished: Boolean = false
    override var isAbandoned: Boolean = false
        private set

    private var tvLiveCount: TextView? = null
    private var layoutLiveCount: View? = null
    private var viewerCountListener: ListenerRegistration? = null
    private val viewerPresenceHandler = Handler(Looper.getMainLooper())
    private val viewerPresenceRunnable = object : Runnable {
        override fun run() {
            try {
                val mId = currentMatchId
                val gId = GullySyncManager.getCurrentGullyId(applicationContext)
                val myDeviceId = Settings.Secure.getString(contentResolver, Settings.Secure.ANDROID_ID) ?: "device_me"
                if (!mId.isNullOrEmpty() && !gId.isNullOrEmpty() && !gId.equals("local", ignoreCase = true)) {
                    GullySyncManager.registerViewerPresence(gId, mId, myDeviceId)
                }
                viewerPresenceHandler.postDelayed(this, 15000)
            } catch (e: Exception) {
                Log.e("MainActivity", "Error in viewerPresenceRunnable: ${e.message}")
            }
        }
    }

    private var lastLocalPulseSent: Long = System.currentTimeMillis()
    private val heartbeatHandler = Handler(Looper.getMainLooper())
    private val heartbeatRunnable = object : Runnable {
        override fun run() {
            try {
                if (isScorer && !isFinished && !isAbandoned && !isFinishing && !isDestroyed) {
                    updatePulse()
                    heartbeatHandler.postDelayed(this, 20000) // Pulse every 20s for better reliability
                }
            } catch (e: Exception) {
                Log.e("HEARTBEAT", "Error in heartbeat: ${e.message}")
            }
        }
    }

    private fun updatePulse() {
        val mId = currentMatchId ?: return
        val appContext = applicationContext
        AppDatabase.ioExecutor.execute {
            try {
                val db = AppDatabase.getInstance(appContext)
                val entity = db.matchDao().getMatchById(mId)
                if (entity != null && !entity.isFinished && !entity.isAbandoned) {
                    val now = System.currentTimeMillis()
                    entity.lastScorerPulse = now
                    lastLocalPulseSent = now
                    entity.isLive = true
                    db.matchDao().insertMatch(entity)
                    val gId = GullySyncManager.getCurrentGullyId(appContext)
                    if (gId != null) {
                        // Optimized: Only sync the pulse (heartbeat) to save data/CPU
                        GullySyncManager.syncMatchPulseToCloud(gId, mId, now)
                    }
                }
            } catch (e: Exception) {
                Log.e("HEARTBEAT", "Error updating pulse: ${e.message}")
            }
        }
    }

    override val pshipRuns: Int
        get() = match?.currentInnings?.currentPshipRuns ?: 0

    override val pshipBalls: Int
        get() = match?.currentInnings?.currentPshipBalls ?: 0

    // CELEBRATION COLORS
    private var colorsWicket: IntArray = intArrayOf()
    private var colorsSix: IntArray = intArrayOf()
    private var colorsFour: IntArray = intArrayOf()
    private var colorsMilestone: IntArray = intArrayOf()
    private var colorsMatchWin: IntArray = intArrayOf()

    override fun onResume() {
        super.onResume()
        if (isLiveScoringActive && match != null && !isFinished && !isAbandoned) {
            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            val now = System.currentTimeMillis()
            
            // Resume the batting clock for active players
            striker?.let { if (it.entryTime == 0L && !it.isOut) it.entryTime = now }
            nonStriker?.let { if (it.entryTime == 0L && !it.isOut) it.entryTime = now }

            // PULSE UPDATE (Keep Scorer Control)
            if (isScorer) {
                heartbeatHandler.removeCallbacks(heartbeatRunnable)
                heartbeatHandler.postDelayed(heartbeatRunnable, 1000)
                updatePulse()
            }
        }
        viewerPresenceHandler.removeCallbacks(viewerPresenceRunnable)
        viewerPresenceHandler.post(viewerPresenceRunnable)
        startViewerCountObserver()
        updateUI()
    }

    override fun onPause() {
        super.onPause()
        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        if (isLiveScoringActive && (match != null)) {
            updateNotOutMins(match?.currentInnings, keepActive = false)
        }
        viewerPresenceHandler.removeCallbacks(viewerPresenceRunnable)
        val mId = currentMatchId
        val gId = GullySyncManager.getCurrentGullyId(applicationContext)
        val myDeviceId = Settings.Secure.getString(contentResolver, Settings.Secure.ANDROID_ID) ?: "device_me"
        if (!mId.isNullOrEmpty() && !gId.isNullOrEmpty()) {
            GullySyncManager.unregisterViewerPresence(gId, mId, myDeviceId)
        }
    }

    override fun onDestroy() {
        if (isScorer) {
            heartbeatHandler.removeCallbacks(heartbeatRunnable)
            if (!isFinished && !isAbandoned) {
                val mId = currentMatchId
                val gId = GullySyncManager.getCurrentGullyId(applicationContext)
                if (mId != null && gId != null) {
                    GullySyncManager.syncMatchPulseToCloud(gId, mId, System.currentTimeMillis(), isLive = false)
                }
                saveMatchToDatabase(isFinished = false, isAbandoned = false, isLive = false)
            }
        }
        viewerPresenceHandler.removeCallbacks(viewerPresenceRunnable)
        viewerCountListener?.remove()
        viewerCountListener = null
        activeOverSummaryDialog?.dismiss()
        activeOverSummaryDialog = null
        activeBatsmanSelectionDialog?.dismiss()
        activeBatsmanSelectionDialog = null
        if (isFinishing) {
            SuperOverHelper.reset()
        }
        super.onDestroy()
    }

    private fun showExitConfirmationDialog() {
        showDynamicDialog {
            setTitle(getString(R.string.exit_match_title))
            setMessage(getString(R.string.exit_match_msg))
            setPositiveButton("Exit") { _, _ ->
                val mId = currentMatchId
                val gId = GullySyncManager.getCurrentGullyId(applicationContext)
                if (mId != null && gId != null) {
                    GullySyncManager.syncMatchPulseToCloud(gId, mId, System.currentTimeMillis(), isLive = false)
                }
                updateNotOutMins(match?.currentInnings, keepActive = false)
                saveMatchToDatabase(isFinished = false, isAbandoned = false, isLive = false)
                finish()
            }
            setNegativeButton("Cancel", null)
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        syncToViewModel()
        currentMatchId?.let { outState.putString("matchId", it) }
        outState.putStringArrayList("teamANames", teamANames)
        outState.putStringArrayList("teamBNames", teamBNames)
        outState.putBoolean("isFinished", isFinished)
        outState.putBoolean("isAbandoned", isAbandoned)
        outState.putBoolean("isScorer", isScorer)
        outState.putBoolean("isOverTransitionPending", isOverTransitionPending)
        outState.putBoolean("isOverCompleteDialogShowing", isOverCompleteDialogShowing)
        outState.putBoolean("isOverCompleteMaiden", isOverCompleteMaiden)
        if (pendingBatsmanReplacementEnd != null) {
            outState.putBoolean("hasPendingBatsmanReplacement", true)
            outState.putBoolean("pendingBatsmanReplacementEnd", pendingBatsmanReplacementEnd!!)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (isLiveScoringActive && !isFinished && !isAbandoned) {
                    showExitConfirmationDialog()
                } else if (isFinished) {
                    navigateToCompletedMatches()
                } else {
                    isEnabled = false
                    this@MainActivity.onBackPressedDispatcher.onBackPressed()
                }
            }
        })

        db = getInstance(this)
        viewModel = ViewModelProvider(this)[ScoringViewModel::class.java]

        initConfettiColors()
        bindUI()
        initData(savedInstanceState)
        setupTabs()
    }

    private fun initConfettiColors() {
        colorsWicket = intArrayOf(
            MaterialColors.getColor(this, com.google.android.material.R.attr.colorError, 0),
            MaterialColors.getColor(this, com.google.android.material.R.attr.colorPrimary, 0)
        )
        colorsSix = intArrayOf(
            MaterialColors.getColor(this, com.google.android.material.R.attr.colorPrimary, 0),
            MaterialColors.getColor(this, com.google.android.material.R.attr.colorTertiary, 0)
        )
        colorsFour = intArrayOf(
            MaterialColors.getColor(this, com.google.android.material.R.attr.colorSecondary, 0)
        )
        colorsMilestone = intArrayOf(-0x1, -0x100, -0xbb92)
        colorsMatchWin = intArrayOf(-0xff01, -0xff01, -0xff0001, -0xff0100)
    }

    private fun bindUI() {
        scoreText = findViewById(R.id.scoreText)
        oversText = findViewById(R.id.oversText)
        tvCurrentTeamName = findViewById(R.id.tvCurrentTeamName)
        tvAnalysisLabel = findViewById(R.id.tvAnalysisLabel)
        tvRateValue = findViewById(R.id.tvRateValue)
        tvRateLabel = findViewById(R.id.tvRateLabel)
        tvLiveCount = findViewById(R.id.tvLiveCount)
        layoutLiveCount = findViewById(R.id.layoutLiveCount)
        tvFinalResultBanner = findViewById(R.id.tvFinalResultBanner)
        layoutLiveHeader = findViewById(R.id.layoutLiveHeader)
        viewPager = findViewById(R.id.viewPagerScoring)
        tabLayout = findViewById(R.id.tabLayoutScoring)
    }

    private fun startViewerCountObserver() {
        val mId = currentMatchId
        val gId = GullySyncManager.getCurrentGullyId(applicationContext)
        viewerCountListener?.remove()
        viewerCountListener = null

        if (mId.isNullOrEmpty() || gId.isNullOrEmpty() || gId.equals("local", ignoreCase = true)) {
            layoutLiveCount?.visibility = View.GONE
            return
        }

        viewerCountListener = GullySyncManager.observeViewerCount(gId, mId) { count ->
            runOnUiThread {
                if (count > 1) {
                    tvLiveCount?.text = "Live Count: $count"
                    layoutLiveCount?.visibility = View.VISIBLE
                } else {
                    layoutLiveCount?.visibility = View.GONE
                }
            }
        }
    }

    private fun syncToViewModel() {
        viewModel?.let { vm ->
            vm.match.value = match
            vm.striker.value = striker
            vm.nonStriker.value = nonStriker
            vm.bowler.value = bowler
            vm.commentary.value = commentary
            vm.overBalls.value = overBallsList
            vm.nextBatsmanIdx = nextBatsmanIdx
            vm.teamABatting = teamABatting
            vm.isFreeHitActive = isFreeHitActive
            vm.currentBowlerInSpell = currentBowlerInSpell
            vm.overRuns = overRuns
            vm.overBowlerRuns = overBowlerRuns
            vm.overWickets = overWickets
            vm.playerStatCache = playerStatCache

            vm.teamANames = teamANames
            vm.teamBNames = teamBNames
            vm.nameToIdMap = nameToIdMap
            vm.photoMap = photoMap
            vm.isFinished = isFinished
            vm.isAbandoned = isAbandoned
            vm.isScorer = isScorer
            vm.isOverTransitionPending = isOverTransitionPending
            vm.isOverCompleteDialogShowing = isOverCompleteDialogShowing
            vm.isOverCompleteMaiden = isOverCompleteMaiden
            vm.pendingBatsmanReplacementEnd = pendingBatsmanReplacementEnd
        }
    }

    private fun initData(savedInstanceState: Bundle?) {
        // 1. Try restoring from ViewModel (handles config changes like theme/rotation)
        if (savedInstanceState != null && viewModel?.match?.value != null) {
            viewModel?.let { vm ->
                this.match = vm.match.value
                this.striker = vm.striker.value
                this.nonStriker = vm.nonStriker.value
                this.bowler = vm.bowler.value
                
                this.commentary.clear()
                this.commentary.addAll(vm.commentary.value ?: ArrayList())
                
                this.overBallsList.clear()
                this.overBallsList.addAll(vm.overBalls.value ?: ArrayList())
                
                this.nextBatsmanIdx = vm.nextBatsmanIdx
                this.teamABatting = vm.teamABatting
                this.isFreeHitActive = vm.isFreeHitActive
                this.currentBowlerInSpell = vm.currentBowlerInSpell
                this.overRuns = vm.overRuns
                this.overBowlerRuns = vm.overBowlerRuns
                this.overWickets = vm.overWickets
                this.isOverTransitionPending = vm.isOverTransitionPending
                this.isOverCompleteDialogShowing = vm.isOverCompleteDialogShowing
                this.isOverCompleteMaiden = vm.isOverCompleteMaiden
                this.pendingBatsmanReplacementEnd = vm.pendingBatsmanReplacementEnd
                
                this.playerStatCache.clear()
                this.playerStatCache.putAll(vm.playerStatCache)
                
                this.teamANames = vm.teamANames
                this.teamBNames = vm.teamBNames
                this.nameToIdMap.clear()
                this.nameToIdMap.putAll(vm.nameToIdMap)
                this.photoMap.clear()
                this.photoMap.putAll(vm.photoMap)
                this.isFinished = vm.isFinished
                this.isAbandoned = vm.isAbandoned
                this.isScorer = vm.isScorer

                // Finalize restoration
                this.currentMatchId = savedInstanceState.getString("matchId")
                this.teamAName = match?.teamA
                this.teamBName = match?.teamB
                this.overs = match?.totalOvers ?: 0
                this.isRuleRunsOnWide = match?.ruleRunsOnWide ?: true
                this.isRuleFreeHit = match?.ruleFreeHit ?: true
                this.isRuleRunsOnBye = match?.ruleRunsOnBye ?: true
                this.isRuleOverthrow = match?.ruleOverthrow ?: true
                this.ruleEveryPlayerBats = match?.ruleEveryPlayerBats ?: true

                updateUI()

                if (pendingBatsmanReplacementEnd != null && match?.currentInnings?.isComplete == false) {
                    showBatsmanSelectionDialog(pendingBatsmanReplacementEnd!!)
                } else {
                    resumePendingOverTransitionIfNeeded()
                }
                return
            }
        }

        // 2. Try restoring from saved state (handles theme/rotation if VM was cleared)
        this.isOverTransitionPending = savedInstanceState?.getBoolean("isOverTransitionPending", false) ?: false
        this.isOverCompleteDialogShowing = savedInstanceState?.getBoolean("isOverCompleteDialogShowing", false) ?: false
        this.isOverCompleteMaiden = savedInstanceState?.getBoolean("isOverCompleteMaiden", false) ?: false
        if (savedInstanceState?.getBoolean("hasPendingBatsmanReplacement", false) == true) {
            this.pendingBatsmanReplacementEnd = savedInstanceState.getBoolean("pendingBatsmanReplacementEnd")
        }
        val intent = intent ?: return
        isScorer = !intent.getBooleanExtra("isViewOnly", false)
        currentMatchId = intent.getStringExtra("matchId")
        if (currentMatchId != null) {
            resumeMatch(currentMatchId)
            return
        }

        val draftId = intent.getStringExtra("draftId")
        if (draftId != null) {
            loadFromDraft(draftId, intent)
            return
        }

        // Direct intent handling (fallback)
        venue = intent.getStringExtra("venue")
        teamAName = intent.getStringExtra("teamA") ?: "Team A"
        teamBName = intent.getStringExtra("teamB") ?: "Team B"
        ballType = intent.getStringExtra("ballType")
        overs = intent.getIntExtra("overs", 10)
        isRuleRunsOnWide = intent.getBooleanExtra("ruleRunsOnWide", true)
        isRuleFreeHit = intent.getBooleanExtra("ruleFreeHit", true)
        isRuleRunsOnBye = intent.getBooleanExtra("ruleRunsOnBye", true)
        isRuleOverthrow = intent.getBooleanExtra("ruleOverthrow", true)
        ruleEveryPlayerBats = intent.getBooleanExtra("ruleEveryPlayerBats", true)

        teamANames = intent.getStringArrayListExtra("teamANames")
        teamBNames = intent.getStringArrayListExtra("teamBNames")
        teamAPhotos = intent.getStringArrayListExtra("teamAPhotos")
        teamBPhotos = intent.getStringArrayListExtra("teamBPhotos")
        teamAIds = intent.getStringArrayListExtra("teamAIds")
        teamBIds = intent.getStringArrayListExtra("teamBIds")

        completeInitialization(intent)
    }

    private fun loadFromDraft(draftId: String, intent: Intent) {
        AppDatabase.ioExecutor.execute {
            val draft = db?.draftDao()?.getDraftById(draftId)
            runOnUiThread {
                if (draft == null) {
                    finish()
                    return@runOnUiThread
                }
                teamAName = draft.teamAName
                teamBName = draft.teamBName
                venue = draft.venue
                overs = draft.overs
                ballType = draft.ballType
                isRuleRunsOnWide = draft.ruleRunsOnWide
                isRuleFreeHit = draft.ruleFreeHit
                isRuleRunsOnBye = draft.ruleRunsOnBye
                isRuleOverthrow = draft.ruleOverthrow
                ruleEveryPlayerBats = draft.ruleEveryPlayerBats

                teamANames = draft.teamANames?.let { names -> ArrayList(names.map { it?.trim() }) }
                teamBNames = draft.teamBNames?.let { names -> ArrayList(names.map { it?.trim() }) }
                teamAPhotos = draft.teamAPhotos?.let { ArrayList(it) }
                teamBPhotos = draft.teamBPhotos?.let { ArrayList(it) }
                teamAIds = draft.teamAIds?.let { ArrayList(it) }
                teamBIds = draft.teamBIds?.let { ArrayList(it) }

                // Delete draft after successfully loading - convert to active match
                AppDatabase.ioExecutor.execute {
                    val gId = GullySyncManager.getCurrentGullyId(applicationContext)
                    if (gId != null && gId != "local") {
                        GullySyncManager.deleteDraftFromCloud(gId, draftId)
                    }
                    db?.draftDao()?.deleteDraft(draft)
                }

                completeInitialization(intent)
            }
        }
    }

    private fun completeInitialization(intent: Intent) {
        SuperOverHelper.reset()
        // Ensure names are not null and trimmed
        val currentA = ArrayList(teamANames?.mapNotNull { it?.trim() } ?: emptyList())
        val currentB = ArrayList(teamBNames?.mapNotNull { it?.trim() } ?: emptyList())
        teamANames = currentA
        teamBNames = currentB

        // Build mappings
        teamAIds?.let { ids ->
            for (i in currentA.indices) {
                val name = currentA[i]
                if (name != null && i < ids.size) nameToIdMap[name] = ids[i]
            }
        }
        teamAPhotos?.let { photos ->
            for (i in currentA.indices) {
                val name = currentA[i]
                if (name != null && i < photos.size) photoMap[name] = photos[i]
            }
        }
        teamBIds?.let { ids ->
            for (i in currentB.indices) {
                val name = currentB[i]
                if (name != null && i < ids.size) nameToIdMap[name] = ids[i]
            }
        }
        teamBPhotos?.let { photos ->
            for (i in currentB.indices) {
                val name = currentB[i]
                if (name != null && i < photos.size) photoMap[name] = photos[i]
            }
        }

        val aSize = currentA.size.coerceAtLeast(1)
        val bSize = currentB.size.coerceAtLeast(1)

        match = Match(teamAName, teamBName, overs, aSize, bSize).apply {
            this.venue = this@MainActivity.venue
            this.ballType = this@MainActivity.ballType
            ruleRunsOnWide = isRuleRunsOnWide
            ruleFreeHit = isRuleFreeHit
            ruleRunsOnBye = isRuleRunsOnBye
            ruleOverthrow = isRuleOverthrow
            ruleEveryPlayerBats = this@MainActivity.ruleEveryPlayerBats
        }
        
        viewModel?.match?.value = match

        val tossWinner = intent.getStringExtra("tossWinner")
        val tossDecision = intent.getStringExtra("tossDecision")
        match?.tossWinner = tossWinner
        match?.tossDecision = tossDecision

        teamABatting = if (tossWinner == teamAName) {
            tossDecision == "Bat"
        } else {
            tossDecision == "Field"
        }

        if (teamABatting) {
            match?.startFirstInnings(teamAName ?: "Red Team", teamBName)
        } else {
            match?.startFirstInnings(teamBName ?: "Blue Team", teamAName)
        }
        
        // Ensure timings are captured immediately
        val startTime = System.currentTimeMillis()
        match?.firstInningsStartTime = startTime

        val strikerName = intent.getStringExtra("strikerName")
        val nonStrikerName = intent.getStringExtra("nonStrikerName")
        val bowlerName = intent.getStringExtra("bowlerName")

        strikerName?.let { striker = getPlayerFromCache(it) }
        nonStrikerName?.let { nonStriker = getPlayerFromCache(it) }
        bowlerName?.let { bowler = getPlayerFromCache(it) }

        if (striker == null || bowler == null) {
            initPlayers()
        } else {
            // Hard fix: Ensure initial players have entry time set
            val now = System.currentTimeMillis()
            striker?.let { if (it.entryTime == 0L) it.entryTime = now }
            nonStriker?.let { if (it.entryTime == 0L) it.entryTime = now }
        }

        val now = System.currentTimeMillis()
        val sdfTime = SimpleDateFormat("HH:mm", Locale.getDefault())
        val sdfDate = SimpleDateFormat("dd MMM yyyy", Locale.getDefault())
        val dateStr = sdfDate.format(Date(now)).uppercase()
        val timeStr = sdfTime.format(Date(now))
        
        val startMsg = "Match Started at $timeStr on $dateStr"
        match?.currentInnings?.addCommentary("0.0", startMsg, null, "SETUP_FACT")
        
        val venueDisplay = if (venue.isNullOrEmpty()) "Not Specified" else venue
        match?.currentInnings?.addCommentary("0.0", "Match Venue: $venueDisplay", null, "SETUP_FACT")
        
        match?.currentInnings?.addCommentary("0.0", "Here is the squad:", null, "SETUP_FACT")
        val teamAStr = "${match?.teamA}: ${currentA.asSequence().filterNotNull().joinToString(", ")}"
        val teamBStr = "${match?.teamB}: ${currentB.asSequence().filterNotNull().joinToString(", ")}"
        match?.currentInnings?.addCommentary("0.0", teamAStr, null, "SETUP_FACT")
        match?.currentInnings?.addCommentary("0.0", teamBStr, null, "SETUP_FACT")

        val tossMsg = "Toss: ${match?.tossWinner} won the toss and opted to ${match?.tossDecision}"
        match?.currentInnings?.addCommentary("0.0", tossMsg, null, "SETUP_FACT")
        
        match?.currentInnings?.addCommentary("0.0", "FIRST INNINGS", null, "SETUP_FACT")
        
        val introMsg = if (nonStriker != null) {
            "${striker?.name} and ${nonStriker?.name} are at the crease. ${striker?.name} is on strike. ${bowler?.name} will open the attack"
        } else {
            "${striker?.name} is at the crease and will be on strike. ${bowler?.name} will open the attack"
        }
        match?.currentInnings?.addCommentary("0.0", introMsg, null, "SETUP_FACT")
        currentBowlerInSpell = bowler?.name

        // Copy everything to activity's local commentary list
        match?.currentInnings?.commentary?.let { 
            commentary.clear()
            commentary.addAll(it) 
        }
        if (isScorer) {
            saveMatchToDatabase(isFinished = false, isAbandoned = false, isLive = true)
        }
        updateUI()
    }

    private fun syncUnifiedCommentary() {
        val m = match ?: return
        val hasSuperOver = SuperOverHelper.state.isSuperOverActive ||
            SuperOverHelper.state.superOverWinner != null ||
            SuperOverHelper.state.superOver1stInnings != null ||
            SuperOverHelper.state.superOver2ndInnings != null ||
            SuperOverHelper.state.allSuperOverInningsHistory.isNotEmpty()
        if (hasSuperOver) {
            SuperOverHelper.syncSuperOverCommentary(this)
            recalculateMatchState()
            return
        }
        commentary.clear()
        
        // Add 2nd innings first (most recent)
        m.secondInnings?.let { commentary.addAll(it.commentary.filterNotNull()) }
        
        // Add 1st innings
        m.firstInnings?.let { commentary.addAll(it.commentary.filterNotNull()) }
        
        recalculateMatchState()
    }

    private fun resumeMatch(matchId: String?) {
        AppDatabase.ioExecutor.execute {
            val dbInstance = db ?: getInstance(this@MainActivity)
            val me = dbInstance.matchDao().getMatchById(matchId)
            if (me == null) {
                runOnUiThread {
                    Toast.makeText(this, "Match not found", Toast.LENGTH_SHORT).show()
                    finish()
                }
                return@execute
            }

            val m = me.toMatch()
            val stats = dbInstance.statsDao().getStatsByMatch(matchId) ?: emptyList()

            runOnUiThread {
                SuperOverHelper.reset()
                this.match = m
                this.teamAName = m.teamA
                this.teamBName = m.teamB
                this.overs = m.totalOvers
                this.isRuleRunsOnWide = m.ruleRunsOnWide
                this.isRuleFreeHit = m.ruleFreeHit
                this.isRuleRunsOnBye = m.ruleRunsOnBye
                this.isRuleOverthrow = m.ruleOverthrow
                this.ruleEveryPlayerBats = m.ruleEveryPlayerBats
                this.isFinished = me.isFinished
                this.isAbandoned = me.isAbandoned
                this.ballType = m.ballType
                this.currentRevision = me.revision

                teamANames = ArrayList(me.teamANames?.mapNotNull { it?.trim() } ?: emptyList())
                teamBNames = ArrayList(me.teamBNames?.mapNotNull { it?.trim() } ?: emptyList())
                photoMap.putAll(me.photoMap?.filterKeys { it != null }?.mapNotNull { entry -> entry.key?.trim() to entry.value }?.toMap() ?: emptyMap())
                nameToIdMap.putAll(me.nameToIdMap?.filterKeys { it != null }?.mapNotNull { entry -> entry.key?.trim() to entry.value }?.toMap() ?: emptyMap())

                this.playerStatCache.clear()
                for (s in stats) {
                    if (s == null) continue
                    val p = s.toPlayer()

                    // Restore entry time from database to keep the clock running correctly
                    if (p.name?.trim() == me.currentStrikerName?.trim()) {
                        p.entryTime = me.strikerEntryTime
                    } else if (p.name?.trim() == me.currentNonStrikerName?.trim()) {
                        p.entryTime = me.nonStrikerEntryTime
                    } else {
                        p.entryTime = 0
                    }
                    // Safety check for dismissal info restoration
                    if (p.isOut && (p.dismissalInfo == "not out" || p.dismissalInfo.isNullOrEmpty())) {
                        p.dismissalInfo = "out"
                    }

                    p.name?.trim()?.let { playerStatCache[it] = p }
                }

                val soSnap = m.superOverSnapshot
                if (soSnap != null) {
                    SuperOverHelper.restoreFromSnapshot(
                        snapshot = soSnap,
                        mainPlayerStats = playerStatCache,
                        teamANames = teamANames,
                        teamBNames = teamBNames,
                        nameToIdMap = nameToIdMap,
                        isRuleRunsOnWide = m.ruleRunsOnWide,
                        isRuleFreeHit = m.ruleFreeHit
                    )
                }

                val firstTeam = m.firstInnings?.battingTeam ?: m.teamA
                teamABatting = (firstTeam == m.teamA)
                m.secondInnings?.let { teamABatting = (it.battingTeam == m.teamA) }
                if (SuperOverHelper.state.isSuperOverActive) {
                    teamABatting = SuperOverHelper.state.battingTeam.equals(m.teamA, ignoreCase = true)
                }

                val current = m.currentInnings

                if (!me.commentaryJson.isNullOrEmpty()) {
                    commentary.clear()
                    commentary.addAll(me.commentaryJson?.filterNotNull() ?: emptyList())
                    recalculateMatchState()
                } else {
                    syncUnifiedCommentary()
                }

                // Restore active state
                this.nextBatsmanIdx = me.nextBatsmanIdx
                this.isFreeHitActive = me.isFreeHitActive
                this.currentBowlerInSpell = me.currentBowlerInSpell

                if (SuperOverHelper.state.isSuperOverActive && soSnap != null) {
                    striker = (SuperOverHelper.state.superOverStriker
                        ?: (soSnap.strikerName ?: me.currentStrikerName)?.let { SuperOverHelper.getOrCreateSuperOverPlayer(this, it) })?.also {
                        if (soSnap.strikerEntryTime > 0L) it.entryTime = soSnap.strikerEntryTime
                    }
                    val nsCandidateName = SuperOverHelper.state.superOverNonStriker?.name
                        ?: soSnap.nonStrikerName ?: me.currentNonStrikerName
                    nonStriker = if (!nsCandidateName.isNullOrBlank() && !nsCandidateName.equals(striker?.name, ignoreCase = true)) {
                        (SuperOverHelper.state.superOverNonStriker
                            ?: SuperOverHelper.getOrCreateSuperOverPlayer(this, nsCandidateName)).also {
                            if (soSnap.nonStrikerEntryTime > 0L) it.entryTime = soSnap.nonStrikerEntryTime
                        }
                    } else null
                    bowler = SuperOverHelper.state.superOverBowler
                        ?: (soSnap.bowlerName ?: me.currentBowlerName)?.let { SuperOverHelper.getOrCreateSuperOverPlayer(this, it) }
                    SuperOverHelper.syncActivePlayersFromActivity(this)
                } else if (me.currentStrikerName != null) {
                    striker = getPlayerFromCache(me.currentStrikerName)
                    nonStriker = if (me.currentNonStrikerName != null && me.currentNonStrikerName != me.currentStrikerName) {
                        getPlayerFromCache(me.currentNonStrikerName)
                    } else null
                    bowler = if (me.currentBowlerName != null) getPlayerFromCache(me.currentBowlerName) else null
                } else if (current != null && current.balls.isNotEmpty()) {
                    val last = current.balls[current.balls.size - 1]
                    striker = getPlayerFromCache(last.batsmanName)
                    bowler = getPlayerFromCache(last.bowlerName)
                    nonStriker = if (last.nonStrikerName != null && last.nonStrikerName != last.batsmanName) {
                        getPlayerFromCache(last.nonStrikerName)
                    } else null
                }

                // FIX: Only auto-init if we are in 1st innings.
                // 2nd innings should wait for manual trigger if currentStriker is null.
                if (!SuperOverHelper.state.isSuperOverActive && striker == null && m.secondInnings == null) {
                    initPlayers()
                } else {
                    // Update entry times to 'now' to resume the clock correctly for ACTIVE players only
                    val now = System.currentTimeMillis()
                    if (current != null && !current.isComplete) {
                        striker?.entryTime = now
                        nonStriker?.entryTime = now
                    }
                }

                reconstructCurrentOverState()
                if (SuperOverHelper.state.isSuperOverActive) {
                    SuperOverHelper.state.currentOverEvents.clear()
                    SuperOverHelper.state.currentOverEvents.addAll(overBallsList.filterNotNull())
                }
                recalculateMatchState()
                if (isScorer) {
                    saveMatchToDatabase(isFinished = this.isFinished, isAbandoned = this.isAbandoned, isLive = !this.isFinished && !this.isAbandoned)
                }
                updateUI()

                // If resumed right after a tied Super Over before starting the next Super Over, prompt tie/next SO dialog
                if (isScorer && !this.isFinished && !this.isAbandoned &&
                    !SuperOverHelper.state.isSuperOverActive &&
                    SuperOverHelper.state.allSuperOverInningsHistory.isNotEmpty() &&
                    SuperOverHelper.state.superOverWinner == null &&
                    m.secondInnings?.isComplete == true
                ) {
                    showMatchFinishedDialog()
                }
            }
        }
    }

    internal fun reconstructCurrentOverState(showLastCompletedIfBoundary: Boolean = false) {
        val innings = match?.currentInnings ?: return
        overBallsList.clear()
        overRuns = 0
        overWickets = 0
        overBowlerRuns = 0

        val isSuperOver = SuperOverHelper.state.isSuperOverActive
        val totalLegalBalls = innings.legalBalls
        val legalBallsInOver = totalLegalBalls % 6

        // In Super Over (1-over innings), never skip past the 6th ball on boundary.
        val legalBallsToSkip = if (isSuperOver) {
            0
        } else if (legalBallsInOver == 0 && showLastCompletedIfBoundary) {
            (totalLegalBalls - 6).coerceAtLeast(0)
        } else {
            totalLegalBalls - legalBallsInOver
        }

        val maxLegalInOver = if (isSuperOver || !(legalBallsInOver == 0 && showLastCompletedIfBoundary)) Int.MAX_VALUE else 6

        var legalBallsFound = 0
        var skipCount = 0
        val currentOverBalls = mutableListOf<Ball>()

        for (b in innings.balls) {
            val isLegal = (b.type == BallType.NORMAL || b.type == BallType.BYE || b.type == BallType.LEG_BYE)
            
            if (skipCount < legalBallsToSkip) {
                if (isLegal) skipCount++
                continue
            }

            // Now we are in the balls for the current/target over
            currentOverBalls.add(b)
            if (isLegal) {
                legalBallsFound++
                if (legalBallsFound == maxLegalInOver) {
                    break
                }
            }
        }

        // Calculate stats and display strings for the reconstructed over
        currentOverBalls.forEach { b ->
            overRuns += b.runs
            val bowlerRunsForBall = when (b.type) {
                BallType.NORMAL, BallType.WIDE -> b.runs
                BallType.NO_BALL -> {
                    val nbPenalty = if (isRuleRunsOnWide) 1 else 0
                    b.batRuns + nbPenalty
                }
                else -> 0
            }
            overBowlerRuns += bowlerRunsForBall
            if (b.isWicket) overWickets++
            
            val widePenalty = if (isRuleRunsOnWide) 1 else 0
            val nbPenalty = if (isRuleRunsOnWide) 1 else 0
            val event = when {
                b.dismissalInfo?.trim().equals("retired hurt", ignoreCase = true) ||
                    b.wicketDetail?.dismissalType == DismissalType.RETIRED_HURT -> "RH"
                b.dismissalInfo?.trim().equals("retired out", ignoreCase = true) ||
                    b.wicketDetail?.dismissalType == DismissalType.RETIRED_OUT -> "RO"
                b.isWicket -> {
                    val runsRan = when (b.type) {
                        BallType.WIDE -> b.runs - widePenalty
                        BallType.NO_BALL -> b.runs - nbPenalty
                        else -> b.runs
                    }
                    if (runsRan <= 0) "W" else "${runsRan}W"
                }
                b.type == BallType.BYE -> if (b.runs == 0) "." else "${b.runs}B"
                b.type == BallType.LEG_BYE -> if (b.runs == 0) "." else "${b.runs}LB"
                b.type == BallType.WIDE -> {
                    val runsRan = b.runs - widePenalty
                    if (runsRan <= 0) "WD" else "${runsRan}WD"
                }
                b.type == BallType.NO_BALL -> {
                    val runsRan = b.runs - nbPenalty
                    if (runsRan <= 0) "NB" else "${runsRan}NB"
                }
                b.type == BallType.PENALTY && b.runs > 0 -> "P${b.runs}"
                b.type == BallType.PENALTY -> null
                else -> b.runs.toString()
            }
            if (event != null) {
                overBallsList.add(event)
            }
        }
        val distinctBowlers = currentOverBalls.mapNotNull { it.bowlerName?.trim() }.filter { it.isNotEmpty() }.distinct()
        match?.isSharedOver = distinctBowlers.size > 1
    }

    private fun setupTabs() {
        val adapter = object : FragmentStateAdapter(this) {
            override fun createFragment(position: Int): Fragment {
                return when (position) {
                    0 -> MatchInfoFragment()
                    1 -> LiveScoringFragment().also { liveFragment = it }
                    2 -> ScorecardFragment().also { scorecardFragment = it }
                    3 -> CommentaryFragment().also { commentaryFragment = it }
                    4 -> OversFragment().also { oversFragment = it }
                    else -> SquadFragment().also { squadFragment = it }
                }
            }
            override fun getItemCount(): Int = 6
        }

        viewPager?.adapter = adapter
        val tabs = tabLayout ?: return
        val pager = viewPager ?: return
        
        TabLayoutMediator(tabs, pager) { tab, position ->
            tab.text = when (position) {
                0 -> "Info"
                1 -> "Live"
                2 -> "Scorecard"
                3 -> "Commentary"
                4 -> "Overs"
                else -> "Squad"
            }
        }.attach()
        
        // Make "Live" (index 1) the default tab
        viewPager?.setCurrentItem(1, false)
    }

    override fun getPlayerFromCache(name: String?): Player? {
        if (name == null || name.trim().equals("None", ignoreCase = true)) return null
        val trimmedName = name.trim()
        val currentGId = GullySyncManager.getCurrentGullyId(applicationContext) ?: "local"
        if (!playerStatCache.containsKey(trimmedName)) {
            val p = Player(trimmedName)
            p.id = nameToIdMap[trimmedName] ?: "local_${java.util.UUID.randomUUID()}"
            nameToIdMap[trimmedName] = p.id!!
            p.gullyId = currentGId
            playerStatCache[trimmedName] = p
        }
        val cachedP = playerStatCache[trimmedName]
        if (cachedP != null && (cachedP.gullyId == "local" || cachedP.gullyId.isEmpty()) && currentGId != "local") {
            cachedP.gullyId = currentGId
        }
        return cachedP
    }

    internal fun getPlayerById(id: String?): Player? {
        if (id == null) return null
        if (striker?.id == id) return striker
        if (nonStriker?.id == id) return nonStriker
        if (bowler?.id == id) return bowler
        if (SuperOverHelper.state.isSuperOverActive) {
            SuperOverHelper.state.superOverPlayerStats.values.find { it.id == id }?.let { return it }
        }
        val existing = playerStatCache.values.find { it.id == id }
        if (existing != null) return existing
        
        val nameEntry = nameToIdMap.entries.find { it.value == id }
        if (nameEntry != null) {
            return getPlayerFromCache(nameEntry.key)
        }
        return null
    }

    private fun getActiveBattingNames(): ArrayList<String?>? {
        return if (SuperOverHelper.state.isSuperOverActive) {
            val isTeamABatting = SuperOverHelper.state.battingTeam.equals(match?.teamA, ignoreCase = true)
            if (isTeamABatting) teamANames else teamBNames
        } else {
            if (teamABatting) teamANames else teamBNames
        }
    }

    private fun getActiveBowlingNames(): ArrayList<String?>? {
        return if (SuperOverHelper.state.isSuperOverActive) {
            val isTeamABowling = SuperOverHelper.state.bowlingTeam.equals(match?.teamA, ignoreCase = true)
            if (isTeamABowling) teamANames else teamBNames
        } else {
            if (teamABatting) teamBNames else teamANames
        }
    }

    private fun isInMiddleOfOver(innings: Innings): Boolean {
        if (innings.balls.isEmpty()) return false
        val legalInOver = innings.legalBalls % 6
        if (legalInOver > 0) return true
        val lastBall = innings.balls.last()
        val isLastBallLegal = (lastBall.type == BallType.NORMAL || lastBall.type == BallType.BYE || lastBall.type == BallType.LEG_BYE)
        return !isLastBallLegal
    }

    private fun initPlayers() {
        val battingList = if (teamABatting) teamANames else teamBNames
        val bowlingList = if (teamABatting) teamBNames else teamANames
        striker = getPlayerFromCache(getSafe(battingList, 0, "Player 1"))
        val nsName = getSafe(battingList, 1, null)
        nonStriker = if (nsName != null) getPlayerFromCache(nsName) else null
        bowler = getPlayerFromCache(getSafe(bowlingList, 0, "Bowler 1"))
        nextBatsmanIdx = 2

        val startTime = System.currentTimeMillis()
        striker?.let { if (it.entryTime == 0L) it.entryTime = startTime }
        nonStriker?.let { if (it.entryTime == 0L) it.entryTime = startTime }
    }

    private fun getSafe(list: List<String?>?, index: Int, default: String?): String? {
        if (list == null || index < 0 || index >= list.size) return default
        return list[index] ?: default
    }

    override fun playBall(runs: Int, type: BallType?, isWicket: Boolean) {
        val batRuns = if (type == null || type == BallType.NORMAL) runs else 0
        val isBoundary = (type == null || type == BallType.NORMAL) && (runs == 4 || runs == 6)
        playBallWithPlayer(runs, type ?: BallType.NORMAL, isWicket, null, null, batRuns, isBoundary = isBoundary, overthrowRuns = 0)
    }

    private fun playBallWithPlayer(
        runs: Int,
        type: BallType,
        isWicket: Boolean,
        facingBatsman: Player?,
        fielder: String?,
        manualBatRuns: Int,
        outPlayer: Player? = null,
        isStrikerReplacingOverride: Boolean? = null,
        wicketDetail: WicketDetail? = null,
        byeRuns: Int = 0,
        legByeRuns: Int = 0,
        isBoundary: Boolean = false,
        overthrowRuns: Int = 0
    ) {
        if (isOverCompleteDialogShowing || isOverTransitionPending) return
        if (pendingBatsmanReplacementEnd != null) return
        val innings = match?.currentInnings
        if (innings == null || innings.isComplete) return

        val batsmanForRecord = facingBatsman ?: striker
        if (batsmanForRecord == null || bowler == null) return
        if (!isWicket) {
            if (batsmanForRecord.isOut) {
                Toast.makeText(this, "Cannot bowl to an out batter. Please select a replacement batter.", Toast.LENGTH_SHORT).show()
                return
            }
            if (striker?.isOut == true || (nonStriker != null && nonStriker!!.isOut)) {
                return
            }
        }

        // Identify the "other" batsman at the crease relative to the one who faced the ball.
        // This is necessary because if a swap happened immediately (on odd runs),
        // the activity's 'nonStriker' might now be the person who faced the ball.
        val currentNonStrikerForRecord = if (batsmanForRecord == striker) nonStriker else striker

        val actualOut = outPlayer ?: batsmanForRecord

        // Check for new bowler attack message BEFORE recording the ball
        bowler?.let { b ->
            if (b.name != currentBowlerInSpell) {
                val isMidOverReplacement = currentBowlerInSpell != null && isInMiddleOfOver(innings)
                val oldBowlerObj = if (isMidOverReplacement) {
                    if (SuperOverHelper.state.isSuperOverActive) {
                        SuperOverHelper.state.superOverPlayerStats[currentBowlerInSpell!!.trim().lowercase()]
                    } else {
                        getPlayerFromCache(currentBowlerInSpell)
                    }
                } else null

                val attackMsg = if (isMidOverReplacement && oldBowlerObj != null) {
                    val newBowlerStr = "${b.name} [${b.oversBowledDisplay}-${b.maidens}-${b.runsConceded}-${b.wicketsTaken}]"
                    val oldBowlerStr = "${oldBowlerObj.name} [${oldBowlerObj.oversBowledDisplay}-${oldBowlerObj.maidens}-${oldBowlerObj.runsConceded}-${oldBowlerObj.wicketsTaken}]"
                    "$newBowlerStr replaces $oldBowlerStr"
                } else if (b.ballsBowled > 0) {
                    "${b.name} [${b.oversBowledDisplay}-${b.maidens}-${b.runsConceded}-${b.wicketsTaken}] is back into the attack"
                } else {
                    "${b.name} comes to the attack"
                }

                currentBowlerInSpell = b.name
                innings.addCommentary(innings.oversDisplay, attackMsg, null, "FACT")
                innings.commentary[0]?.let { commentary.add(0, it) }
            }
        }

        bowler?.let { b ->
            innings.addBall(runs, type, isWicket, batsmanForRecord, b, fielder, manualBatRuns, outPlayer, currentNonStrikerForRecord, wicketDetail, playerNameResolver = { id -> 
                val p = getPlayerById(id)
                p?.name ?: (if (id == b.id) b.name else if (id == batsmanForRecord.id) batsmanForRecord.name else null) ?: id
            }, byeRuns = byeRuns, legByeRuns = legByeRuns, overthrowRuns = overthrowRuns, isBoundary = isBoundary)
        } ?: return

        if (isWicket && wicketDetail != null && !SuperOverHelper.state.isSuperOverActive) {
            wicketDetail.primaryFielderId?.let { fId ->
                val f = getPlayerById(fId)
                when (wicketDetail.dismissalType) {
                    DismissalType.CAUGHT -> f?.catches = (f?.catches ?: 0) + 1
                    DismissalType.STUMPED -> f?.stumpings = (f?.stumpings ?: 0) + 1
                    DismissalType.RUN_OUT -> f?.runOuts = (f?.runOuts ?: 0) + 1
                    else -> {}
                }
            }
            wicketDetail.secondaryFielderId?.let { fId ->
                if (wicketDetail.dismissalType == DismissalType.RUN_OUT && fId != wicketDetail.primaryFielderId) {
                    val f = getPlayerById(fId)
                    f?.runOuts = (f?.runOuts ?: 0) + 1
                }
            }
        } else if (isWicket && fielder != null && !SuperOverHelper.state.isSuperOverActive) {
            val fielders = fielder.split(" / ")
            fielders.forEach { fName ->
                val f = getPlayerFromCache(fName.trim())
                if (f != null) {
                    val dInfo = actualOut.dismissalInfo
                    if (dInfo.contains("Caught", ignoreCase = true) || dInfo.startsWith("c ", ignoreCase = true) || dInfo.contains("c & b", ignoreCase = true)) {
                        f.catches++
                    } else if (dInfo.contains("Stumped", ignoreCase = true) || dInfo.startsWith("st ", ignoreCase = true)) {
                        f.stumpings++
                    } else if (dInfo.contains("Run Out", ignoreCase = true)) {
                        f.runOuts++
                    }
                }
            }
        }

        if (isWicket && SuperOverHelper.state.isSuperOverActive) {
            SuperOverHelper.recordSuperOverDismissal(actualOut.name)
        }

        // Bowling Stats Sync
        val isSixConceded = when (type) {
            BallType.NORMAL -> isBoundary && (manualBatRuns == 6 || runs == 6) && overthrowRuns == 0
            BallType.NO_BALL -> isBoundary && manualBatRuns == 6 && overthrowRuns == 0
            else -> false
        }
        if (isSixConceded) {
            bowler?.sixesConceded = (bowler?.sixesConceded ?: 0) + 1
        }
        val isFourConceded = when (type) {
            BallType.NORMAL -> isBoundary && (manualBatRuns == 4 || runs == 4) && overthrowRuns == 0
            BallType.NO_BALL -> isBoundary && manualBatRuns == 4 && overthrowRuns == 0
            else -> false
        }
        if (isFourConceded) {
            bowler?.foursConceded = (bowler?.foursConceded ?: 0) + 1
        }

        val event: String = when {
            isWicket -> {
                val widePenalty = if (isRuleRunsOnWide) 1 else 0
                val nbPenalty = if (isRuleRunsOnWide) 1 else 0
                val runsRan = when (type) {
                    BallType.WIDE -> runs - widePenalty
                    BallType.NO_BALL -> runs - nbPenalty
                    else -> runs
                }
                if (runsRan <= 0) "W" else "${runsRan}W"
            }
            type == BallType.BYE -> {
                if (runs == 0) "." else "${runs}B"
            }
            type == BallType.LEG_BYE -> {
                if (runs == 0) "." else "${runs}LB"
            }
            type == BallType.WIDE -> {
                val runsRan = runs - (if (isRuleRunsOnWide) 1 else 0)
                if (runsRan <= 0) "WD" else "${runsRan}WD"
            }
            type == BallType.NO_BALL -> {
                val nbPenalty = if (isRuleRunsOnWide) 1 else 0
                val runsRanOnNB = runs - nbPenalty
                if (runsRanOnNB <= 0) "NB" else "${runsRanOnNB}NB"
            }
            type == BallType.PENALTY -> "P$runs"
            else -> runs.toString()
        }

        val bowlerName = bowler?.name ?: "Bowler"
        val batsmanName = batsmanForRecord.name ?: "Batsman"

        val desc = when {
            isWicket -> {
                val prefix = when (type) {
                    BallType.BYE -> if (runs > 0) "$runs BYES, " else "BYES, "
                    BallType.LEG_BYE -> if (runs > 0) "$runs LEG BYES, " else "LEG BYES, "
                    BallType.WIDE -> {
                        val runsRan = runs - (if (isRuleRunsOnWide) 1 else 0)
                        if (runsRan == 0) "WIDE, " else "$runsRan WIDE, "
                    }
                    BallType.NO_BALL -> {
                        val nbPenalty = if (isRuleRunsOnWide) 1 else 0
                        val runsRan = runs - nbPenalty
                        if (runsRan <= 0) "1 NO BALL, " else "$runsRan NO BALL, "
                    }
                    else -> ""
                }

                val info = actualOut.dismissalInfo
                val dismissalDesc = when {
                    info.startsWith("b ") -> "BOWLED OUT"
                    info.startsWith("c ") -> {
                        val f = info.substringAfter("c ").substringBefore(" b ")
                        if (info.startsWith("c & b")) "CAUGHT OUT, Caught by $bowlerName"
                        else "CAUGHT OUT, Caught by $f"
                    }
                    info.contains("Run Out") -> {
                        val detail = info.substringAfter("(").substringBefore(")")
                        if (detail.contains("/")) {
                            val t = detail.substringBefore("/")
                            val s = detail.substringAfter("/")
                            "RUN OUT, $t threw the ball and $s did the job"
                        } else {
                            "RUN OUT, Run Out by $detail"
                        }
                    }
                    info.contains("Hit Out Of The Ground") -> "OUT, HIT OUT OF THE GROUND"
                    info.startsWith("st ") -> {
                        val k = info.substringAfter("st ").substringBefore(" b ")
                        "STUMPED OUT, Stumped by $k"
                    }
                    info.startsWith("LBW") -> "OUT, LBW"
                    info.startsWith("Hit Wicket") -> "OUT, HIT WICKET"
                    info.contains("Obstructed") -> "OUT, Obstructing the Field, ${outPlayer?.name ?: batsmanName} obstructed the field"
                    else -> info
                }
                prefix + dismissalDesc
            }
            type == BallType.WIDE -> {
                val runsRan = runs - (if (isRuleRunsOnWide) 1 else 0)
                if (runsRan == 0) "WIDE" else "$runsRan WIDES"
            }
            type == BallType.NO_BALL -> {
                val nbPenalty = if (isRuleRunsOnWide) 1 else 0
                if (manualBatRuns > 0) "$manualBatRuns NO BALL"
                else if (byeRuns > 0) "$byeRuns BYES (NO BALL)"
                else if (legByeRuns > 0) "$legByeRuns LEG BYES (NO BALL)"
                else if (runs > nbPenalty) "${runs - nbPenalty} NO BALL"
                else "NO BALL"
            }
            type == BallType.BYE -> {
                if (runs > 0) "BYES, $runs" else "No Run"
            }
            type == BallType.LEG_BYE -> {
                if (runs > 0) "LEG BYES, $runs" else "No Run"
            }
            type == BallType.PENALTY -> "PENALTY EXTRAS"
            runs == 6 -> "SIX"
            runs == 4 -> "FOUR"
            runs == 1 -> "1 Run"
            runs == 0 -> "No Run"
            else -> "$runs Run(s)"
        }

        val baseComment = "$bowlerName to $batsmanName, $desc"
        val comment = if (isWicket) {
            val fours = actualOut.fours
            val sixes = actualOut.sixes
            val boundarySuffix = when {
                fours > 0 && sixes > 0 -> " [4s-$fours 6s-$sixes]"
                fours > 0 && sixes == 0 -> " [4s-$fours]"
                fours == 0 && sixes > 0 -> " [6s-$sixes]"
                else -> ""
            }
            val dInfo = if (actualOut.dismissalInfo.isNotEmpty() && actualOut.dismissalInfo != "not out") {
                actualOut.dismissalInfo
            } else {
                "out"
            }
            val wicketSummary = "<b>${actualOut.name} $dInfo ${actualOut.runsScored}(${actualOut.ballsFaced})$boundarySuffix</b>"
            "$baseComment\n$wicketSummary"
        } else {
            baseComment
        }

        val badgeText = when {
            isWicket -> {
                val widePenalty = if (isRuleRunsOnWide) 1 else 0
                val nbPenalty = if (isRuleRunsOnWide) 1 else 0
                val runsRan = when (type) {
                    BallType.WIDE -> runs - widePenalty
                    BallType.NO_BALL -> runs - nbPenalty
                    else -> runs
                }
                if (runsRan <= 0) "W" else "${runsRan}W"
            }
            type == BallType.BYE -> {
                if (runs == 0) "." else "${runs}B"
            }
            type == BallType.LEG_BYE -> {
                if (runs == 0) "." else "${runs}LB"
            }
            type == BallType.WIDE -> {
                val runsRan = runs - (if (isRuleRunsOnWide) 1 else 0)
                if (runsRan <= 0) "WD" else "${runsRan}WD"
            }
            type == BallType.NO_BALL -> {
                val nbPenalty = if (isRuleRunsOnWide) 1 else 0
                val runsRanOnNB = runs - nbPenalty
                if (runsRanOnNB <= 0) "NB" else "${runsRanOnNB}NB"
            }
            type == BallType.PENALTY -> "P$runs"
            else -> runs.toString()
        }

        val ballOverStr = if (SuperOverHelper.state.isSuperOverActive) {
            "Ball ${innings.legalBalls}"
        } else {
            innings.oversDisplay
        }
        innings.addCommentary(ballOverStr, comment, badgeText, "BALL")
        innings.commentary.firstOrNull()?.let { commentary.add(0, it) }
        overBallsList.add(event)
        overRuns += runs
        val bowlerRunsForBall = when (type) {
            BallType.NORMAL, BallType.WIDE -> runs
            BallType.NO_BALL -> {
                val nbPenalty = if (isRuleRunsOnWide) 1 else 0
                manualBatRuns + nbPenalty
            }
            else -> 0
        }
        overBowlerRuns += bowlerRunsForBall
        if (isWicket) overWickets++

        recalculateMatchState()

        // Team Milestones (50, 60, 100, 150...)
        val total = innings.totalRuns
        val prevTotal = total - runs
        
        // 60 Run Milestone (as requested)
        if (total >= 60 && prevTotal < 60) {
            if (!SuperOverHelper.state.isSuperOverActive) {
                currentMatchId?.let { mId ->
                    val gId = GullySyncManager.getCurrentGullyId(applicationContext) ?: "local"
                    val teamName = innings.battingTeam ?: "Team"
                    GullySyncManager.sendMilestoneNotification(applicationContext, mId, gId, teamName, "reached 60 Runs")
                }
            }
            triggerConfetti(colorsMilestone)
        }

        if (total >= 50) {
            val milestone = (total / 50) * 50
            if (prevTotal < milestone) {
                triggerConfetti(colorsMilestone)
            }
        }

        // Handle Second Innings Target Reminders (50%, 80%, 95%)
        if (innings === match?.secondInnings) {
            val totalOvers = match?.totalOvers ?: 20
            val totalBalls = totalOvers * 6
            val currentBalls = innings.legalBalls
            val trigger50 = (totalBalls * 0.5).toInt()
            val trigger80 = (totalBalls * 0.8).toInt()
            val trigger95 = (totalBalls * 0.95).toInt()

            if ((currentBalls == trigger50 || currentBalls == trigger80 || currentBalls == trigger95) && currentBalls > 0) {
                val target = match?.target ?: 0
                val needed = target - innings.totalRuns
                val ballsLeft = totalBalls - currentBalls
                val wicketsLeft = innings.maxWickets - innings.totalWickets
                if (needed > 0 && ballsLeft >= 0) {
                    val reminder = "Target: $needed Runs in $ballsLeft Balls with $wicketsLeft Wickets remaining"
                    innings.addCommentary(innings.oversDisplay, reminder, null, "FACT")
                    innings.commentary.getOrNull(0)?.let { commentary.add(0, it) }
                }
            }
        }

        if (!isWicket) {
            val runsRan = when (type) {
                BallType.NORMAL, BallType.BYE, BallType.LEG_BYE -> runs
                BallType.WIDE -> {
                    val widePenalty = if (isRuleRunsOnWide) 1 else 0
                    (runs - widePenalty).coerceAtLeast(0)
                }
                BallType.NO_BALL -> {
                    val nbPenalty = if (isRuleRunsOnWide) 1 else 0
                    (runs - nbPenalty).coerceAtLeast(0)
                }
                else -> 0
            }
            if (runsRan % 2 != 0) swapBatsmen()
        }

        if (isWicket) {
            playLottie("wicket")
            triggerConfetti(colorsWicket)
            
            // Check for Hat-tricks and Wicket Hauls
            val bowlerObj = bowler
            if (bowlerObj != null) {
                val w = bowlerObj.wicketsTaken
                if (w == 2 || w == 3 || w == 4 || w == 5) {
                    val haulMsg = "$w WICKET HAUL for ${bowlerObj.name}!"
                    innings.addCommentary("FACT", haulMsg, "W", "FACT")
                    innings.commentary.firstOrNull()?.let { commentary.add(0, it) }
                    triggerConfetti(colorsMatchWin)

                    // League Notification for 2w and 4w (as requested)
                    if ((w == 2 || w == 4) && !SuperOverHelper.state.isSuperOverActive) {
                        currentMatchId?.let { mId ->
                            val gId = GullySyncManager.getCurrentGullyId(applicationContext) ?: "local"
                            GullySyncManager.sendMilestoneNotification(applicationContext, mId, gId, bowlerObj.name ?: "Bowler", "took a $w Wicket Haul")
                        }
                    }
                }
                
                // Hat-trick check (3 consecutive bowler-credited wickets)
                var consecutiveWickets = 0
                for (i in innings.balls.indices.reversed()) {
                    val b = innings.balls[i]
                    if (b.type == BallType.PENALTY) continue
                    val bBowlerId = b.wicketDetail?.bowlerId ?: b.bowlerId
                    val isCurrentBowler = (bBowlerId != null && bBowlerId == bowlerObj.id) ||
                        (b.bowlerName != null && b.bowlerName.equals(bowlerObj.name, ignoreCase = true))
                    if (isCurrentBowler) {
                        val isBowlerWicket = b.isWicket &&
                            (b.wicketDetail?.dismissalType?.isBowlerWicket ?: (
                                !b.dismissalInfo.toString().contains("Run Out", ignoreCase = true) &&
                                !b.dismissalInfo.toString().contains("Obstruct", ignoreCase = true) &&
                                !b.dismissalInfo.toString().contains("Retired", ignoreCase = true)
                            ))
                        if (isBowlerWicket) {
                            consecutiveWickets++
                        } else {
                            break
                        }
                    }
                }
                if (consecutiveWickets > 0 && consecutiveWickets % 3 == 0) {
                    bowlerObj.hattricks++
                    val hatMsg = "!!! HAT-TRICK !!! ${bowlerObj.name} is on fire!"
                    innings.addCommentary("FACT", hatMsg, "W", "FACT")
                    innings.commentary.firstOrNull()?.let { commentary.add(0, it) }
                    triggerConfetti(colorsMatchWin)
                }
            }
        } else if (runs == 6 && overthrowRuns == 0) {
            playLottie("six")
            triggerConfetti(colorsSix)
        } else if (runs == 4 && overthrowRuns == 0) {
            playLottie("four")
            triggerConfetti(colorsFour)
        }

        // Batting Milestones (30, 40, 50, 70, 80, 100)
        if (!isWicket) {
            val r = batsmanForRecord.runsScored
            val prevR = r - runs
            val milestone = when {
                r >= 100 && prevR < 100 -> "HUNDRED! A magnificent century for ${batsmanForRecord.name}!" to "H"
                r >= 80 && prevR < 80 -> "Superb innings! 80 up for ${batsmanForRecord.name}!" to "E"
                r >= 70 && prevR < 70 -> "Brilliant 70! ${batsmanForRecord.name} is dominating." to "S"
                r >= 50 && prevR < 50 -> "HALF-CENTURY! Well played, ${batsmanForRecord.name}!" to "F"
                r >= 40 && prevR < 40 -> "Solid 40! ${batsmanForRecord.name} is looking strong." to "F"
                r >= 30 && prevR < 30 -> "Good start! 30 up for ${batsmanForRecord.name}." to "T"
                else -> null
            }
            milestone?.let { (msg, tag) ->
                innings.addCommentary("FACT", msg, tag, "FACT")
                innings.commentary.firstOrNull()?.let { commentary.add(0, it) }
                triggerConfetti(colorsMilestone)

                // League Notification for 40 and 70 (as requested)
                if ((r >= 40 && prevR < 40 || r >= 70 && prevR < 70) && !SuperOverHelper.state.isSuperOverActive) {
                    val mValue = if (r >= 70) "70 Runs" else "40 Runs"
                    currentMatchId?.let { mId ->
                        val gId = GullySyncManager.getCurrentGullyId(applicationContext) ?: "local"
                        GullySyncManager.sendMilestoneNotification(applicationContext, mId, gId, batsmanForRecord.name ?: "Batter", "scored $mValue")
                    }
                }
            }
        }

        isFreeHitActive = isRuleFreeHit && ((type == BallType.NO_BALL) || (type == BallType.WIDE && isFreeHitActive))

        val isOverComplete = innings.legalBalls % 6 == 0 && (type == BallType.NORMAL || type == BallType.BYE || type == BallType.LEG_BYE)

        val inningsAlreadyComplete = innings.isComplete
        val willShowBatsmanDialog = !inningsAlreadyComplete && isWicket && !isAbandoned

        if (isOverComplete) {
            handleOverCompletion(innings, showDialog = !inningsAlreadyComplete && !willShowBatsmanDialog)
        }

        checkInningsCompletion(innings)

        if (willShowBatsmanDialog) {
            val isStrikerOut = isStrikerReplacingOverride ?: ((outPlayer ?: facingBatsman ?: striker) == striker)
            showBatsmanSelectionDialog(isStrikerOut)
        }

        SuperOverHelper.syncActivePlayersFromActivity(this)
        updateUI()
        saveMatchToDatabase(isFinished, isAbandoned, isLive = true)
    }

    private fun swapBatsmen() {
        if (nonStriker == null) return
        val temp = striker
        striker = nonStriker
        nonStriker = temp
        SuperOverHelper.syncActivePlayersFromActivity(this)
    }

    internal fun recalculateMatchState() {
        if (SuperOverHelper.state.isSuperOverActive) {
            SuperOverHelper.state.currentOverEvents.clear()
            SuperOverHelper.state.currentOverEvents.addAll(overBallsList.filterNotNull())
            SuperOverHelper.syncActivePlayersFromActivity(this)
        }
        syncToViewModel()
        viewModel?.let {
            it.updateScore(match?.currentInnings?.totalRuns ?: 0, match?.currentInnings?.totalWickets ?: 0)
            it.updateCommentary(commentary)
            it.updateOverBalls(overBallsList)
        }
    }

    private fun checkInningsCompletion(innings: Innings): Boolean {
        if (innings.isComplete) {
            isFreeHitActive = false // Reset status on completion
            updateNotOutMins(innings, keepActive = false)
            if (SuperOverHelper.state.isSuperOverActive) {
                SuperOverHelper.handleSuperOverInningsComplete(this, innings)
                return true
            }
            if (innings === match?.firstInnings) {
                match?.firstInningsEndTime = System.currentTimeMillis()
                showFirstInningsCompleteDialog(innings)
            } else {
                val res = calculateMatchResult()?.uppercase()?.trim() ?: ""
                val isPureTie = res == "MATCH TIED"
                if (!isPureTie) {
                    isFinished = true
                    match?.secondInningsEndTime = System.currentTimeMillis()
                }
                showMatchFinishedDialog()
            }
            return true
        }
        return false
    }

    private fun updateNotOutMins(innings: Innings?, keepActive: Boolean = false) {
        if (innings == null) return
        val now = System.currentTimeMillis()
        
        // Helper to update a single player
        fun updatePlayerTime(p: Player?) {
            if (p == null || p.entryTime == 0L) return
            val elapsedMs = now - p.entryTime
            val secsToAdd = (elapsedMs / 1000).toInt()
            if (secsToAdd > 0) {
                p.minutesPlayed += secsToAdd
                p.entryTime += secsToAdd * 1000L
            }
            if (!keepActive) p.entryTime = 0L
        }

        updatePlayerTime(striker)
        updatePlayerTime(nonStriker)
        
        // Force update any other player in these innings who might have an entryTime
        val isSuperOver = SuperOverHelper.state.isSuperOverActive
        val teamNames = if (isSuperOver) {
            if (innings.battingTeam.equals(teamAName, ignoreCase = true)) teamANames else teamBNames
        } else {
            if (innings.battingTeam == teamAName) teamANames else teamBNames
        }
        teamNames?.forEach { name ->
            val p = if (isSuperOver) {
                name?.trim()?.lowercase()?.let { SuperOverHelper.state.superOverPlayerStats[it] }
            } else {
                getPlayerFromCache(name)
            }
            if (p != null && p != striker && p != nonStriker) {
                updatePlayerTime(p)
            }
        }
    }

    private fun handleOverCompletion(innings: Innings, showDialog: Boolean) {
        updateNotOutMins(innings, keepActive = true)
        val overNum = innings.legalBalls / 6
        val matchScore = "${innings.totalRuns}-${innings.totalWickets}"

        val sbSummaryBalls = StringBuilder()
        overBallsList.forEach { b -> sbSummaryBalls.append(b).append(" ") }
        val ballListStrRecon = sbSummaryBalls.toString().trim()

        val currentOverBowlers = mutableSetOf<String>()
        var legalBallsInCurrentOver = 0
        for (i in innings.balls.indices.reversed()) {
            val b = innings.balls[i]
            if (b.type == BallType.PENALTY) continue
            val bName = b.bowlerName?.trim()
            if (!bName.isNullOrEmpty()) {
                currentOverBowlers.add(bName)
            }
            if (b.type == BallType.NORMAL || b.type == BallType.BYE || b.type == BallType.LEG_BYE) {
                legalBallsInCurrentOver++
                if (legalBallsInCurrentOver == 6) break
            }
        }
        val isOverShared = (match?.isSharedOver == true && currentOverBowlers.size > 1) || currentOverBowlers.size > 1
        match?.isSharedOver = isOverShared

        var isMaiden = false
        if (this.overBowlerRuns == 0) {
            isMaiden = true
            if (!isOverShared && bowler != null) {
                bowler?.let { b -> b.maidens++ }
            }
        }

        val encodedText = StringBuilder()
            .append(overNum).append("|")
            .append(matchScore).append("|")
            .append(ballListStrRecon).append("|")
            .append(striker?.name ?: "-").append("|")
            .append(striker?.runsScored ?: 0).append("|")
            .append(striker?.ballsFaced ?: 0).append("|")
            .append(nonStriker?.name ?: "-").append("|")
            .append(nonStriker?.runsScored ?: 0).append("|")
            .append(nonStriker?.ballsFaced ?: 0).append("|")
            .append(bowler?.name ?: "-").append("|")
            .append(bowler?.oversBowledDisplay ?: "0.0").append("|")
            .append(bowler?.maidens ?: 0).append("|")
            .append(bowler?.runsConceded ?: 0).append("|")
            .append(bowler?.wicketsTaken ?: 0).append("|")
            .append(overRuns).append("|")
            .append(if (isMaiden) "1" else "0")
            .toString()

        // Add OVER_SUMMARY first
        innings.addCommentary(innings.oversDisplay, encodedText, null, "OVER_SUMMARY")
        innings.commentary.firstOrNull()?.let { commentary.add(0, it) }

        // If Maiden, add milestone commentary SECOND so it appears ABOVE the over summary card
        if (isMaiden && !isOverShared && bowler != null) {
            bowler?.let { b ->
                val maidenMsg = "MAIDEN OVER! Splendid bowling by ${b.name}."
                innings.addCommentary("FACT", maidenMsg, null, "FACT")
                innings.commentary.firstOrNull()?.let { commentary.add(0, it) }
            }
        }

        if (innings.isComplete) {
            isOverCompleteDialogShowing = false
            isOverTransitionPending = false
            viewModel?.let {
                it.isOverCompleteDialogShowing = false
                it.isOverTransitionPending = false
            }
            return
        }

        isOverCompleteMaiden = isMaiden
        isOverCompleteDialogShowing = true
        isOverTransitionPending = true
        viewModel?.let {
            it.isOverCompleteMaiden = isMaiden
            it.isOverCompleteDialogShowing = true
            it.isOverTransitionPending = true
        }

        if (!showDialog) return

        showOverCompleteSummaryDialog(innings, isMaiden)
    }

    private fun showOverCompleteSummaryDialog(innings: Innings, isMaiden: Boolean) {
        val overNum = innings.legalBalls / 6
        val matchScore = "${innings.totalRuns}-${innings.totalWickets}"
        val view = layoutInflater.inflate(R.layout.dialog_over_summary, null)
        
        val ordinal = when {
            overNum % 100 in 11..13 -> "${overNum}th"
            overNum % 10 == 1 -> "${overNum}st"
            overNum % 10 == 2 -> "${overNum}nd"
            overNum % 10 == 3 -> "${overNum}rd"
            else -> "${overNum}th"
        }
        view.findViewById<TextView>(R.id.tvOverCompleteTitle).text = "$ordinal Over Complete"

        view.findViewById<TextView>(R.id.tvOverLabel).text = getString(R.string.over_label, overNum)
        view.findViewById<TextView>(R.id.tvScoreLabel).text = matchScore
        view.findViewById<TextView>(R.id.tvOverRuns).text = overRuns.toString()
        
        if (isMaiden) {
            val maidenBadge = view.findViewById<TextView>(R.id.tvMaidenBadge)
            maidenBadge?.tag = "custom_color"
            maidenBadge?.visibility = View.VISIBLE
            val overLabel = view.findViewById<TextView>(R.id.tvOverLabel)
            overLabel?.tag = "custom_color"
            overLabel?.setTextColor("#B71C1C".toColorInt())
        }

        val ballsContainer = view.findViewById<LinearLayout>(R.id.layoutBallsContainer)
        overBallsList.forEach { b ->
            if (b != null) {
                ballsContainer.addView(createCircleBallView(this, b, false))
            }
        }

        val battersContainer = view.findViewById<LinearLayout>(R.id.layoutBatters)
        fun addRow(p: Player?) {
            if (p == null) return
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                setPadding(0, 4, 0, 4)
            }
            val name = TextView(this).apply {
                text = p.name
                textSize = 15f
                layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
            }
            val stats = TextView(this).apply {
                text = getString(R.string.batter_stats_format, p.runsScored, p.ballsFaced)
                textSize = 15f
                setTypeface(null, Typeface.BOLD)
            }
            row.addView(name)
            row.addView(stats)
            battersContainer.addView(row)
        }
        addRow(striker)
        addRow(nonStriker)

        view.findViewById<TextView>(R.id.tvBowlerName).text = bowler?.name
        view.findViewById<TextView>(R.id.tvBowlerStats).text = "${bowler?.oversBowledDisplay}-${bowler?.maidens}-${bowler?.runsConceded}-${bowler?.wicketsTaken}"

        activeOverSummaryDialog?.dismiss()
        val dialog = showDynamicDialog {
            setView(view)
            setCancelable(false)
        }
        activeOverSummaryDialog = dialog

        view.findViewById<View>(R.id.btnNextOverDialog).setOnClickListener {
            completeOverTransition()
        }
    }

    private fun completeOverTransition() {
        activeOverSummaryDialog?.dismiss()
        activeOverSummaryDialog = null
        isOverCompleteDialogShowing = false
        viewModel?.isOverCompleteDialogShowing = false

        overRuns = 0
        overBowlerRuns = 0
        overWickets = 0
        overBallsList.clear()
        match?.isSharedOver = false
        swapBatsmen()
        if (!isFinished && !isAbandoned) {
            val bowlingTeam = getActiveBowlingNames()
            if (bowlingTeam != null && bowlingTeam.filterNotNull().size > 1) {
                showBowlerSelectionDialog(Runnable {
                    isOverTransitionPending = false
                    viewModel?.isOverTransitionPending = false
                }, false)
            } else {
                isOverTransitionPending = false
                viewModel?.isOverTransitionPending = false
                updateUI()
            }
        } else {
            isOverTransitionPending = false
            viewModel?.isOverTransitionPending = false
        }
    }

    private fun resumePendingOverTransitionIfNeeded() {
        val currentInn = match?.currentInnings
        if (currentInn == null || currentInn.isComplete || currentInn.balls.isEmpty() || isFinished || isAbandoned) {
            isOverTransitionPending = false
            isOverCompleteDialogShowing = false
            viewModel?.isOverTransitionPending = false
            viewModel?.isOverCompleteDialogShowing = false
            return
        }

        if (isOverTransitionPending) {
            if (isOverCompleteDialogShowing) {
                match?.currentInnings?.let { inn ->
                    showOverCompleteSummaryDialog(inn, isOverCompleteMaiden)
                }
            } else {
                val bowlingTeam = getActiveBowlingNames()
                if (bowlingTeam != null && bowlingTeam.filterNotNull().size > 1) {
                    showBowlerSelectionDialog(Runnable {
                        isOverTransitionPending = false
                        viewModel?.isOverTransitionPending = false
                    }, false)
                } else {
                    isOverTransitionPending = false
                    viewModel?.isOverTransitionPending = false
                    updateUI()
                }
            }
        }
    }

    private fun showFirstInningsCompleteDialog(innings: Innings) {
        activeOverSummaryDialog?.dismiss()
        activeOverSummaryDialog = null
        isOverCompleteDialogShowing = false
        isOverTransitionPending = false
        viewModel?.let {
            it.isOverCompleteDialogShowing = false
            it.isOverTransitionPending = false
        }

        val score = "${innings.totalRuns}/${innings.totalWickets}"
        val oversStr = innings.oversDisplay
        val teamName = innings.battingTeam ?: "Batting Team"
        val scoreMsg = "$teamName scored $score Runs in $oversStr Overs"
        
        val matchOvers = innings.revisedMaxOvers ?: match?.totalOvers ?: 0
        val totalBalls = matchOvers * 6

        val m = match
        val isDlsApplied = (m?.resourcesLostTeam1 ?: 0.0) > 0.0 || m?.revisedTarget != null
        val targetRuns = if (m?.revisedTarget != null) {
            m.revisedTarget!!
        } else if ((m?.resourcesLostTeam1 ?: 0.0) > 0.0) {
            val r1 = (100.0 - m!!.resourcesLostTeam1).coerceAtLeast(0.0)
            val r2 = DLSUtility.getResource(matchOvers, 0, m.totalOvers)
            val dlsTarget = DLSUtility.calculateRevisedTarget(innings.totalRuns, r1, r2, m.totalOvers)
            m.revisedTarget = dlsTarget
            dlsTarget
        } else {
            match?.target ?: (innings.totalRuns + 1)
        }

        val targetMsg = if (isDlsApplied) {
            "DLS Target: $targetRuns Runs in $totalBalls Balls"
        } else {
            "Target: $targetRuns Runs in $totalBalls Balls"
        }
        
        innings.addCommentary(innings.oversDisplay, scoreMsg, null, "FACT")
        innings.addCommentary(innings.oversDisplay, targetMsg, null, "FACT")
        syncUnifiedCommentary()

        val view = layoutInflater.inflate(R.layout.dialog_innings_complete, null)
        view.findViewById<TextView>(R.id.tvInningsCompleteScore).text = scoreMsg
        view.findViewById<TextView>(R.id.tvInningsCompleteTarget).text = targetMsg

        activeInningsCompleteDialog?.dismiss()
        val dialog = ThemeManager.createDynamicBuilder(this)
            .setView(view)
            .setCancelable(false)
            .create()
        activeInningsCompleteDialog = dialog

        view.findViewById<View>(R.id.btnNextInningsDialog).setOnClickListener {
            dialog.dismiss()
            activeInningsCompleteDialog = null
            startNextInnings()
        }
        view.findViewById<View>(R.id.btnDismissDialog).setOnClickListener {
            dialog.dismiss()
            activeInningsCompleteDialog = null
        }

        dialog.show()
        ThemeManager.colorizeDialog(dialog)
    }

    internal fun showMatchFinishedDialog() {
        val result = calculateMatchResult()?.uppercase() ?: "MATCH FINISHED"
        MatchFinishHelper.showMatchFinishedDialog(
            activity = this,
            result = result,
            teamAName = teamAName ?: "Team A",
            teamBName = teamBName ?: "Team B",
            teamANames = teamANames,
            teamBNames = teamBNames,
            secondInningsBattingTeam = match?.secondInnings?.battingTeam,
            activeDialog = activeMatchFinishedDialog,
            onDialogChanged = { activeMatchFinishedDialog = it },
            onFinalizeMatch = {
                isFinished = true
                match?.secondInningsEndTime = System.currentTimeMillis()
                tvFinalResultBanner?.text = result
                tvFinalResultBanner?.visibility = View.VISIBLE
                val hasSuperOver = SuperOverHelper.state.isSuperOverActive ||
                    SuperOverHelper.state.superOverWinner != null ||
                    SuperOverHelper.state.superOver1stInnings != null ||
                    SuperOverHelper.state.superOver2ndInnings != null ||
                    SuperOverHelper.state.allSuperOverInningsHistory.isNotEmpty()
                if (!hasSuperOver) {
                    val curInn = match?.currentInnings
                    val hasMatchOver = curInn?.commentary?.any { it?.text == "MATCH OVER" } == true
                    if (!hasMatchOver) {
                        curInn?.addCommentary(curInn.oversDisplay, "MATCH OVER", null, "FACT")
                        curInn?.addCommentary(curInn.oversDisplay, result, null, "FACT")
                        val now = System.currentTimeMillis()
                        val timeStr = SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(now))
                        val dateStr = SimpleDateFormat("dd MMM yyyy", Locale.getDefault()).format(Date(now)).uppercase()
                        curInn?.addCommentary(curInn.oversDisplay, "Match Ended at $timeStr on $dateStr", null, "FACT")
                    }
                }
                syncUnifiedCommentary()
                updateUI()
                saveMatchToDatabase(isFinished = true, isAbandoned = false, isLive = false)
            },
            onTriggerConfetti = { triggerConfetti(colorsMatchWin) },
            onSuperOverPlayersSelected = { striker, nonStriker, bowler, battingTeam ->
                SuperOverHelper.startSuperOver(
                    activity = this,
                    strikerName = striker,
                    nonStrikerName = nonStriker,
                    bowlerName = bowler,
                    battingTeam = battingTeam,
                    teamAName = teamAName ?: "Team A",
                    teamBName = teamBName ?: "Team B"
                )
            }
        )
    }

    override fun calculateMatchResult(): String? {
        if (SuperOverHelper.state.superOverWinner != null) {
            val winner = SuperOverHelper.state.superOverWinner!!.uppercase()
            return "MATCH TIED[$winner WON THE SUPER OVER]"
        }

        if (SuperOverHelper.state.isSuperOverActive) {
            val soInnings = SuperOverHelper.state.superOverInnings ?: return "LIVE"
            if (!soInnings.isComplete) return "LIVE"
            return if (SuperOverHelper.state.superOverInningsNumber == 1) {
                "FIRST INNINGS OVER"
            } else {
                val target = soInnings.target ?: (SuperOverHelper.state.superOver1stInningsRuns + 1)
                when {
                    soInnings.totalRuns >= target -> "MATCH TIED[${soInnings.battingTeam?.uppercase()} WON THE SUPER OVER]"
                    soInnings.totalRuns == (target - 1) -> "MATCH TIED"
                    else -> "MATCH TIED[${soInnings.bowlingTeam?.uppercase()} WON THE SUPER OVER]"
                }
            }
        }

        if (isAbandoned) return "MATCH ABANDONED"
        val m = match ?: return null
        val i1 = m.firstInnings ?: return null
        
        val i2 = m.secondInnings
        
        // If match is still active, show progress status
        if (!isFinished) {
            if (!i1.isComplete) return "LIVE"
            if (i2 == null) return "FIRST INNINGS OVER"
            if (!i2.isComplete) return "LIVE"
        }

        // If we reach here, either the match is naturally complete OR was manually finished
        if (i2 == null) {
            return "MATCH ABANDONED"
        }

        return when {
            i2.totalRuns >= m.target -> {
                val wickets = (i2.maxWickets - i2.totalWickets)
                "${i2.battingTeam} WON BY $wickets WICKETS".uppercase()
            }
            i2.totalRuns == (m.target - 1) -> "MATCH TIED"
            else -> {
                // Team 1 wins if Team 2 hasn't reached the target
                val runs = (m.target - 1) - i2.totalRuns
                "${i1.battingTeam} WON BY $runs RUNS".uppercase()
            }
        }
    }

    private fun triggerConfetti(colors: IntArray) {
        findViewById<View?>(android.R.id.content)?.let {
            CommonConfetti.rainingConfetti(it as ViewGroup, colors).oneShot()
        }
    }

    private fun getPreviousOverStartingBowler(innings: Innings): String? {
        if (innings.balls.isEmpty()) return null
        var legalBallsCount = 0
        var firstBallOfOver: Ball? = null
        for (i in innings.balls.indices.reversed()) {
            val b = innings.balls[i]
            if (b.type == BallType.PENALTY) continue
            firstBallOfOver = b
            if (b.type == BallType.NORMAL || b.type == BallType.BYE || b.type == BallType.LEG_BYE) {
                legalBallsCount++
                if (legalBallsCount == 6) {
                    for (j in (i - 1) downTo 0) {
                        val prevBall = innings.balls[j]
                        if (prevBall.type == BallType.PENALTY) continue
                        if (prevBall.type == BallType.NORMAL || prevBall.type == BallType.BYE || prevBall.type == BallType.LEG_BYE) {
                            break
                        }
                        firstBallOfOver = prevBall
                    }
                    break
                }
            }
        }
        return firstBallOfOver?.bowlerName
    }

    override fun showBowlerSelectionDialog(onDone: Runnable?, cancelable: Boolean) {
        val bowlingTeam = getActiveBowlingNames()
        if (bowlingTeam == null) return

        val allNames = bowlingTeam.mapNotNull { it?.trim() }

        val innings = match?.currentInnings
        val isMidOver = innings != null && isInMiddleOfOver(innings)

        // In mid-over, exclude the current bowler being replaced.
        // At the start of a new over, exclude the bowler who STARTED the previous over.
        val excludedBowler = if (isMidOver) {
            bowler?.name?.trim()
        } else if (innings != null && innings.legalBalls > 0 && innings.legalBalls % 6 == 0) {
            getPreviousOverStartingBowler(innings)?.trim()
        } else {
            null
        }

        val filteredNames = if (allNames.size > 1 && !excludedBowler.isNullOrEmpty()) {
            allNames.filter { !it.equals(excludedBowler, ignoreCase = true) }
        } else {
            allNames
        }

        if (filteredNames.isEmpty()) {
            // Fallback if filtering somehow removes everyone
            updateUI()
            onDone?.run()
            return
        }

        val namesArray = filteredNames.toTypedArray()

        showDynamicDialog {
            setTitle(getString(R.string.select_bowler))
            setItems(namesArray) { d, w ->
                val selectedName = namesArray[w]
                val previousBowler = bowler
                val newBowler = if (SuperOverHelper.state.isSuperOverActive) {
                    SuperOverHelper.getOrCreateSuperOverPlayer(this@MainActivity, selectedName).also {
                        SuperOverHelper.state.lastBowlerByTeam[SuperOverHelper.state.bowlingTeam.trim().uppercase()] = selectedName.trim()
                    }
                } else {
                    getPlayerFromCache(selectedName)
                }
                bowler = newBowler
                SuperOverHelper.syncActivePlayersFromActivity(this@MainActivity)

                val innings = match?.currentInnings
                val isMidOver = innings != null && isInMiddleOfOver(innings)

                if (isMidOver && newBowler != null && !newBowler.name.equals(previousBowler?.name, ignoreCase = true)) {
                    match?.isSharedOver = true
                } else if (innings?.legalBalls?.let { it % 6 == 0 } == true) {
                    match?.isSharedOver = false
                }

                updateUI()
                saveMatchToDatabase(isFinished, isAbandoned, isLive = true)
                onDone?.run()
            }
            setCancelable(cancelable)
        }
    }

    override fun handleBowlerChangeMidOver() {
        val innings = match?.currentInnings ?: return
        if (innings.legalBalls % 6 == 0) {
            // Start of over, just show normal dialog
            showBowlerSelectionDialog(null, true)
            return
        }

        showDynamicDialog {
            setTitle("Change Bowler Mid-Over?")
            setMessage("Do you want to change the bowler in the middle of this over?")
            setPositiveButton("Yes") { _, _ ->
                showBowlerSelectionDialog(null, true)
            }
            setNegativeButton("Dismiss", null)
        }
    }

    private fun showQuickRunsDialog(
        title: String,
        options: IntArray,
        allowWicket: Boolean,
        onRunsSelected: (Int) -> Unit,
        onWicketSelected: (() -> Unit)? = null
    ) {
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 32, 48, 32)
        }

        val btnContainer = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }

        options.forEach { run ->
            val btn = MaterialButton(this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
                text = run.toString()
                layoutParams = LinearLayout.LayoutParams(0, 140, 1f).apply { setMargins(8, 0, 8, 0) }
                setOnClickListener {
                    onRunsSelected(run)
                }
            }
            btnContainer.addView(btn)
        }
        layout.addView(btnContainer)

        val manualInput = EditText(this).apply {
            hint = "Custom Runs"
            inputType = InputType.TYPE_CLASS_NUMBER
            gravity = android.view.Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = 32 }
        }
        layout.addView(manualInput)

        val dialog = showDynamicDialog {
            setTitle(title)
            setView(layout)
            setPositiveButton("Add Manual") { _, _ ->
                val r = manualInput.text.toString().toIntOrNull() ?: 0
                onRunsSelected(r)
            }
            setNeutralButton("Cancel", null)

            if (allowWicket && onWicketSelected != null) {
                setNegativeButton("WICKET") { _, _ -> onWicketSelected() }
            }
        }

        dialog.apply {
            // Color the Wicket button Red
            getButton(AlertDialog.BUTTON_NEGATIVE)?.setTextColor(android.graphics.Color.RED)
        }
    }

    override fun handleWide() {
        if (isOverCompleteDialogShowing || isOverTransitionPending) return
        if (pendingBatsmanReplacementEnd != null || striker?.isOut == true || (nonStriker != null && nonStriker!!.isOut)) return
        val baseExtra = if (isRuleRunsOnWide) 1 else 0
        val originalStriker = striker
        
        val linearLayout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(64, 48, 64, 24)
        }
        
        val label = TextView(this).apply {
            text = getString(R.string.quick_add_runs_label)
            textSize = 14f
            setPadding(0, 0, 0, 24)
        }
        linearLayout.addView(label)

        val btnRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.CENTER
        }
        
        val dialogRef = arrayOfNulls<AlertDialog>(1)
        val fastRuns = intArrayOf(0, 1, 2, 3, 4)
        
        fastRuns.forEach { r ->
            val btn = MaterialButton(this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
                layoutParams = LinearLayout.LayoutParams(0, 130, 1.0f).apply {
                    setMargins(6, 0, 6, 0)
                }
                text = r.toString()
                setPadding(0, 0, 0, 0)
                cornerRadius = 65
                setOnClickListener {
                    dialogRef[0]?.dismiss()
                    showWicketOnWideDialog(baseExtra + r, originalStriker)
                }
            }
            btnRow.addView(btn)
        }
        linearLayout.addView(btnRow)

        val manualLabel = TextView(this).apply {
            text = "Manual Runs"
            textSize = 14f
            setPadding(0, 32, 0, 12)
        }
        linearLayout.addView(manualLabel)

        val etRuns = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_NUMBER
            setText("0")
            setSelection(1)
        }
        linearLayout.addView(etRuns)

        val wideTitle = if (isRuleRunsOnWide) "Wide: (1 WD + runs ran)" else "Wide: Runs Ran?"
        dialogRef[0] = ThemeManager.createDynamicBuilder(this)
            .setTitle(wideTitle)
            .setView(linearLayout)
            .setPositiveButton("Confirm") { _, _ ->
                val input = etRuns.text.toString()
                val r = if (input.isEmpty()) 0 else input.toInt()
                showWicketOnWideDialog(baseExtra + r, originalStriker)
            }
            .setNegativeButton("Cancel", null)
            .create()
        
        dialogRef[0]?.show()
        dialogRef[0]?.let { ThemeManager.colorizeDialog(it) }
    }

    private fun showWicketOnWideDialog(wideRuns: Int, facingBatsman: Player?) {
        val widePenalty = if (isRuleRunsOnWide) 1 else 0
        val runsRan = wideRuns - widePenalty
        
        val optionsList = mutableListOf("None", "Run Out")
        val bowlingTeam = getActiveBowlingNames()
        val bowlerName = bowler?.name ?: ""
        val hasEligibleKeepers = bowlingTeam?.filterNotNull()?.any { it != bowlerName } == true
        if (runsRan == 0 && !isFreeHitActive && hasEligibleKeepers) {
            optionsList.add("Stumped")
        }
        optionsList.add("Obstructing Field")
        if (runsRan == 0 && !isFreeHitActive) {
            optionsList.add("Hit Wicket")
        }
        
        val options = optionsList.toTypedArray()

        showDynamicDialog {
            setTitle("Wicket on this Wide?")
            setItems(options) { _, w ->
                when (options[w]) {
                    "None" -> playBallWithPlayer(wideRuns, BallType.WIDE, false, facingBatsman, null, 0)
                    "Run Out" -> showRunOutFlowOnWide(wideRuns, facingBatsman)
                    "Stumped" -> showStumpedFlowOnWide(wideRuns, facingBatsman)
                    "Obstructing Field" -> showObstructingFieldFlowOnWide(wideRuns, facingBatsman)
                    "Hit Wicket" -> {
                        val dStr = "Hit Wicket b ${bowler?.name ?: "Bowler"}"
                        commitWicket(striker, facingBatsman, dStr, BallType.WIDE, wideRuns, false, null, 0, true, dismissalType = DismissalType.HIT_WICKET)
                    }
                }
            }
            setNegativeButton("Cancel", null)
            setCancelable(true)
        }
    }

    private fun showStumpedFlowOnWide(wideRuns: Int, facingBatsman: Player?) {
        val bowlingTeam = getActiveBowlingNames()
        val bowlerName = bowler?.name ?: ""
        val options = bowlingTeam?.filterNotNull()?.filter { it != bowlerName } ?: emptyList()
        if (options.isEmpty()) {
            Toast.makeText(this, "No wicketkeeper available", Toast.LENGTH_SHORT).show()
            return
        }
        val array = options.toTypedArray()

        showDynamicDialog {
            setTitle("Who is the Wicketkeeper?")
            setItems(array) { _, w ->
                val keeper = array[w]
                val outP = striker ?: return@setItems
                val bName = bowler?.name ?: "Bowler"
                val dStr = "st $keeper b $bName"
                commitWicket(outP, facingBatsman, dStr, BallType.WIDE, wideRuns, false, keeper, 0, true, dismissalType = DismissalType.STUMPED, primaryFielder = getPlayerFromCache(keeper))
            }
            setNegativeButton("Cancel", null)
            setCancelable(true)
        }
    }


    override fun handleNoBall() {
        if (isOverCompleteDialogShowing || isOverTransitionPending) return
        if (pendingBatsmanReplacementEnd != null || striker?.isOut == true || (nonStriker != null && nonStriker!!.isOut)) return
        if (isRuleRunsOnBye) {
            val options = arrayOf("Off Bat", "Byes", "Leg-Byes")
            showDynamicDialog {
                setTitle("Runs From?")
                setItems(options) { _, w ->
                    showNoBallRunsInput(options[w])
                }
            }
        } else {
            showNoBallRunsInput("Off Bat")
        }
    }

    private fun showNoBallRunsInput(runType: String) {
        val linearLayout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(50, 40, 50, 10)
        }
        
        val label = TextView(this).apply {
            text = "Quick Add Runs ($runType):"
            textSize = 14f
            setPadding(0, 0, 0, 16)
        }
        linearLayout.addView(label)

        val btnRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
        }
        
        val dialogRef = arrayOfNulls<AlertDialog>(1)
        val nbPenalty = if (isRuleRunsOnWide) 1 else 0
        val fastRuns = if (runType == "Off Bat") {
            intArrayOf(0, 1, 2, 3, 4, 6)
        } else {
            intArrayOf(1, 2, 3, 4, 6)
        }
        
        fastRuns.forEach { r ->
            val btn = MaterialButton(this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.0f).apply {
                    setMargins(4, 0, 4, 0)
                }
                text = r.toString()
                setPadding(0, 0, 0, 0)
                setOnClickListener {
                    dialogRef[0]?.dismiss()
                    val originalStriker = striker
                    showWicketOnNoBallDialog(nbPenalty + r, runType, r, originalStriker)
                }
            }
            btnRow.addView(btn)
        }
        linearLayout.addView(btnRow)

        val manualLabel = TextView(this).apply {
            text = "Or Manual runs ran"
            textSize = 14f
            setPadding(0, 24, 0, 8)
        }
        linearLayout.addView(manualLabel)

        val etRuns = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_NUMBER
            hint = "Or Manual runs ran"
        }
        linearLayout.addView(etRuns)

        val nbTitle = if (isRuleRunsOnWide) "No-Ball: (1 NB + runs $runType)" else "No-Ball: Runs $runType?"
        dialogRef[0] = showDynamicDialog {
            setTitle(nbTitle)
            setView(linearLayout)
            setPositiveButton("Confirm") { _, _ ->
                val originalStriker = striker
                val input = etRuns.text.toString()
                val r = if (input.isEmpty()) 0 else input.toInt()
                showWicketOnNoBallDialog(nbPenalty + r, runType, r, originalStriker)
            }
            setNegativeButton("Cancel", null)
        }
    }

    private fun showWicketOnNoBallDialog(totalRuns: Int, runType: String, runsRan: Int, facingBatsman: Player?) {
        val options = arrayOf("None", "Run Out", "Obstructing Field")
        showDynamicDialog {
            setTitle("Wicket on this No-Ball?")
            setItems(options) { _, w ->
                val manualBatRuns = if ("Off Bat" == runType) runsRan else 0
                val byeRuns = if ("Byes" == runType) runsRan else 0
                val legByeRuns = if ("Leg-Byes" == runType) runsRan else 0
                
                when (w) {
                    0 -> {
                        val isBoundary = ("Off Bat" == runType) && (manualBatRuns == 4 || manualBatRuns == 6)
                        playBallWithPlayer(totalRuns, BallType.NO_BALL, false, facingBatsman, null, manualBatRuns, byeRuns = byeRuns, legByeRuns = legByeRuns, isBoundary = isBoundary)
                    }
                    1 -> showRunOutFlowOnNoBall(totalRuns, manualBatRuns, facingBatsman, byeRuns = byeRuns, legByeRuns = legByeRuns, runsRan = runsRan)
                    2 -> showObstructingFieldFlowOnNoBall(totalRuns, manualBatRuns, facingBatsman, byeRuns = byeRuns, legByeRuns = legByeRuns, runsRan = runsRan)
                }
            }
            setCancelable(false)
        }
    }

    override fun handleBye() {
        if (isOverCompleteDialogShowing || isOverTransitionPending) return
        if (pendingBatsmanReplacementEnd != null || striker?.isOut == true || (nonStriker != null && nonStriker!!.isOut)) return
        if (isRuleRunsOnBye) {
            showByesFlow()
        } else {
            Toast.makeText(this, "Byes are disabled", Toast.LENGTH_SHORT).show()
        }
    }

    private fun showByesFlow() {
        val originalStriker = striker
        val linearLayout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(50, 40, 50, 10)
        }
        
        val label = TextView(this).apply {
            text = "Runs on this Byes?"
            textSize = 14f
            setPadding(0, 0, 0, 16)
        }
        linearLayout.addView(label)

        val btnRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
        }
        
        val dialogRef = arrayOfNulls<AlertDialog>(1)
        val fastRuns = intArrayOf(1, 2, 3, 4, 6)
        
        fastRuns.forEach { r ->
            val btn = MaterialButton(this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.0f).apply {
                    setMargins(4, 0, 4, 0)
                }
                text = r.toString()
                setPadding(0, 0, 0, 0)
                setOnClickListener {
                    dialogRef[0]?.dismiss()
                    showWicketOnByeDialog(r, originalStriker)
                }
            }
            btnRow.addView(btn)
        }
        linearLayout.addView(btnRow)

        val manualLabel = TextView(this).apply {
            text = "Manual Runs"
            textSize = 14f
            setPadding(0, 24, 0, 8)
        }
        linearLayout.addView(manualLabel)

        val etRuns = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_NUMBER
            hint = "Manual Runs"
        }
        linearLayout.addView(etRuns)

        dialogRef[0] = ThemeManager.createDynamicBuilder(this)
            .setTitle("Byes")
            .setView(linearLayout)
            .setPositiveButton("Next", null)
            .setNegativeButton("Cancel", null)
            .create()
        
        dialogRef[0]?.show()
        dialogRef[0]?.let { ThemeManager.colorizeDialog(it) }

        dialogRef[0]?.getButton(AlertDialog.BUTTON_POSITIVE)?.setOnClickListener {
            val input = etRuns.text.toString()
            val r = if (input.isEmpty()) 0 else input.toIntOrNull() ?: 0
            if (r < 1) {
                etRuns.error = "Minimum 1 run required for Byes"
            } else {
                dialogRef[0]?.dismiss()
                showWicketOnByeDialog(r, originalStriker)
            }
        }
    }

    private fun showWicketOnByeDialog(runs: Int, facingBatsman: Player?) {
        val options = arrayOf("None", "Run Out", "Obstructing the Field")
        showDynamicDialog {
            setTitle("Wickets on this Bye?")
            setItems(options) { _, w ->
                when (w) {
                    0 -> playBallWithPlayer(runs, BallType.BYE, false, facingBatsman, null, 0)
                    1 -> showRunOutFlowForBye(runs, facingBatsman)
                    2 -> showObstructingFieldFlowForBye(runs, facingBatsman)
                }
            }
            setCancelable(false)
        }
    }

    private fun showRunOutFlowForBye(runs: Int, facingBatsman: Player?) {
        val onFielderSelected: (Player, String, String) -> Unit = { outP, thrower, breaker ->
            val performCommit: (Boolean) -> Unit = { isStrikerEnd ->
                if (runs % 2 != 0) swapBatsmen()

                // Slot Correction (only for 2-batter mode)
                if (nonStriker != null) {
                    if (isStrikerEnd && outP == nonStriker) {
                        swapBatsmen()
                    } else if (!isStrikerEnd && outP == striker) {
                        swapBatsmen()
                    }
                }

                val dStr = if (thrower == "None" && breaker == "None") {
                    "Run Out"
                } else if (thrower == "None") {
                    "Run Out ($breaker)"
                } else if (breaker == "None") {
                    "Run Out ($thrower)"
                } else {
                    "Run Out ($thrower / $breaker)"
                }
                
                val fielderForRecord = if (breaker != "None") breaker else if (thrower != "None") thrower else null
                val currentStriker = facingBatsman ?: striker
                if (currentStriker == null) {
                    Toast.makeText(this, "No batsman available", Toast.LENGTH_SHORT).show()
                } else {
                    commitWicket(outP, currentStriker, dStr, BallType.BYE, runs, true, fielderForRecord, 0, isStrikerEnd, dismissalType = DismissalType.RUN_OUT, primaryFielder = getPlayerFromCache(thrower), secondaryFielder = getPlayerFromCache(breaker))
                }
            }

            if (nonStriker == null) {
                performCommit(true)
            } else {
                showDynamicDialog {
                    setTitle("Which end did the Run Out Happened?")
                    setItems(arrayOf("Striker's End", "Non-Striker's End")) { _, end ->
                        performCommit(end == 0)
                    }
                    setCancelable(false)
                }
            }
        }

        val startFielderChain: (Player) -> Unit = { outP ->
            showFielderSelection("Fielder Involved (Thrower)?", true) { thrower ->
                val excludeList = if (thrower != "None") listOf(thrower) else emptyList()
                val allowNoneForBreaker = (thrower != "None")
                showFielderSelection("Fielder Involved (Stump Breaker)?", allowNoneForBreaker, excludeList) { breaker ->
                    onFielderSelected(outP, thrower, breaker)
                }
            }
        }

        if (nonStriker == null) {
            striker?.let { startFielderChain(it) }
        } else {
            showOutPlayerSelection("Who is Run Out?") { outP ->
                if (outP != null) {
                    startFielderChain(outP)
                }
            }
        }
    }

    private fun showObstructingFieldFlowForBye(runs: Int, facingBatsman: Player?) {
        val performCommit: (Player, Boolean) -> Unit = { outP, isStrikerEnd ->
            if (runs % 2 != 0) swapBatsmen()

            // Slot Correction
            if (nonStriker != null) {
                if (isStrikerEnd && outP == nonStriker) {
                    swapBatsmen()
                } else if (!isStrikerEnd && outP == striker) {
                    swapBatsmen()
                }
            }
            val currentStriker = facingBatsman ?: striker
            if (currentStriker == null) {
                Toast.makeText(this, "No batsman available", Toast.LENGTH_SHORT).show()
            } else {
                commitWicket(outP, currentStriker, "Obstructing the field", BallType.BYE, runs, false, null, 0, isStrikerEnd, dismissalType = DismissalType.OBSTRUCTING)
            }
        }

        if (nonStriker == null) {
            striker?.let { performCommit(it, true) }
        } else {
            showOutPlayerSelection("Which batsman Obstructed the field?") { outP ->
                if (outP == null) {
                    return@showOutPlayerSelection
                }
                showDynamicDialog {
                    setTitle("Which end did the Obstruction happened?")
                    setItems(arrayOf("Striker's End", "Non-Striker's End")) { _, end ->
                        performCommit(outP, end == 0)
                    }
                    setCancelable(false)
                }
            }
        }
    }

    override fun handleLegBye() {
        if (isOverCompleteDialogShowing || isOverTransitionPending) return
        if (pendingBatsmanReplacementEnd != null || striker?.isOut == true || (nonStriker != null && nonStriker!!.isOut)) return
        if (isRuleRunsOnBye) {
            showLegByesFlow()
        } else {
            Toast.makeText(this, "Leg-Byes are disabled", Toast.LENGTH_SHORT).show()
        }
    }

    private fun showLegByesFlow() {
        val originalStriker = striker
        val linearLayout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(50, 40, 50, 10)
        }
        
        val label = TextView(this).apply {
            text = "Runs on this Leg Byes?"
            textSize = 14f
            setPadding(0, 0, 0, 16)
        }
        linearLayout.addView(label)

        val btnRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
        }
        
        val dialogRef = arrayOfNulls<AlertDialog>(1)
        val fastRuns = intArrayOf(1, 2, 3, 4, 6)
        
        fastRuns.forEach { r ->
            val btn = MaterialButton(this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.0f).apply {
                    setMargins(4, 0, 4, 0)
                }
                text = r.toString()
                setPadding(0, 0, 0, 0)
                setOnClickListener {
                    dialogRef[0]?.dismiss()
                    showWicketOnLegByeDialog(r, originalStriker)
                }
            }
            btnRow.addView(btn)
        }
        linearLayout.addView(btnRow)

        val manualLabel = TextView(this).apply {
            text = "Manual Runs"
            textSize = 14f
            setPadding(0, 24, 0, 8)
        }
        linearLayout.addView(manualLabel)

        val etRuns = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_NUMBER
            hint = "Manual Runs"
        }
        linearLayout.addView(etRuns)

        dialogRef[0] = ThemeManager.createDynamicBuilder(this)
            .setTitle("Leg Byes")
            .setView(linearLayout)
            .setPositiveButton("Next", null)
            .setNegativeButton("Cancel", null)
            .create()
        
        dialogRef[0]?.show()
        dialogRef[0]?.let { ThemeManager.colorizeDialog(it) }

        dialogRef[0]?.getButton(AlertDialog.BUTTON_POSITIVE)?.setOnClickListener {
            val input = etRuns.text.toString()
            val r = if (input.isEmpty()) 0 else input.toIntOrNull() ?: 0
            if (r < 1) {
                etRuns.error = "Minimum 1 run required for Leg Byes"
            } else {
                dialogRef[0]?.dismiss()
                showWicketOnLegByeDialog(r, originalStriker)
            }
        }
    }

    private fun showWicketOnLegByeDialog(runs: Int, facingBatsman: Player?) {
        val options = arrayOf("None", "Run Out", "Obstructing the Field")
        showDynamicDialog {
            setTitle("Wickets on this Leg Bye?")
            setItems(options) { _, w ->
                when (w) {
                    0 -> playBallWithPlayer(runs, BallType.LEG_BYE, false, facingBatsman, null, 0)
                    1 -> showRunOutFlowForLegBye(runs, facingBatsman)
                    2 -> showObstructingFieldFlowForLegBye(runs, facingBatsman)
                }
            }
            setCancelable(false)
        }
    }

    private fun showRunOutFlowForLegBye(runs: Int, facingBatsman: Player?) {
        val onFielderSelected: (Player, String, String) -> Unit = { outP, thrower, breaker ->
            val performCommit: (Boolean) -> Unit = { isStrikerEnd ->
                if (runs % 2 != 0) swapBatsmen()

                // Slot Correction (only for 2-batter mode)
                if (nonStriker != null) {
                    if (isStrikerEnd && outP == nonStriker) {
                        swapBatsmen()
                    } else if (!isStrikerEnd && outP == striker) {
                        swapBatsmen()
                    }
                }

                val dStr = if (thrower == "None" && breaker == "None") {
                    "Run Out"
                } else if (thrower == "None") {
                    "Run Out ($breaker)"
                } else if (breaker == "None") {
                    "Run Out ($thrower)"
                } else {
                    "Run Out ($thrower / $breaker)"
                }
                
                val fielderForRecord = if (breaker != "None") breaker else if (thrower != "None") thrower else null
                val currentStriker = facingBatsman ?: striker
                if (currentStriker == null) {
                    Toast.makeText(this, "No batsman available", Toast.LENGTH_SHORT).show()
                } else {
                    commitWicket(outP, currentStriker, dStr, BallType.LEG_BYE, runs, true, fielderForRecord, 0, isStrikerEnd, dismissalType = DismissalType.RUN_OUT, primaryFielder = getPlayerFromCache(thrower), secondaryFielder = getPlayerFromCache(breaker))
                }
            }

            if (nonStriker == null) {
                performCommit(true)
            } else {
                showDynamicDialog {
                    setTitle("Which end the Run Out Happened?")
                    setItems(arrayOf("Striker's End", "Non-Striker's End")) { _, end ->
                        performCommit(end == 0)
                    }
                    setCancelable(false)
                }
            }
        }

        val startFielderChain: (Player) -> Unit = { outP ->
            showFielderSelection("Fielder Involved (Thrower)?", true) { thrower ->
                val excludeList = if (thrower != "None") listOf(thrower) else emptyList()
                val allowNoneForBreaker = (thrower != "None")
                showFielderSelection("Fielder Involved (Stump Breaker)?", allowNoneForBreaker, excludeList) { breaker ->
                    onFielderSelected(outP, thrower, breaker)
                }
            }
        }

        if (nonStriker == null) {
            striker?.let { startFielderChain(it) }
        } else {
            showOutPlayerSelection("Who is Run Out?") { outP ->
                if (outP != null) {
                    startFielderChain(outP)
                }
            }
        }
    }

    private fun showObstructingFieldFlowForLegBye(runs: Int, facingBatsman: Player?) {
        val performCommit: (Player, Boolean) -> Unit = { outP, isStrikerEnd ->
            if (runs % 2 != 0) swapBatsmen()

            // Slot Correction
            if (nonStriker != null) {
                if (isStrikerEnd && outP == nonStriker) {
                    swapBatsmen()
                } else if (!isStrikerEnd && outP == striker) {
                    swapBatsmen()
                }
            }
            val currentStriker = facingBatsman ?: striker
            if (currentStriker == null) {
                Toast.makeText(this, "No batsman available", Toast.LENGTH_SHORT).show()
            } else {
                commitWicket(outP, currentStriker, "Obstructing the field", BallType.LEG_BYE, runs, false, null, 0, isStrikerEnd, dismissalType = DismissalType.OBSTRUCTING)
            }
        }

        if (nonStriker == null) {
            striker?.let { performCommit(it, true) }
        } else {
            showOutPlayerSelection("Which batsman Obstructed the field?") { outP ->
                if (outP == null) {
                    return@showOutPlayerSelection
                }
                showDynamicDialog {
                    setTitle("Which end did the Obstruction happened?")
                    setItems(arrayOf("Striker's End", "Non-Striker's End")) { _, end ->
                        performCommit(outP, end == 0)
                    }
                    setCancelable(false)
                }
            }
        }
    }

    override fun handleOverthrow() {
        if (isOverCompleteDialogShowing || isOverTransitionPending) return
        if (pendingBatsmanReplacementEnd != null || striker?.isOut == true || (nonStriker != null && nonStriker!!.isOut)) return
        val innings = match?.currentInnings
        if (innings == null) {
            Toast.makeText(this, "Match not started", Toast.LENGTH_SHORT).show()
            return
        }
        //Standalone recording for overthrows - no pre-recorded ball required
        showOverthrowStep1Dialog()
    }

    private fun showOverthrowStep1Dialog() {
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(64, 24, 64, 24)
        }

        val btnRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.CENTER
        }
        val dialogRef = arrayOfNulls<AlertDialog>(1)
        val fastRuns = intArrayOf(0, 1, 2, 3)
        fastRuns.forEach { r ->
            val btn = MaterialButton(this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
                layoutParams = LinearLayout.LayoutParams(0, 130, 1.0f).apply { setMargins(6, 0, 6, 0) }
                text = r.toString()
                cornerRadius = 65
                setOnClickListener {
                    dialogRef[0]?.dismiss()
                    showOverthrowStep2Dialog(r)
                }
            }
            btnRow.addView(btn)
        }
        container.addView(btnRow)

        val etRuns = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_NUMBER
            hint = "Manual Runs"
            setPadding(0, 32, 0, 12)
        }
        container.addView(etRuns)

        // Unified Custom Title for Step 1
        val tvTitle = TextView(this).apply {
            text = "Runs completed before throw?"
            textSize = 20f
            setTypeface(null, Typeface.BOLD)
            setPadding(64, 48, 64, 0)
            setTextColor(ThemeManager.getThemeColor(this@MainActivity, com.google.android.material.R.attr.colorOnSurface))
        }

        dialogRef[0] = ThemeManager.createDynamicBuilder(this)
            .setCustomTitle(tvTitle)
            .setView(container)
            .setPositiveButton("Next") { _, _ ->
                val r = etRuns.text.toString().toIntOrNull() ?: 0
                showOverthrowStep2Dialog(r)
            }
            .setNegativeButton("Cancel", null)
            .create()
        dialogRef[0]?.show()
        dialogRef[0]?.let { ThemeManager.colorizeDialog(it) }
    }

    private fun showOverthrowStep2Dialog(beforeRuns: Int) {
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(64, 24, 64, 24)
        }

        val btnRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.CENTER
        }
        val dialogRef = arrayOfNulls<AlertDialog>(1)
        val fastRuns = intArrayOf(1, 2, 3, 4)
        fastRuns.forEach { r ->
            val btn = MaterialButton(this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
                layoutParams = LinearLayout.LayoutParams(0, 130, 1.0f).apply { setMargins(6, 0, 6, 0) }
                text = r.toString()
                cornerRadius = 65
                setOnClickListener {
                    dialogRef[0]?.dismiss()
                    applyOverthrowLogic(beforeRuns, r)
                }
            }
            btnRow.addView(btn)
        }
        container.addView(btnRow)

        val etRuns = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_NUMBER
            hint = "Manual Runs"
            setPadding(0, 32, 0, 12)
        }
        container.addView(etRuns)

        // Unified Custom Title for Step 2
        val tvTitle = TextView(this).apply {
            text = "Runs resulting from overthrow?"
            textSize = 20f
            setTypeface(null, Typeface.BOLD)
            setPadding(64, 48, 64, 0)
            setTextColor(ThemeManager.getThemeColor(this@MainActivity, com.google.android.material.R.attr.colorOnSurface))
        }

        dialogRef[0] = ThemeManager.createDynamicBuilder(this)
            .setCustomTitle(tvTitle)
            .setView(container)
            .setPositiveButton("Apply") { _, _ ->
                val r = etRuns.text.toString().toIntOrNull() ?: 0
                applyOverthrowLogic(beforeRuns, r)
            }
            .setNegativeButton("Cancel", null)
            .create()
        dialogRef[0]?.show()
        dialogRef[0]?.let { ThemeManager.colorizeDialog(it) }
    }

    private fun applyOverthrowLogic(before: Int, after: Int) {
        val totalNewRuns = before + after
        if (totalNewRuns == 0 && after == 0) return 

        if (totalNewRuns > 10) {
            Toast.makeText(this, "High run count entered: $totalNewRuns. Please verify.", Toast.LENGTH_SHORT).show()
        }

        // Record a NEW legal delivery with overthrowRuns and isBoundary = false
        playBallWithPlayer(totalNewRuns, BallType.NORMAL, false, null, null, totalNewRuns, isBoundary = false, overthrowRuns = after)
        
        // Update the commentary entry that was just created by playBall to include breakdown
        if (commentary.isNotEmpty()) {
            val entry = commentary[0]
            if (entry?.type == "BALL") {
                entry.text = "${entry.text} (incl. $after overthrows)"
            }
        }
        
        saveMatchToDatabase(isFinished, isAbandoned, isLive = true)
    }


    override fun handleWicketFlow() {
        if (isOverCompleteDialogShowing || isOverTransitionPending) return
        if (pendingBatsmanReplacementEnd != null || striker?.isOut == true || (nonStriker != null && nonStriker!!.isOut)) return
        val bowlingTeam = getActiveBowlingNames()
        val bowlerName = bowler?.name ?: ""
        val hasEligibleKeepers = bowlingTeam?.filterNotNull()?.any { it != bowlerName } == true

        val items = if (isFreeHitActive) {
            arrayOf("Run Out", "Obstructing the Field")
        } else {
            val list = mutableListOf(
                "Bowled Out", 
                "Caught Out", 
                "Run Out", 
                "Hit Out of The Ground"
            )
            if (hasEligibleKeepers) {
                list.add("Stumped")
            }
            list.addAll(listOf("LBW", "Hit Wicket", "Obstructing the Field"))
            list.toTypedArray()
        }

        showDynamicDialog {
            setTitle("Wicket Type")
            setItems(items) { d, w ->
                val type = items[w]
                val bName = bowler?.name ?: "Bowler"
                when (type) {
                    "Bowled Out" -> commitWicket(striker, striker, "b $bName", dismissalType = DismissalType.BOWLED)
                    "Caught Out" -> showFielderSelection("Who caught it?", false) { fielder ->
                        val dStr = if (fielder == bName) "c & b $bName" else "c $fielder b $bName"
                        commitWicket(striker, striker, dStr, fielder = fielder, dismissalType = DismissalType.CAUGHT, primaryFielder = getPlayerFromCache(fielder))
                    }
                    "Run Out" -> showRunOutFlow()
                    "Hit Out of The Ground" -> commitWicket(striker, striker, "Hit Out Of The Ground b $bName", dismissalType = DismissalType.HIT_OUT_OF_GROUND)
                    "Stumped" -> showFielderSelection("Who is the Wicketkeeper?", false, exclude = listOfNotNull(bowler?.name)) { keeper ->
                        commitWicket(striker, striker, "st $keeper b $bName", fielder = keeper, dismissalType = DismissalType.STUMPED, primaryFielder = getPlayerFromCache(keeper))
                    }
                    "LBW" -> commitWicket(striker, striker, "LBW b $bName", dismissalType = DismissalType.LBW)
                    "Hit Wicket" -> commitWicket(striker, striker, "Hit Wicket b $bName", dismissalType = DismissalType.HIT_WICKET)
                    "Obstructing the Field", -> showObstructingFieldFlow()
                }
            }
            setNegativeButton("Cancel", null)
            setCancelable(true)
        }
    }

    private fun showRunOutFlow() {
        if (!isRuleRunsOnBye) {
            showRunOutRunsInput("Off Bat", BallType.NORMAL)
            return
        }

        val options = arrayOf("Off Bat", "Byes", "Leg-Byes")
        showDynamicDialog {
            setTitle("Runs From?")
            setItems(options) { _, w ->
                val bt = when (options[w]) {
                    "Leg-Byes" -> BallType.LEG_BYE
                    "Byes" -> BallType.BYE
                    else -> BallType.NORMAL
                }
                showRunOutRunsInput(options[w], bt)
            }
        }
    }

    private fun showRunOutRunsInput(runType: String, bt: BallType) {
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(64, 32, 64, 32)
        }

        val btnRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = 32 }
        }

        val dialogRef = arrayOfNulls<AlertDialog>(1)
        val quickRuns = if (runType == "Off Bat") {
            intArrayOf(0, 1, 2, 3, 4)
        } else {
            intArrayOf(1, 2, 3, 4)
        }
        
        quickRuns.forEach { r ->
            val btn = MaterialButton(this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
                layoutParams = LinearLayout.LayoutParams(0, 130, 1.0f).apply {
                    setMargins(6, 0, 6, 0)
                }
                text = r.toString()
                cornerRadius = 65
                setPadding(0, 0, 0, 0)
                setOnClickListener {
                    dialogRef[0]?.dismiss()
                    processRunOutWithRuns(r, bt)
                }
            }
            btnRow.addView(btn)
        }
        container.addView(btnRow)

        val manualLabel = TextView(this).apply {
            text = "Or Manual runs ran"
            textSize = 14f
            setPadding(0, 8, 0, 8)
        }
        container.addView(manualLabel)

        val etRuns = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_NUMBER
            hint = "Or Manual runs ran"
        }
        container.addView(etRuns)

        dialogRef[0] = ThemeManager.createDynamicBuilder(this)
            .setTitle("Runs $runType before Run Out?")
            .setView(container)
            .setPositiveButton("Next", null)
            .setNegativeButton("Cancel", null)
            .create()
        
        dialogRef[0]?.show()
        dialogRef[0]?.let { ThemeManager.colorizeDialog(it) }

        dialogRef[0]?.getButton(AlertDialog.BUTTON_POSITIVE)?.setOnClickListener {
            val runs = etRuns.text.toString().toIntOrNull() ?: 0
            if ((runType == "Byes" || runType == "Leg-Byes") && runs < 1) {
                etRuns.error = "Minimum 1 run required for $runType"
            } else {
                dialogRef[0]?.dismiss()
                processRunOutWithRuns(runs, bt)
            }
        }
    }

    private fun processRunOutWithRuns(runs: Int, bt: BallType) {
        val originalStriker = striker

        val onFielderSelected: (Player, String, String) -> Unit = { outP, thrower, breaker ->
            val performCommit: (Boolean) -> Unit = { isStrikerEnd ->
                if (runs % 2 != 0) swapBatsmen()

                // Slot Correction (only for 2-batter mode)
                if (nonStriker != null) {
                    if (isStrikerEnd && outP == nonStriker) {
                        swapBatsmen()
                    } else if (!isStrikerEnd && outP == striker) {
                        swapBatsmen()
                    }
                }

                val dStr = when {
                    thrower == "None" && breaker == "None" -> "Run Out"
                    thrower == "None" -> "Run Out($breaker)"
                    breaker == "None" -> "Run Out($thrower)"
                    else -> "Run Out($thrower/$breaker)"
                }
                val fielderForRecord = when {
                    breaker != "None" && thrower != "None" -> "$thrower / $breaker"
                    breaker != "None" -> breaker
                    thrower != "None" -> thrower
                    else -> null
                }
                val manualBat = if (bt == BallType.NORMAL) runs else 0
                commitWicket(outP, originalStriker, dStr, bt, runs, true, fielderForRecord, manualBat, isStrikerEnd, dismissalType = DismissalType.RUN_OUT, primaryFielder = getPlayerFromCache(thrower), secondaryFielder = getPlayerFromCache(breaker))
            }

            if (nonStriker == null) {
                // Single batter mode: auto-select Striker's end
                performCommit(true)
            } else {
                showDynamicDialog {
                    setTitle("Which end did the run out happen?")
                    setItems(arrayOf("Striker's End", "Non-Striker's End")) { _, end ->
                        performCommit(end == 0)
                    }
                    setCancelable(false)
                }
            }
        }

        val startFielderChain: (Player) -> Unit = { outP ->
            showFielderSelection("Fielder Involved (Thrower)?", true) { thrower ->
                val excludeList = if (thrower != "None") listOf(thrower) else emptyList()
                val allowNoneForBreaker = (thrower != "None")
                showFielderSelection("Fielder Involved (Stump Breaker)?", allowNoneForBreaker, excludeList) { breaker ->
                    onFielderSelected(outP, thrower, breaker)
                }
            }
        }

        if (nonStriker == null) {
            // Single batter mode: Striker is the only one who can be out
            striker?.let { startFielderChain(it) }
        } else {
            showOutPlayerSelection("Who is Run Out?") { outP ->
                if (outP != null) startFielderChain(outP)
            }
        }
    }

    private fun showObstructingFieldFlow() {
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(64, 32, 64, 32)
        }

        val btnRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = 32 }
        }

        val dialogRef = arrayOfNulls<AlertDialog>(1)
        val quickRuns = intArrayOf(0, 1, 2, 3, 4)
        
        quickRuns.forEach { r ->
            val btn = MaterialButton(this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
                layoutParams = LinearLayout.LayoutParams(0, 130, 1.0f).apply {
                    setMargins(6, 0, 6, 0)
                }
                text = r.toString()
                cornerRadius = 65
                setPadding(0, 0, 0, 0)
                setOnClickListener {
                    dialogRef[0]?.dismiss()
                    processObstructingFieldWithRuns(r)
                }
            }
            btnRow.addView(btn)
        }
        container.addView(btnRow)

        val manualLabel = TextView(this).apply {
            text = "Or Manual runs ran"
            textSize = 14f
            setPadding(0, 8, 0, 8)
        }
        container.addView(manualLabel)

        val etRuns = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_NUMBER
            setText("0")
            hint = "Or Manual runs ran"
        }
        container.addView(etRuns)

        dialogRef[0] = ThemeManager.createDynamicBuilder(this)
            .setTitle("Runs completed before obstruction?")
            .setView(container)
            .setPositiveButton("Apply") { _, _ ->
                val runs = etRuns.text.toString().toIntOrNull() ?: 0
                processObstructingFieldWithRuns(runs)
            }
            .setNegativeButton("Cancel", null)
            .create()
        
        dialogRef[0]?.show()
        dialogRef[0]?.let { ThemeManager.colorizeDialog(it) }
    }

    private fun processObstructingFieldWithRuns(runs: Int) {
        val originalStriker = striker

        if (nonStriker == null) {
            // Single batter mode: Striker is the only one who can be out at Striker's End
            striker?.let { outP ->
                if (runs % 2 != 0) swapBatsmen()
                commitWicket(outP, originalStriker, "Obstructed the field", BallType.NORMAL, runs, false, null, runs, true, dismissalType = DismissalType.OBSTRUCTING)
            }
        } else {
            showOutPlayerSelection("Who obstructed the field?") { outP ->
                if (outP == null) return@showOutPlayerSelection
                showDynamicDialog {
                    setTitle("Which end did the obstruction happen?")
                    setItems(arrayOf("Striker's End", "Non-Striker's End")) { _, end ->
                        val isStrikerEnd = (end == 0)
                        
                        if (runs % 2 != 0) swapBatsmen()

                        // Slot Correction
                        if (isStrikerEnd && outP == nonStriker) {
                            swapBatsmen()
                        } else if (!isStrikerEnd && outP == striker) {
                            swapBatsmen()
                        }
                        
                        commitWicket(outP, originalStriker, "Obstructed the field", BallType.NORMAL, runs, false, null, runs, isStrikerEnd, dismissalType = DismissalType.OBSTRUCTING)
                    }
                    setCancelable(false)
                }
            }
        }
    }

    private fun commitWicket(
        p: Player?,
        facingBatsman: Player?,
        type: String, // Kept for legacy display string 
        bt: BallType = BallType.NORMAL,
        runs: Int = 0,
        isRO: Boolean = false,
        fielder: String? = null,
        batRuns: Int = 0,
        isStrikerReplacingOverride: Boolean? = null,
        dismissalType: DismissalType = DismissalType.OTHER,
        primaryFielder: Player? = null,
        secondaryFielder: Player? = null,
        byeRuns: Int = 0,
        legByeRuns: Int = 0
    ) {
        if (p == null) return
        val currentBowler = bowler
        if (currentBowler == null) {
            Toast.makeText(this, "Please select a bowler first", Toast.LENGTH_SHORT).show()
            val bowlingTeam = getActiveBowlingNames()
            if (bowlingTeam != null && bowlingTeam.filterNotNull().size > 1) {
                showBowlerSelectionDialog(null, false)
            }
            return
        }
        
        p.isOut = true
        p.dismissalInfo = type
        if (dismissalType.isBowlerWicket) {
            currentBowler.wicketsTaken = currentBowler.wicketsTaken + 1
        }
        
        val wd = WicketDetail(
            dismissedPlayerId = p.id!!,
            dismissalType = dismissalType,
            bowlerId = currentBowler.id,
            primaryFielderId = primaryFielder?.id,
            secondaryFielderId = secondaryFielder?.id,
            runsCompleted = runs,
            isStrikerEnd = isStrikerReplacingOverride ?: true
        )
        
        playBallWithPlayer(runs, bt, true, facingBatsman, fielder, batRuns, p, isStrikerReplacingOverride, wd, byeRuns = byeRuns, legByeRuns = legByeRuns, isBoundary = false)
    }

    private fun showRunOutFlowOnWide(wideRuns: Int, facingBatsman: Player?) {
        val onFielderSelected: (Player, String, String) -> Unit = { outP, thrower, breaker ->
            val performCommit: (Boolean) -> Unit = { isStrikerEnd ->
                val widePenalty = if (isRuleRunsOnWide) 1 else 0
                val runsRan = (wideRuns - widePenalty).coerceAtLeast(0)
                if (runsRan % 2 != 0) swapBatsmen()

                // Slot Correction (only for 2-batter mode)
                if (nonStriker != null) {
                    if (isStrikerEnd && outP == nonStriker) {
                        swapBatsmen()
                    } else if (!isStrikerEnd && outP == striker) {
                        swapBatsmen()
                    }
                }

                val fielder = when {
                    thrower == "None" && breaker == "None" -> "Fielder"
                    thrower != "None" && breaker == "None" -> thrower
                    thrower == "None" && breaker != "None" -> breaker
                    thrower == breaker -> thrower
                    else -> "$thrower / $breaker"
                }
                
                outP.isOut = true
                outP.dismissalInfo = "Run Out ($fielder)"
                
                val wd = WicketDetail(
                    dismissedPlayerId = outP.id!!,
                    dismissalType = DismissalType.RUN_OUT,
                    bowlerId = bowler?.id,
                    primaryFielderId = getPlayerFromCache(thrower)?.id,
                    secondaryFielderId = getPlayerFromCache(breaker)?.id,
                    runsCompleted = wideRuns,
                    isStrikerEnd = isStrikerEnd
                )
                
                playBallWithPlayer(wideRuns, BallType.WIDE, true, facingBatsman, fielder, 0, outP, isStrikerEnd, wd)
            }

            if (nonStriker == null) {
                performCommit(true)
            } else {
                showDynamicDialog {
                    setTitle("Which end did the Run Out happen?")
                    setItems(arrayOf("Striker's End", "Non-Striker's End")) { _, endIdx ->
                        performCommit(endIdx == 0)
                    }
                    setCancelable(false)
                }
            }
        }

        val startFielderChain: (Player) -> Unit = { outP ->
            showFielderSelection("Fielder Involved (Thrower)", true) { thrower ->
                val excludeList = if (thrower != "None") listOf(thrower) else emptyList()
                val allowNoneForBreaker = (thrower != "None")
                showFielderSelection("Fielder Involved (Stump Breaker)", allowNoneForBreaker, excludeList) { breaker ->
                    onFielderSelected(outP, thrower, breaker)
                }
            }
        }

        if (nonStriker == null) {
            striker?.let { startFielderChain(it) }
        } else {
            showOutPlayerSelection("Who is Run Out?") { outP ->
                if (outP != null) startFielderChain(outP)
            }
        }
    }

    private fun showObstructingFieldFlowOnWide(wideRuns: Int, facingBatsman: Player?) {
        val performCommit: (Player, Boolean) -> Unit = { outP, isStrikerEnd ->
            val widePenalty = if (isRuleRunsOnWide) 1 else 0
            val runsRan = (wideRuns - widePenalty).coerceAtLeast(0)
            if (runsRan % 2 != 0) swapBatsmen()

            // Slot Correction
            if (nonStriker != null) {
                if (isStrikerEnd && outP == nonStriker) {
                    swapBatsmen()
                } else if (!isStrikerEnd && outP == striker) {
                    swapBatsmen()
                }
            }
            commitWicket(
                outP, facingBatsman, "Obstructed The Field", BallType.WIDE, wideRuns,
                isStrikerReplacingOverride = isStrikerEnd,
                dismissalType = DismissalType.OBSTRUCTING
            )
        }

        if (nonStriker == null) {
            striker?.let { performCommit(it, true) }
        } else {
            showOutPlayerSelection("Who obstructed the field?") { outP ->
                if (outP == null) return@showOutPlayerSelection
                showDynamicDialog {
                    setTitle("Which End Did the Obstruction happen?")
                    setItems(arrayOf("Striker's End", "Non-Striker's End")) { _, endIdx ->
                        performCommit(outP, endIdx == 0)
                    }
                    setCancelable(false)
                }
            }
        }
    }

    private fun showRunOutFlowOnNoBall(
        totalRuns: Int,
        batRuns: Int,
        facingBatsman: Player?,
        byeRuns: Int = 0,
        legByeRuns: Int = 0,
        runsRan: Int = 0
    ) {
        val onFielderSelected: (Player, String, String) -> Unit = { outP, thrower, breaker ->
            val performCommit: (Boolean) -> Unit = { isStrikerEnd ->
                if (runsRan % 2 != 0) swapBatsmen()

                // Slot Correction (only for 2-batter mode)
                if (nonStriker != null) {
                    if (isStrikerEnd && outP == nonStriker) {
                        swapBatsmen()
                    } else if (!isStrikerEnd && outP == striker) {
                        swapBatsmen()
                    }
                }

                val dStr = if (thrower == "None" && breaker == "None") {
                    "run out"
                } else if (thrower == "None") {
                    "run out ($breaker)"
                } else if (breaker == "None") {
                    "run out ($thrower)"
                } else {
                    "run out ($thrower/$breaker)"
                }
                
                val fielderForRecord = if (breaker != "None") breaker else if (thrower != "None") thrower else null
                commitWicket(
                    outP, facingBatsman, dStr, BallType.NO_BALL, totalRuns, true, fielderForRecord,
                    batRuns, isStrikerEnd, dismissalType = DismissalType.RUN_OUT,
                    primaryFielder = getPlayerFromCache(thrower), secondaryFielder = getPlayerFromCache(breaker),
                    byeRuns = byeRuns, legByeRuns = legByeRuns
                )
            }

            if (nonStriker == null) {
                performCommit(true)
            } else {
                showDynamicDialog {
                    setTitle("Which end did the run out happen?")
                    setItems(arrayOf("Striker's End", "Non-Striker's End")) { _, end ->
                        performCommit(end == 0)
                    }
                    setCancelable(false)
                }
            }
        }

        val startFielderChain: (Player) -> Unit = { outP ->
            showFielderSelection("Fielder Involved (Thrower)?", true) { thrower ->
                val excludeList = if (thrower != "None") listOf(thrower) else emptyList()
                val allowNoneForBreaker = (thrower != "None")
                showFielderSelection("Fielder Involved (Stump Breaker)?", allowNoneForBreaker, excludeList) { breaker ->
                    onFielderSelected(outP, thrower, breaker)
                }
            }
        }

        if (nonStriker == null) {
            striker?.let { startFielderChain(it) }
        } else {
            showOutPlayerSelection("Who is Run Out?") { outP ->
                if (outP != null) startFielderChain(outP)
            }
        }
    }

    private fun showObstructingFieldFlowOnNoBall(
        totalRuns: Int,
        batRuns: Int,
        facingBatsman: Player?,
        byeRuns: Int = 0,
        legByeRuns: Int = 0,
        runsRan: Int = 0
    ) {
        val performCommit: (Player, Boolean) -> Unit = { outP, isStrikerEnd ->
            if (runsRan % 2 != 0) swapBatsmen()

            // Slot Correction
            if (nonStriker != null) {
                if (isStrikerEnd && outP == nonStriker) {
                    swapBatsmen()
                } else if (!isStrikerEnd && outP == striker) {
                    swapBatsmen()
                }
            }
            commitWicket(
                outP, facingBatsman, "Obstructing Field", BallType.NO_BALL, totalRuns, false, null,
                batRuns, isStrikerEnd, dismissalType = DismissalType.OBSTRUCTING,
                byeRuns = byeRuns, legByeRuns = legByeRuns
            )
        }

        if (nonStriker == null) {
            striker?.let { performCommit(it, true) }
        } else {
            showOutPlayerSelection("Who obstructed the field?") { outP ->
                if (outP == null) return@showOutPlayerSelection
                showDynamicDialog {
                    setTitle("Which end did the obstruction happen?")
                    setItems(arrayOf("Striker's End", "Non-Striker's End")) { _, end ->
                        performCommit(outP, end == 0)
                    }
                    setCancelable(false)
                }
            }
        }
    }


    private fun promptRunsAndOutPlayer(title: String, bt: BallType, callback: (Int, Player, String) -> Unit) {
        val input = EditText(this)
        input.inputType = InputType.TYPE_CLASS_NUMBER
        input.setText("0")

        showDynamicDialog {
            setTitle("Runs completed before out?")
            setView(input)
            setPositiveButton("Next") { d, w ->
                val runs = input.text.toString().toIntOrNull() ?: 0
                showOutPlayerSelection("Who is out?") { outP ->
                    if (outP == null) return@showOutPlayerSelection
                    showFielderSelection("Fielder?", true) { fielder ->
                        callback(runs, outP, fielder)
                    }
                }
            }
        }
    }

    private fun showOutPlayerSelection(title: String, callback: (Player?) -> Unit) {
        val activePlayers = listOfNotNull(striker, nonStriker)
        if (activePlayers.isEmpty()) {
            callback(null)
            return
        }

        val items = activePlayers.map { p ->
            val role = if (p == striker) "(Striker)" else "(Non-Striker)"
            "${p.name} $role"
        }.toTypedArray()

        showDynamicDialog {
            setTitle(title)
            setItems(items) { _, w ->
                callback(activePlayers[w])
            }
        }
    }

    private fun showFielderSelection(title: String, allowNone: Boolean, exclude: List<String> = emptyList(), callback: (String) -> Unit) {
        val bowlingTeam = getActiveBowlingNames()
        val names = ArrayList<String>()
        if (allowNone) {
            names.add("None")
        }
        bowlingTeam?.filterNotNull()?.let { allNames ->
            names.addAll(allNames.filter { it !in exclude })
        }

        if (names.isEmpty()) {
            Toast.makeText(this, "No eligible fielders/wicketkeeper available", Toast.LENGTH_SHORT).show()
            return
        }

        val array = names.toTypedArray()

        showDynamicDialog {
            setTitle(title)
            setItems(array) { d, w -> callback(array[w]) }
            setNegativeButton("Cancel", null)
            setCancelable(true)
        }
    }

    override fun showBatsmanSelectionDialog(isStrikerReplacing: Boolean) {
        pendingBatsmanReplacementEnd = isStrikerReplacing
        viewModel?.pendingBatsmanReplacementEnd = isStrikerReplacing

        val battingTeam = getActiveBattingNames()
        val otherPartnerName = if (isStrikerReplacing) nonStriker?.name else striker?.name
        val isSuperOver = SuperOverHelper.state.isSuperOverActive

        val available = battingTeam?.mapNotNull { it?.trim() }?.filter { name ->
            val p = getPlayerFromCache(name)
            val soPlayer = if (isSuperOver) SuperOverHelper.state.superOverPlayerStats[name.lowercase()] else null
            val isOutInSuperOver = isSuperOver && (SuperOverHelper.isBatterDismissedInSuperOver(name) || soPlayer?.isOut == true)
            val isOutInMatch = !isSuperOver && (p?.isOut == true)
            (p != null || soPlayer != null) && !isOutInSuperOver && !isOutInMatch && name != otherPartnerName
        } ?: emptyList()

        if (available.isEmpty()) {
            val allowLastManStand = !isSuperOver || ruleEveryPlayerBats
            if (allowLastManStand) {
                // Handle "Last Man Stand" transition
                val lastBatter = if (isStrikerReplacing && nonStriker != null && !nonStriker!!.isOut) {
                    striker = nonStriker
                    nonStriker = null
                    striker
                } else if (!isStrikerReplacing && striker != null && !striker!!.isOut) {
                    nonStriker = null
                    striker
                } else null

                if (lastBatter != null) {
                    pendingBatsmanReplacementEnd = null
                    viewModel?.pendingBatsmanReplacementEnd = null
                    activeBatsmanSelectionDialog = null
                    SuperOverHelper.syncActivePlayersFromActivity(this)

                    val innings = match?.currentInnings
                    if (innings != null) {
                        val lastMsg = "${lastBatter.name} is the last Batter Standing"
                        val ballLabel = if (isSuperOver) "Ball ${innings.legalBalls.coerceAtLeast(1)}" else innings.oversDisplay
                        innings.addCommentary(ballLabel, lastMsg, null, "FACT")
                        innings.commentary.firstOrNull()?.let { commentary.add(0, it) }
                    }
                    updateUI()
                    saveMatchToDatabase(isFinished, isAbandoned, isLive = true)
                    resumePendingOverTransitionIfNeeded()
                    return
                }
            }

            pendingBatsmanReplacementEnd = null
            viewModel?.pendingBatsmanReplacementEnd = null
            activeBatsmanSelectionDialog = null

            Toast.makeText(this, "No more batsmen available", Toast.LENGTH_SHORT).show()
            resumePendingOverTransitionIfNeeded()
            return
        }

        val options = ArrayList(available)
        // Add "None" if we have a partner at the crease OR if we are picking a non-striker
        val hasPartnerAtCrease = if (isStrikerReplacing) (nonStriker != null && !nonStriker!!.isOut) else (striker != null && !striker!!.isOut)
        val canPlayAlone = (!isStrikerReplacing || hasPartnerAtCrease) && (!isSuperOver || ruleEveryPlayerBats)
        
        if (canPlayAlone) {
            options.add(0, "None (Play Alone)")
        }

        val array = options.toTypedArray()

        activeBatsmanSelectionDialog?.dismiss()
        val dialog = showDynamicDialog {
            setTitle(if (isStrikerReplacing) "Select Striker" else "Select Non-Striker")
            setItems(array) { d, w ->
                pendingBatsmanReplacementEnd = null
                viewModel?.pendingBatsmanReplacementEnd = null
                activeBatsmanSelectionDialog = null
                val selection = array[w]
                if (selection == "None (Play Alone)") {
                    val oldBatter = if (isStrikerReplacing) striker else nonStriker
                    if (oldBatter != null && oldBatter.entryTime > 0L) {
                        val elapsedMs = System.currentTimeMillis() - oldBatter.entryTime
                        val secsToAdd = (elapsedMs / 1000).toInt()
                        if (secsToAdd > 0) {
                            oldBatter.minutesPlayed += secsToAdd
                        }
                        oldBatter.entryTime = 0L
                    }

                    val lastBatter = if (isStrikerReplacing) {
                        striker = nonStriker
                        nonStriker = null
                        striker
                    } else {
                        nonStriker = null
                        striker
                    }
                    SuperOverHelper.syncActivePlayersFromActivity(this@MainActivity)
                    if (lastBatter != null) {
                        val innings = match?.currentInnings
                        if (innings != null) {
                            val lastMsg = "${lastBatter.name} is the last Batter Standing"
                            val ballLabel = if (isSuperOver) "Ball ${innings.legalBalls.coerceAtLeast(1)}" else innings.oversDisplay
                            innings.addCommentary(ballLabel, lastMsg, null, "FACT")
                            innings.commentary.firstOrNull()?.let { commentary.add(0, it) }
                        }
                    }
                } else {
                    val p = if (SuperOverHelper.state.isSuperOverActive) {
                        SuperOverHelper.getOrCreateSuperOverPlayer(this@MainActivity, selection)
                    } else {
                        getPlayerFromCache(selection)
                    }
                    if (p != null) {
                        val oldBatter = if (isStrikerReplacing) striker else nonStriker
                        if (oldBatter != null && (oldBatter == p || oldBatter.name.equals(p.name, ignoreCase = true))) {
                            if (p.entryTime == 0L && !p.isOut) {
                                p.entryTime = System.currentTimeMillis()
                            }
                            resumePendingOverTransitionIfNeeded()
                            return@setItems
                        }

                        val isMidInningsReplacement = oldBatter != null && !oldBatter.isOut && oldBatter.name != p.name

                        if (oldBatter != null && oldBatter.entryTime > 0L) {
                            val elapsedMs = System.currentTimeMillis() - oldBatter.entryTime
                            val secsToAdd = (elapsedMs / 1000).toInt()
                            if (secsToAdd > 0) {
                                oldBatter.minutesPlayed += secsToAdd
                            }
                            oldBatter.entryTime = 0L
                        }

                        if (p.dismissalInfo == "retired hurt") {
                            match?.currentInnings?.playerReturned(p)
                            p.dismissalInfo = "not out"
                        }
                        p.entryTime = System.currentTimeMillis()
                        if (isStrikerReplacing) {
                            striker = p
                        } else {
                            nonStriker = p
                        }
                        SuperOverHelper.syncActivePlayersFromActivity(this@MainActivity)

                        // Add commentary for batsman entry or replacement
                        val innings = match?.currentInnings
                        if (innings != null) {
                            val roleStr = if (isStrikerReplacing) "a Striker" else "a Non-Striker"

                            fun formatBatterStats(player: Player): String {
                                val fours = player.fours
                                val sixes = player.sixes
                                val boundaryStr = when {
                                    fours > 0 && sixes > 0 -> "[4s-$fours, 6s-$sixes]"
                                    fours > 0 && sixes == 0 -> "[4s-$fours]"
                                    fours == 0 && sixes > 0 -> "[6s-$sixes]"
                                    else -> ""
                                }
                                return "${player.runsScored}(${player.ballsFaced})$boundaryStr"
                            }

                            val entryMsg = if (isMidInningsReplacement && oldBatter != null) {
                                val oldStats = formatBatterStats(oldBatter)
                                if (p.ballsFaced > 0) {
                                    val newStats = formatBatterStats(p)
                                    "${p.name} $newStats Replacing ${oldBatter.name} $oldStats as $roleStr"
                                } else {
                                    "${p.name}, comes to the crease, Replacing ${oldBatter.name} $oldStats as $roleStr"
                                }
                            } else {
                                if (p.ballsFaced > 0) {
                                    val newStats = formatBatterStats(p)
                                    "${p.name} $newStats comes to the crease"
                                } else {
                                    "${p.name} comes to the crease"
                                }
                            }

                            val entryOverStr = if (SuperOverHelper.state.isSuperOverActive) {
                                "Ball ${innings.legalBalls}"
                            } else {
                                innings.oversDisplay
                            }
                            innings.addCommentary(entryOverStr, entryMsg, null, "FACT")
                            innings.commentary.firstOrNull()?.let { commentary.add(0, it) }
                        }
                    }
                }
                SuperOverHelper.syncActivePlayersFromActivity(this@MainActivity)
                updateUI()
                saveMatchToDatabase(isFinished, isAbandoned, isLive = true)
                resumePendingOverTransitionIfNeeded()
            }
            setCancelable(false)
        }
        activeBatsmanSelectionDialog = dialog
    }

    override fun showRetiredPlayerSelection(isHurt: Boolean) {
        val activePlayers = listOfNotNull(striker, nonStriker)
        if (activePlayers.size == 1) {
            commitRetired(activePlayers[0], isHurt)
            return
        }

        val title = if (isHurt) "Who is retired hurt?" else "Who is retired out?"
        showOutPlayerSelection(title) { outP ->
            if (outP == null) return@showOutPlayerSelection
            commitRetired(outP, isHurt)
        }
    }

    private fun commitRetired(p: Player, isHurt: Boolean) {
        val wasStriker = (p == striker)
        val info = if (isHurt) "retired hurt" else "retired out"
        val msg = if (isHurt) getString(R.string.retired_hurt_msg, p.name) else getString(R.string.retired_out_msg, p.name)

        val currentInn = match?.currentInnings
        // Record the event in the Innings (adds dummy ball for Undo)
        // Pass the current bowler's name to avoid the "FIELD" bowler bug
        currentInn?.recordRetired(p, !isHurt, info, striker?.name, nonStriker?.name, bowler?.name)
        if (!isHurt && SuperOverHelper.state.isSuperOverActive) {
            SuperOverHelper.recordSuperOverDismissal(p.name)
        }
        
        // Add commentary
        currentInn?.addCommentary("FACT", msg, null, "FACT")
        syncUnifiedCommentary()

        // Clear the slot
        if (wasStriker) striker = null else nonStriker = null
        SuperOverHelper.syncActivePlayersFromActivity(this)
        
        reconstructCurrentOverState(showLastCompletedIfBoundary = false)
        updateUI()

        val isInningsComplete = currentInn?.let { checkInningsCompletion(it) } ?: false
        if (!isInningsComplete) {
            val isSO = SuperOverHelper.state.isSuperOverActive
            val battingTeam = if (isSO) {
                val isTeamABat = SuperOverHelper.state.battingTeam.equals(match?.teamA, ignoreCase = true)
                if (isTeamABat) teamANames else teamBNames
            } else if (teamABatting) teamANames else teamBNames
            val available = battingTeam?.mapNotNull { it?.trim() }?.filter { name ->
                if (isSO) {
                    val soPlayer = SuperOverHelper.state.superOverPlayerStats[name.lowercase()]
                    !SuperOverHelper.isBatterDismissedInSuperOver(name) &&
                        (soPlayer?.isOut != true) &&
                        name != striker?.name &&
                        name != nonStriker?.name
                } else {
                    val player = getPlayerFromCache(name)
                    player != null && !player.isOut && name != striker?.name && name != nonStriker?.name
                }
            } ?: emptyList()

            if (available.isEmpty() && striker == null && nonStriker == null) {
                // No more batsmen at all -> Trigger completion flow
                currentInn?.let { checkInningsCompletion(it) }
            } else {
                showBatsmanSelectionDialog(wasStriker)
            }
        }
        
        saveMatchToDatabase(isFinished, isAbandoned, isLive = true)
    }

    override fun handlePenaltyFlow() {
        if (isOverCompleteDialogShowing || isOverTransitionPending) return
        if (pendingBatsmanReplacementEnd != null || striker?.isOut == true || (nonStriker != null && nonStriker!!.isOut)) return
        if (match == null) return
        val options = arrayOf("Award to Batting Team (Fielding Offence)", "Award to Fielding Team (Batting Offence)")

        showDynamicDialog {
            setTitle("Penalty Award")
            setItems(options) { _, which ->
                val isFieldingOffence = (which == 0)
                showPenaltyRunsInput(isFieldingOffence)
            }
        }
    }

    private fun showPenaltyRunsInput(isFieldingOffence: Boolean) {
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(50, 40, 50, 10)
        }

        val quickAddLabel = TextView(this).apply {
            text = "Quick Add Penalty:"
            textSize = 14f
            setPadding(0, 0, 0, 16)
        }
        container.addView(quickAddLabel)

        val btnRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                setMargins(0, 0, 0, 24)
            }
        }
        
        val dialogRef = arrayOfNulls<AlertDialog>(1)
        val penaltyOptions = intArrayOf(1, 5, 10)
        
        penaltyOptions.forEach { r ->
            val btn = MaterialButton(this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.0f).apply {
                    setMargins(4, 0, 4, 0)
                }
                text = r.toString()
                setPadding(0, 0, 0, 0)
                setOnClickListener {
                    applyPenalty(r, isFieldingOffence)
                    dialogRef[0]?.dismiss()
                }
            }
            btnRow.addView(btn)
        }
        container.addView(btnRow)

        val customLabel = TextView(this).apply {
            text = "Custom Value:"
            textSize = 14f
            setPadding(0, 0, 0, 8)
        }
        container.addView(customLabel)

        val input = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_NUMBER
            setText("5")
        }
        container.addView(input)

        val offendingTeam = if (isFieldingOffence) match?.currentInnings?.bowlingTeam else match?.currentInnings?.battingTeam

        dialogRef[0] = showDynamicDialog {
            setTitle("Penalty Runs for $offendingTeam")
            setView(container)
            setPositiveButton("Apply") { _, _ ->
                val r = input.text.toString().toIntOrNull() ?: 5
                applyPenalty(r, isFieldingOffence)
            }
            setNegativeButton("Cancel", null)
        }
    }

    private fun applyPenalty(runs: Int, isFieldingOffence: Boolean) {
        val m = match ?: return
        val currentInn = m.currentInnings ?: return
        val isSuperOver = SuperOverHelper.state.isSuperOverActive
        val isFirstInnings = if (isSuperOver) {
            SuperOverHelper.state.superOverInningsNumber == 1
        } else {
            m.secondInnings == null
        }

        val overDisplay = if (isSuperOver) "Ball ${currentInn.legalBalls}" else currentInn.oversDisplay

        if (isFieldingOffence) {
            // Award to current batting team
            currentInn.addPenalty(runs, bowler?.name)
            val msg = "Penalty of $runs runs awarded to ${currentInn.battingTeam}."
            currentInn.addCommentary(overDisplay, msg, "P$runs", "FACT")
            commentary.add(0, currentInn.commentary[0]!!)
        } else if (isSuperOver) {
            // Super Over batting team offense -> Award to Super Over fielding team
            if (isFirstInnings) {
                SuperOverHelper.state.pendingPenaltyForSecondInnings += runs
                currentInn.balls.add(Ball(0, BallType.PENALTY, false, "PENALTY", bowler?.name ?: "FIELD", 0).apply {
                    dismissalInfo = "pending_penalty:$runs"
                })
                val msg = "Penalty of $runs runs awarded to ${currentInn.bowlingTeam}. These runs will be added at the start of the 2nd Super Over innings."
                currentInn.addCommentary(overDisplay, msg, "P$runs", "FACT")
                commentary.add(0, currentInn.commentary[0]!!)
            } else {
                val so1 = SuperOverHelper.state.superOver1stInnings ?: return
                so1.addPenalty(runs, bowler?.name)
                SuperOverHelper.state.superOver1stInningsRuns = so1.totalRuns
                currentInn.balls.add(Ball(0, BallType.PENALTY, false, "PENALTY", bowler?.name ?: "FIELD", 0).apply {
                    dismissalInfo = "target_penalty:$runs"
                })
                val newTarget = (currentInn.target ?: (so1.totalRuns + 1)) + runs
                currentInn.target = newTarget
                SuperOverHelper.state.superOverTarget = newTarget
                val msg = "Penalty of $runs runs awarded to ${so1.battingTeam}. The Super Over target for ${currentInn.battingTeam} has increased to $newTarget."
                currentInn.addCommentary(overDisplay, msg, "P$runs", "FACT")
                commentary.add(0, currentInn.commentary[0]!!)
            }
        } else {
            // Main match batting team offense -> Award to fielding team
            if (isFirstInnings) {
                // Awarded at start of next innings
                m.pendingPenaltyForSecondInnings += runs
                currentInn.balls.add(Ball(0, BallType.PENALTY, false, "PENALTY", bowler?.name ?: "FIELD", 0).apply {
                    dismissalInfo = "pending_penalty:$runs"
                })
                val msg = "Penalty of $runs runs awarded to ${currentInn.bowlingTeam}. These runs will be added at the start of the next innings."
                currentInn.addCommentary(overDisplay, msg, "P$runs", "FACT")
                commentary.add(0, currentInn.commentary[0]!!)
            } else {
                // Second innings -> Award to first innings team
                val i1 = m.firstInnings ?: return
                i1.addPenalty(runs, bowler?.name)
                currentInn.balls.add(Ball(0, BallType.PENALTY, false, "PENALTY", bowler?.name ?: "FIELD", 0).apply {
                    dismissalInfo = "target_penalty:$runs"
                })
                
                // Update target for second innings
                currentInn.target = (currentInn.target ?: 0) + runs
                
                val msg = "Penalty of $runs runs awarded to ${i1.battingTeam}. The target for ${currentInn.battingTeam} has increased to ${currentInn.target}."
                currentInn.addCommentary(overDisplay, msg, "P$runs", "FACT")
                commentary.add(0, currentInn.commentary[0]!!)
            }
        }
        reconstructCurrentOverState(showLastCompletedIfBoundary = false)
        checkInningsCompletion(currentInn)
        updateUI()
        saveMatchToDatabase(isFinished, isAbandoned, isLive = true)
    }

    override fun handleApplyDLS() {
        if (SuperOverHelper.state.isSuperOverActive) {
            Toast.makeText(this, "DLS is not applicable during a Super Over", Toast.LENGTH_SHORT).show()
            return
        }
        val m = match ?: return
        val minOvers = DLSUtility.getMinimumOvers(m.totalOvers)

        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(64, 32, 64, 32)
        }
        
        val label = TextView(this).apply {
            text = "Revised Total Overs for Match:"
            textSize = 14f
            setPadding(0, 0, 0, 8)
        }
        val oInput = EditText(this).apply {
            hint = "e.g. $minOvers"
            inputType = InputType.TYPE_CLASS_NUMBER
            // Suggest 60% of original overs, but not less than minOvers
            val suggestion = floor(m.totalOvers * 0.6).toInt().coerceAtLeast(minOvers)
            setText(suggestion.toString())
        }

        val minLabel = TextView(this).apply {
            text = "Min overs for result: $minOvers"
            textSize = 12f
            alpha = 0.7f
            setPadding(0, 8, 0, 0)
        }
        
        container.addView(label)
        container.addView(oInput)
        container.addView(minLabel)

        showDynamicDialog {
            setTitle("Apply DLS Adjustment")
            setView(container)
            setPositiveButton("Calculate") { _, _ ->
                val revisedOvers = oInput.text.toString().toIntOrNull() ?: m.totalOvers
                showDLSExplanationDialog(revisedOvers)
            }
            setNegativeButton("Cancel", null)
        }
    }

    private fun showDLSExplanationDialog(revisedOvers: Int) {
        val m = match ?: return
        val i1 = m.firstInnings ?: return
        val currentInn = m.currentInnings ?: return
        val isFirstInnings = (m.secondInnings == null)
        val minOvers = DLSUtility.getMinimumOvers(m.totalOvers)
        
        // --- DLS LOGIC CALCULATION ---
        val totalMatchOvers = m.totalOvers
        val i1OversBowled = i1.legalBalls / 6
        val isPreMatchReduction = isFirstInnings && i1.legalBalls == 0
        
        // r1: Resources Team 1 actually had (100% minus what they lost to rain)
        val r1 = if (isPreMatchReduction) {
            DLSUtility.getResource(revisedOvers, 0, totalMatchOvers)
        } else {
            (100.0 - m.resourcesLostTeam1).coerceAtLeast(1.0)
        }
        
        // r2: Resources available to Team 2 for their revised innings
        val r2 = DLSUtility.getResource(revisedOvers, 0, totalMatchOvers)
        
        val team1FinalScore = i1.totalRuns
        val calculatedTarget = if (isPreMatchReduction) {
            team1FinalScore + 1
        } else {
            DLSUtility.calculateRevisedTarget(team1FinalScore, r1, r2, totalMatchOvers)
        }
        
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(64, 32, 64, 32)
        }

        val summaryText = if (isPreMatchReduction) {
            "Pre-match Overs Reduction: Both teams will play $revisedOvers overs.\n" +
            "Match length: $revisedOvers overs"
        } else {
            "Resources Used by ${i1.battingTeam}: ${String.format(Locale.US, "%.1f%%", r1)}\n" +
            "Resources Available to ${currentInn.battingTeam}: ${String.format(Locale.US, "%.1f%%", r2)}\n" +
            "Match length: $revisedOvers overs"
        }
        
        val tvSummary = TextView(this).apply {
            text = summaryText
            textSize = 14f
            setPadding(0, 0, 0, 24)
        }
        container.addView(tvSummary)

        // Editable Target
        val targetLabel = TextView(this).apply { text = "Revised Target:"; textSize = 12f }
        val etTarget = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_NUMBER
            setText(calculatedTarget.toString())
            setPadding(0, 8, 0, 24)
            visibility = if (isFirstInnings) View.GONE else View.VISIBLE
        }
        if (isFirstInnings) targetLabel.visibility = View.GONE
        
        container.addView(targetLabel)
        container.addView(etTarget)

        // Editable Overs
        val oversLabel = TextView(this).apply { text = "Match Overs (Revised):"; textSize = 12f }
        val etOvers = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_NUMBER
            setText(revisedOvers.toString())
            setPadding(0, 8, 0, 16)
        }
        container.addView(oversLabel)
        container.addView(etOvers)

        if (revisedOvers < minOvers) {
            val tvWarning = TextView(this).apply {
                text = "WARNING: Below minimum overs ($minOvers) required for a result."
                setTextColor(android.graphics.Color.RED)
                textSize = 12f
                setPadding(0, 8, 0, 0)
            }
            container.addView(tvWarning)
        }

        showDynamicDialog {
            setTitle("DLS Calculation Result")
            setView(container)
            setPositiveButton("Accept & Apply") { _, _ ->
                val finalTarget = etTarget.text.toString().toIntOrNull() ?: calculatedTarget
                val finalOvers = etOvers.text.toString().toIntOrNull() ?: revisedOvers

                if (isFirstInnings) {
                    i1.revisedMaxOvers = finalOvers
                    
                    if (isPreMatchReduction) {
                        m.resourcesLostTeam1 = 0.0
                        m.revisedTarget = null
                    } else {
                        // Calculate resource loss for Team 1
                        val currentOversLeft = (totalMatchOvers - i1OversBowled).coerceAtLeast(0)
                        val revisedOversLeft = (finalOvers - i1OversBowled).coerceAtLeast(0)
                        
                        val resStop = DLSUtility.getResource(currentOversLeft, i1.totalWickets, totalMatchOvers)
                        val resRestart = DLSUtility.getResource(revisedOversLeft, i1.totalWickets, totalMatchOvers)
                        
                        m.resourcesLostTeam1 += (resStop - resRestart).coerceAtLeast(0.0)
                        
                        // If the new limit is reached, end the innings and lock the target
                        if (i1.legalBalls >= (finalOvers * 6)) {
                            m.revisedTarget = finalTarget
                            checkInningsCompletion(i1)
                        } else {
                            // Innings continues, target will be calculated at start of 2nd innings
                            m.revisedTarget = null
                        }
                    }
                } else {
                    currentInn.revisedMaxOvers = finalOvers
                    currentInn.revisedTarget = finalTarget
                    m.revisedTarget = finalTarget
                }
                
                val msg = if (isFirstInnings) {
                    "DLS Applied: Match revised to $finalOvers overs."
                } else {
                    "DLS Applied: Match revised to $finalOvers overs. Target: $finalTarget."
                }
                currentInn.addCommentary(currentInn.oversDisplay, msg, null, "FACT")
                syncUnifiedCommentary()
                saveMatchToDatabase(isFinished = false, isAbandoned = false, isLive = true)
                updateUI()
                Toast.makeText(this@MainActivity, "DLS Applied successfully", Toast.LENGTH_SHORT).show()
            }
            setNegativeButton("Reject", null)
        }
    }

    private fun rebuildMatchStateFromEvents(undoneBall: Ball? = null): MatchState? {
        val currentInn = match?.currentInnings ?: return null
        val m = match ?: return null

        val initialPlayerStats = mutableMapOf<String, Player>()
        val allPlayers = (teamANames ?: emptyList()) + (teamBNames ?: emptyList())
        allPlayers.forEach { rawName ->
            val name = rawName?.trim()
            if (!name.isNullOrBlank()) {
                val p = Player(name)
                p.id = nameToIdMap[name] ?: (if (rawName != null) nameToIdMap[rawName] else null) ?: playerStatCache[name]?.id ?: (if (rawName != null) playerStatCache[rawName]?.id else null)
                val cached = playerStatCache[name] ?: (if (rawName != null) playerStatCache[rawName] else null)
                if (cached != null) {
                    p.entryTime = cached.entryTime
                    p.exitTime = cached.exitTime
                    p.minutesPlayed = cached.minutesPlayed
                }
                initialPlayerStats[p.id ?: name] = p
            }
        }

        var runningPlayerStats = initialPlayerStats

        // 1. Rebuild First Innings if present
        val i1 = m.firstInnings
        if (i1 != null) {
            val i1Balls = ArrayList(i1.balls)
            val firstBallI1 = i1Balls.firstOrNull { it.type != BallType.PENALTY }
                ?: if (currentInn === i1 && undoneBall?.type != BallType.PENALTY) undoneBall else null
            val initStriker1 = firstBallI1?.batsmanName ?: if (currentInn === i1) striker?.name else null
            val initNonStriker1 = firstBallI1?.nonStrikerName?.takeIf { it != initStriker1 }
                ?: if (currentInn === i1 && nonStriker?.name != initStriker1) nonStriker?.name else null
            val initBowler1 = firstBallI1?.bowlerName ?: if (currentInn === i1) bowler?.name else null

            val i1State = MatchState(
                innings = Innings(i1.battingTeam, i1.bowlingTeam, i1.maxOvers, i1.maxWickets).apply {
                    revisedMaxOvers = i1.revisedMaxOvers
                },
                playerStats = runningPlayerStats,
                currentStrikerName = initStriker1,
                currentNonStrikerName = initNonStriker1,
                currentBowlerName = initBowler1,
                isRuleRunsOnWide = m.ruleRunsOnWide,
                isRuleFreeHit = m.ruleFreeHit
            )

            val i1Events = i1Balls.mapNotNull { ball ->
                if (ball.type == BallType.PENALTY) {
                    val retiredHurt = ball.wicketDetail?.dismissalType == DismissalType.RETIRED_HURT ||
                        (ball.wicketDetail == null && ball.dismissalInfo?.contains("retired hurt", ignoreCase = true) == true)
                    val retiredOut = ball.wicketDetail?.dismissalType == DismissalType.RETIRED_OUT ||
                        (ball.wicketDetail == null && ball.dismissalInfo?.contains("retired out", ignoreCase = true) == true)
                    if (retiredHurt || retiredOut) {
                        ScoringEvent.PlayerRetired(
                            playerName = ball.wicketDetail?.dismissedPlayerId?.let { getPlayerById(it)?.name }
                                ?: ball.outPlayerName ?: ball.batsmanName ?: "Batsman",
                            isHurt = retiredHurt,
                            dismissalText = if (retiredHurt) "retired hurt" else "retired out",
                            playerId = ball.wicketDetail?.dismissedPlayerId
                        )
                    } else if (ball.runs > 0) {
                        ScoringEvent.PenaltyAdded(
                            runs = ball.runs,
                            teamName = i1.battingTeam
                        )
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
                        primaryFielderName = ball.wicketDetail?.primaryFielderId?.let { getPlayerById(it)?.name ?: it },
                        secondaryFielderName = ball.wicketDetail?.secondaryFielderId?.let { getPlayerById(it)?.name ?: it },
                        isExplicitSolo = (ball.nonStrikerName == null && ball.nonStrikerId == null)
                    )
                }
            }

            val newStateI1 = MatchEngine.rebuildState(i1State, i1Events)

            i1.balls.clear()
            i1.balls.addAll(i1Balls)
            i1.fallOfWickets.clear()
            i1.fallOfWickets.addAll(newStateI1.innings.fallOfWickets)
            i1.partnerships.clear()
            i1.partnerships.addAll(newStateI1.innings.partnerships)
            i1.recalculateState()

            m.pendingPenaltyForSecondInnings = i1.balls.filter {
                it.type == BallType.PENALTY && it.dismissalInfo?.startsWith("pending_penalty:") == true
            }.sumOf {
                it.dismissalInfo?.substringAfter("pending_penalty:")?.toIntOrNull() ?: 0
            }

            runningPlayerStats = newStateI1.playerStats.toMutableMap()
            if (currentInn === i1) {
                runningPlayerStats.forEach { (id, player) ->
                    val key = player.name?.trim() ?: id
                    playerStatCache[key] = player
                    if (player.name != null && player.name != key) {
                        playerStatCache[player.name!!] = player
                    }
                }
                return newStateI1
            }
        }

        // 2. Rebuild Second Innings if present and active
        val i2 = m.secondInnings
        if (i2 != null && currentInn === i2) {
            val i2Balls = ArrayList(i2.balls)
            val firstBallI2 = i2Balls.firstOrNull { it.type != BallType.PENALTY }
                ?: if (undoneBall?.type != BallType.PENALTY) undoneBall else null
            val initStriker2 = firstBallI2?.batsmanName ?: striker?.name
            val initNonStriker2 = firstBallI2?.nonStrikerName?.takeIf { it != initStriker2 }
                ?: if (nonStriker?.name != initStriker2) nonStriker?.name else null
            val initBowler2 = firstBallI2?.bowlerName ?: bowler?.name

            val i2State = MatchState(
                innings = Innings(i2.battingTeam, i2.bowlingTeam, i2.maxOvers, i2.maxWickets).apply {
                    revisedMaxOvers = i2.revisedMaxOvers
                },
                playerStats = runningPlayerStats,
                currentStrikerName = initStriker2,
                currentNonStrikerName = initNonStriker2,
                currentBowlerName = initBowler2,
                isRuleRunsOnWide = m.ruleRunsOnWide,
                isRuleFreeHit = m.ruleFreeHit
            )

            val i2Events = i2Balls.mapNotNull { ball ->
                if (ball.type == BallType.PENALTY) {
                    val retiredHurt = ball.wicketDetail?.dismissalType == DismissalType.RETIRED_HURT ||
                        (ball.wicketDetail == null && ball.dismissalInfo?.contains("retired hurt", ignoreCase = true) == true)
                    val retiredOut = ball.wicketDetail?.dismissalType == DismissalType.RETIRED_OUT ||
                        (ball.wicketDetail == null && ball.dismissalInfo?.contains("retired out", ignoreCase = true) == true)
                    if (retiredHurt || retiredOut) {
                        ScoringEvent.PlayerRetired(
                            playerName = ball.wicketDetail?.dismissedPlayerId?.let { getPlayerById(it)?.name }
                                ?: ball.outPlayerName ?: ball.batsmanName ?: "Batsman",
                            isHurt = retiredHurt,
                            dismissalText = if (retiredHurt) "retired hurt" else "retired out",
                            playerId = ball.wicketDetail?.dismissedPlayerId
                        )
                    } else if (ball.runs > 0) {
                        ScoringEvent.PenaltyAdded(
                            runs = ball.runs,
                            teamName = i2.battingTeam
                        )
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
                        primaryFielderName = ball.wicketDetail?.primaryFielderId?.let { getPlayerById(it)?.name ?: it },
                        secondaryFielderName = ball.wicketDetail?.secondaryFielderId?.let { getPlayerById(it)?.name ?: it },
                        isExplicitSolo = (ball.nonStrikerName == null && ball.nonStrikerId == null)
                    )
                }
            }

            val newStateI2 = MatchEngine.rebuildState(i2State, i2Events)

            i2.balls.clear()
            i2.balls.addAll(i2Balls)
            i2.fallOfWickets.clear()
            i2.fallOfWickets.addAll(newStateI2.innings.fallOfWickets)
            i2.partnerships.clear()
            i2.partnerships.addAll(newStateI2.innings.partnerships)
            i2.recalculateState()

            newStateI2.playerStats.forEach { (id, player) ->
                val key = player.name?.trim() ?: id
                playerStatCache[key] = player
                if (player.name != null && player.name != key) {
                    playerStatCache[player.name!!] = player
                }
            }

            return newStateI2
        }

        return null
    }

    override fun undoBall() {
        val currentInn = match?.currentInnings ?: return

        isOverCompleteDialogShowing = false
        isOverTransitionPending = false
        isOverCompleteMaiden = false
        viewModel?.let {
            it.isOverCompleteDialogShowing = false
            it.isOverTransitionPending = false
            it.isOverCompleteMaiden = false
            it.pendingBatsmanReplacementEnd = null
        }
        pendingBatsmanReplacementEnd = null
        activeBatsmanSelectionDialog?.dismiss()
        activeBatsmanSelectionDialog = null
        activeOverSummaryDialog?.dismiss()
        activeOverSummaryDialog = null
        activeInningsCompleteDialog?.dismiss()
        activeInningsCompleteDialog = null
        activeMatchFinishedDialog?.dismiss()
        activeMatchFinishedDialog = null

        if (SuperOverHelper.state.isSuperOverActive || SuperOverHelper.canUndoCompletedSuperOver()) {
            SuperOverHelper.handleUndo(this)
            return
        }

        // If 2nd innings has started but no balls recorded yet, allow rolling back to 1st innings
        if (currentInn === match?.secondInnings && currentInn.balls.isEmpty()) {
            val i1 = match?.firstInnings
            if (i1 != null && i1.balls.isNotEmpty()) {
                showDynamicDialog {
                    setTitle("Re-open 1st Innings?")
                    setMessage("Do you want to cancel the 2nd Innings start and undo the last ball of the 1st Innings?")
                    setPositiveButton("Yes") { _, _ ->
                        // Clear 2nd innings team entryTime so time does not accumulate on bench
                        val secondTeam = if (teamABatting) teamANames else teamBNames
                        secondTeam?.forEach { name ->
                            val p = getPlayerFromCache(name)
                            p?.entryTime = 0L
                            p?.minutesPlayed = 0
                        }
                        match?.restoreInnings(i1, null)
                        teamABatting = !teamABatting
                        undoBallInternal()
                    }
                    setNegativeButton("No", null)
                }
            }
            return
        }

        undoBallInternal()
    }

    private fun undoBallInternal() {
        val innings = match?.currentInnings ?: return
        if (innings.balls.isEmpty()) return

        val last = innings.balls.removeAt(innings.balls.size - 1)

        val m = match
        if (m != null && last.dismissalInfo?.startsWith("pending_penalty:") == true) {
            val pRuns = last.dismissalInfo?.substringAfter("pending_penalty:")?.toIntOrNull() ?: 0
            m.pendingPenaltyForSecondInnings = (m.pendingPenaltyForSecondInnings - pRuns).coerceAtLeast(0)
        }
        if (m != null && last.dismissalInfo?.startsWith("target_penalty:") == true) {
            val pRuns = last.dismissalInfo?.substringAfter("target_penalty:")?.toIntOrNull() ?: 0
            innings.target = (innings.target ?: 0) - pRuns
            m.firstInnings?.let { firstInn ->
                val pIdx = firstInn.balls.indexOfLast { it.type == BallType.PENALTY && it.runs == pRuns }
                if (pIdx != -1) {
                    firstInn.balls.removeAt(pIdx)
                    firstInn.recalculateState()
                }
            }
        }

        innings.removeLastBallCommentary(last)
        syncUnifiedCommentary()

        val prevStriker = striker
        val prevNonStriker = nonStriker
        val prevBowler = bowler

        // Rebuild state from remaining events via Event Sourcing Engine
        val newState = rebuildMatchStateFromEvents(undoneBall = last)

        if (newState != null) {
            this.isFreeHitActive = newState.isFreeHitActive

            val isPenalty = last.type == BallType.PENALTY
            val isRetirement = last.wicketDetail?.dismissalType == DismissalType.RETIRED_HURT ||
                last.wicketDetail?.dismissalType == DismissalType.RETIRED_OUT ||
                (last.type == BallType.PENALTY && last.dismissalInfo?.contains("retired", ignoreCase = true) == true)
            val isDummyBall = isPenalty || isRetirement

            striker = newState.currentStrikerName?.let { getPlayerFromCache(it) } ?: if (isPenalty) prevStriker else null
            nonStriker = newState.currentNonStrikerName?.let { getPlayerFromCache(it) } ?: if (isPenalty) prevNonStriker else null

            // If striker is null (because a wicket occurred on preceding ball in remaining state)
            // and last (the undone ball) was faced by a valid active replacement batsman, restore them
            if (!isDummyBall && striker == null && last.batsmanName != null) {
                val candidate = getPlayerFromCache(last.batsmanName)
                if (candidate != null && !candidate.isOut && candidate.name != nonStriker?.name) {
                    striker = candidate
                }
            }

            // If nonStriker is null and last had a valid non-out non-striker, restore them
            if (!isDummyBall && nonStriker == null && last.nonStrikerName != null) {
                val candidate = getPlayerFromCache(last.nonStrikerName)
                if (candidate != null && !candidate.isOut && candidate.name != striker?.name) {
                    nonStriker = candidate
                }
            }

            if (striker?.name == nonStriker?.name) {
                nonStriker = null
            }

            // Determine bowler for remaining state based on over boundary and team size
            val remainingBalls = innings.balls
            val previousOverBowler = remainingBalls.lastOrNull { it.type != BallType.PENALTY }?.bowlerName
            val bowlingTeam = getActiveBowlingNames()
            val hasMultipleBowlers = (bowlingTeam?.filterNotNull()?.size ?: 0) > 1

            val isOverBoundary = newState.innings.legalBalls > 0 && newState.innings.legalBalls % 6 == 0

            if (isOverBoundary) {
                if (isPenalty && prevBowler != null && prevBowler.name != previousOverBowler) {
                    bowler = prevBowler
                } else if (!isDummyBall && last.bowlerName != null && last.bowlerName != previousOverBowler) {
                    bowler = getPlayerFromCache(last.bowlerName)
                } else if (hasMultipleBowlers) {
                    bowler = null
                } else {
                    bowler = newState.currentBowlerName?.let { getPlayerFromCache(it) } ?: if (isPenalty) prevBowler else null
                }
            } else {
                if (!isDummyBall && last.bowlerName != null && last.bowlerName != "FIELD" && last.bowlerName != "RETIRED") {
                    bowler = getPlayerFromCache(last.bowlerName)
                } else {
                    bowler = newState.currentBowlerName?.let { getPlayerFromCache(it) }
                        ?: remainingBalls.lastOrNull { it.type != BallType.PENALTY }?.bowlerName?.let { getPlayerFromCache(it) }
                        ?: if (isPenalty) prevBowler else null
                }
            }

            val now = System.currentTimeMillis()
            striker?.let { if (it.entryTime == 0L && !it.isOut) it.entryTime = now }
            nonStriker?.let { if (it.entryTime == 0L && !it.isOut) it.entryTime = now }
        } else {
            this.isFreeHitActive = false
        }

        currentBowlerInSpell = innings.balls.lastOrNull { it.type != BallType.PENALTY }?.bowlerName

        if (!innings.isComplete) {
            isFinished = false
            tvFinalResultBanner?.visibility = View.GONE
            innings.completionTime = 0L
            if (innings === match?.secondInnings) {
                match?.secondInningsEndTime = 0L
            } else if (innings === match?.firstInnings) {
                match?.firstInningsEndTime = 0L
            }
        }

        reconstructCurrentOverState(showLastCompletedIfBoundary = false)
        recalculateMatchState()
        updateUI()
        saveMatchToDatabase(isFinished, isAbandoned, isLive = true)
    }

    private fun navigateToCompletedMatches() {
        getSharedPreferences("match_history_prefs", MODE_PRIVATE).edit()
            .putInt("preferred_tab", 1) // 1 is Completed tab
            .apply()
        val intent = Intent(this, MatchHistoryActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            putExtra("preferred_tab", 1)
        }
        startActivity(intent)
        finish()
    }

    override fun saveMatchToDatabase() {
        saveMatchToDatabase(isFinished = true, isAbandoned = false, isLive = false, isMilestone = false, showToast = true)
        // Delay finish slightly to ensure background task has captured all needed IDs
        Handler(Looper.getMainLooper()).postDelayed({
            if (!isFinishing && !isDestroyed) {
                navigateToCompletedMatches()
            }
        }, 500)
    }

    override fun saveMatchToDatabase(isFinished: Boolean, isAbandoned: Boolean, isLive: Boolean) {
        saveMatchToDatabase(isFinished, isAbandoned, isLive, false, false)
    }

    override fun saveMatchToDatabase(
        isFinished: Boolean,
        isAbandoned: Boolean,
        isLive: Boolean,
        isMilestone: Boolean
    ) {
        saveMatchToDatabase(isFinished, isAbandoned, isLive, isMilestone, false)
    }

    fun saveMatchToDatabase(
        isFinished: Boolean,
        isAbandoned: Boolean,
        isLive: Boolean,
        isMilestone: Boolean,
        showToast: Boolean
    ) {
        val m = match ?: return
        val now = System.currentTimeMillis()
        
        // Update not-out minutes before saving to ensure latest data is captured
        updateNotOutMins(m.currentInnings, keepActive = isLive && !isFinished)

        if (isFinished) {
            this.isFinished = true
            if (m.secondInnings != null) m.secondInningsEndTime = now
            else m.firstInningsEndTime = now
        }
        if (isAbandoned) {
            if (!this.isAbandoned) {
                m.currentInnings?.addCommentary(m.currentInnings?.oversDisplay, getString(R.string.match_abandoned_msg), null, "FACT")
                syncUnifiedCommentary()
            }
            this.isAbandoned = true
            updateNotOutMins(m.currentInnings, keepActive = false)
        }

        if (this.isAbandoned) {
            if (m.secondInnings != null) {
                m.secondInningsEndTime = System.currentTimeMillis()
            } else {
                m.firstInningsEndTime = System.currentTimeMillis()
            }
        }

        if (currentMatchId == null) {
            currentMatchId = UUID.randomUUID().toString()
        }
        val matchId = currentMatchId!!

        val currentTeamA = ArrayList(teamANames ?: emptyList())
        val currentTeamB = ArrayList(teamBNames ?: emptyList())
        val currentPhotos = HashMap(photoMap)
        val currentIds = HashMap(nameToIdMap)
        currentRevision++
        val entity = MatchEntity.fromMatch(m).apply {
            val gId = GullySyncManager.getCurrentGullyId(applicationContext) ?: "local"
            this.id = matchId
            this.revision = currentRevision
            this.isFinished = isFinished
            this.isAbandoned = isAbandoned
            // Critical Fix: A finished or abandoned match can NEVER be live
            this.isLive = if (isFinished || isAbandoned) false else isLive
            val nowPulse = System.currentTimeMillis()
            this.lastScorerPulse = nowPulse
            lastLocalPulseSent = nowPulse
            this.gullyId = gId
            this.teamANames = currentTeamA
            this.teamBNames = currentTeamB
            this.photoMap = currentPhotos
            this.nameToIdMap = currentIds
            this.playedAt = System.currentTimeMillis()
            this.result = calculateMatchResult()
            this.commentaryJson = ArrayList(this@MainActivity.commentary)
            
            // Persist resumption state
            this.currentStrikerName = striker?.name
            this.currentNonStrikerName = nonStriker?.name
            this.currentBowlerName = bowler?.name
            this.nextBatsmanIdx = this@MainActivity.nextBatsmanIdx
            this.isTeamABatting = this@MainActivity.teamABatting
            this.isFreeHitActive = this@MainActivity.isFreeHitActive
            this.currentBowlerInSpell = this@MainActivity.currentBowlerInSpell
            this.strikerEntryTime = striker?.entryTime ?: 0
            this.nonStrikerEntryTime = nonStriker?.entryTime ?: 0
        }
        val finalStatsList = mutableListOf<Player>()
        
        // 1. Prepare final stats list for DB save
        // If Super Over was played, use the frozen main match stats snapshot so scorecard stops after main match ends
        val hasSuperOver = SuperOverHelper.hasSuperOverData()
        if (hasSuperOver) {
            entity.superOverSnapshot = SuperOverHelper.toSnapshot(
                strikerEntryTime = striker?.entryTime ?: 0L,
                nonStrikerEntryTime = nonStriker?.entryTime ?: 0L
            )
        }

        val statsSource = if (hasSuperOver && SuperOverHelper.state.mainMatchPlayerStats != null) {
            SuperOverHelper.state.mainMatchPlayerStats!!.values
        } else {
            playerStatCache.values
        }

        statsSource.forEach { p ->
            finalStatsList.add(p.copy())
        }

        // 2. Add any squad members who aren't in the cache yet (bench players/abandoned matches)
        val allSquadNames = LinkedHashSet<String>()
        teamANames?.filterNotNull()?.forEach { allSquadNames.add(it.trim()) }
        teamBNames?.filterNotNull()?.forEach { allSquadNames.add(it.trim()) }

        allSquadNames.forEach { name ->
            if (finalStatsList.none { it.name?.trim().equals(name, ignoreCase = true) }) {
                val p = getMainMatchPlayerFromCache(name)?.copy()
                    ?: Player(name).apply { this.id = nameToIdMap[name] }
                finalStatsList.add(p)
            }
        }

        // Automatic POTM Calculation if finished
        var bestPlayer: String? = entity.playerOfTheMatchName
        if (isFinished && !isAbandoned) {
            var maxPoints = -1.0
            for (p in finalStatsList) {
                val points = PointsCalculator.calculatePlayerPoints(p)
                if (points > maxPoints && points > 0) {
                    maxPoints = points
                    bestPlayer = p.name
                }
            }
        }
        entity.playerOfTheMatchName = bestPlayer

        AppDatabase.ioExecutor.execute {
            try {
                val statEntities = ArrayList<PlayerMatchStatEntity>(finalStatsList.size)
                for (p in finalStatsList) {
                    val teamName = if (teamANames?.contains(p.name) == true) teamAName else teamBName
                    if (p.id.isNullOrBlank() || p.id?.startsWith("local_") == true) {
                        val trimmedPName = p.name?.trim()
                        p.id = nameToIdMap[trimmedPName] ?: nameToIdMap[p.name] ?: db?.playerDao()?.getPlayerByName(trimmedPName)?.id ?: p.id
                    }
                    val s = PlayerMatchStatEntity.fromPlayer(p, matchId, teamName)
                    s.gullyId = entity.gullyId
                    statEntities.add(s)
                }

                // Store full MatchPayload (including Super Over snapshot) inside compressedPayload locally & for cloud sync
                val localPayload = MatchPayload().apply {
                    b1 = entity.ballsJson1
                    b2 = entity.ballsJson2
                    c1 = entity.commentaryJson1
                    c2 = entity.commentaryJson2
                    cj = entity.commentaryJson
                    p1 = entity.pshipJson1
                    p2 = entity.pshipJson2
                    f1 = entity.fowJson1
                    f2 = entity.fowJson2
                    stats = statEntities
                    superOver = entity.superOverSnapshot
                }
                entity.compressedPayload = MatchCompressor.compressMatchData(localPayload)

                db?.runInTransaction {
                    db?.matchDao()?.insertMatch(entity)
                    db?.draftDao()?.getDraftById(matchId)?.let { d ->
                        db?.draftDao()?.deleteDraft(d)
                    }
                    db?.statsDao()?.deleteStatsByMatch(matchId)
                    for (s in statEntities) {
                        db?.statsDao()?.insertStat(s)
                    }
                }
                
                // CLOUD SYNC: Match Summary
                val gId = GullySyncManager.getCurrentGullyId(applicationContext)
                if (gId != null && isScorer) {
                    GullySyncManager.syncMatchToCloud(gId, entity)

                    // CLEANUP: Always try to remove the draft from the cloud once the match is in the matches collection
                    GullySyncManager.deleteDraftFromCloud(gId, matchId)

                    // LIVE NOTIFICATION LOGIC
                    if (isLive && gId != "local") {
                        if (!m.isStartNotificationSent) {
                            // First time starting: Send "Match Started" alert
                            GullySyncManager.sendMatchStartNotification(applicationContext, entity)
                            m.isStartNotificationSent = true
                            entity.startNotificationSent = true
                            db?.matchDao()?.insertMatch(entity)
                            runOnUiThread {
                                Toast.makeText(applicationContext, "League alerted about live match!", Toast.LENGTH_SHORT).show()
                            }
                        } else {
                            // Ongoing match: Send score update on every ball
                            GullySyncManager.sendLiveScoreUpdate(applicationContext, entity)
                        }
                    }

                    // CLOUD SYNC: Update all participating players' global stats & career totals
                    if (isFinished && !isAbandoned) {
                        finalStatsList.forEach { p ->
                            p.id?.let { pid ->
                                val pEntity = db?.playerDao()?.getPlayerById(pid)
                                if (pEntity != null) {
                                    GullySyncManager.syncPlayerToCloud(gId, pEntity)
                                }
                            }
                        }
                    }
                }

                // Refresh global rankings after database save
                RankingRegistry.refresh(applicationContext, null)
                
                if (showToast && isFinished && !isAbandoned) {
                    runOnUiThread {
                        Toast.makeText(applicationContext, "Match Saved Successfully!", Toast.LENGTH_SHORT).show()
                    }
                }
            } catch (e: Exception) {
                Log.e("SAVE_MATCH", "Failed to save match: ${e.message}")
                runOnUiThread {
                    Toast.makeText(applicationContext, "Error Saving Match: ${e.message}", Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    override fun startNextInnings() {
        val now = System.currentTimeMillis()
        updateNotOutMins(match?.firstInnings)
        match?.firstInningsEndTime = now
        match?.secondInningsStartTime = now
        
        activeOverSummaryDialog?.dismiss()
        activeOverSummaryDialog = null
        isOverCompleteDialogShowing = false
        isOverTransitionPending = false
        pendingBatsmanReplacementEnd = null
        viewModel?.let {
            it.isOverCompleteDialogShowing = false
            it.isOverTransitionPending = false
            it.pendingBatsmanReplacementEnd = null
        }

        // --- HARD RESET ACTIVE PLAYERS ---
        striker = null
        nonStriker = null
        bowler = null
        currentBowlerInSpell = null
        nextBatsmanIdx = 2
        
        overRuns = 0
        overBowlerRuns = 0
        overWickets = 0
        overBallsList.clear()

        // Only start if not already started (prevents target recalculation bugs)
        if (match?.secondInnings == null) {
            match?.startSecondInnings()
            teamABatting = !teamABatting
        }
        
        isFreeHitActive = false
        
        // Save clean state immediately so closure during break doesn't bleed state
        saveMatchToDatabase(isFinished = false, isAbandoned = false, isLive = true)
        
        promptSecondInningsPlayers()
    }

    private fun promptSecondInningsPlayers() {
        val battingTeam = if (teamABatting) teamANames else teamBNames
        val bowlingTeam = if (teamABatting) teamBNames else teamANames
        if (battingTeam == null || bowlingTeam == null) return

        val batters = battingTeam.filterNotNull()
        val bowlers = bowlingTeam.filterNotNull()

        // Reset stale times for 2nd innings batters if starting fresh (0 balls)
        if (match?.secondInnings?.balls?.isEmpty() == true) {
            batters.forEach { name ->
                val p = getPlayerFromCache(name)
                p?.entryTime = 0L
                p?.minutesPlayed = 0
            }
        }

        if (batters.isEmpty() || bowlers.isEmpty()) {
            initPlayers()
            finalizeInningsStart()
            return
        }

        val battersArr = batters.toTypedArray()

        showDynamicDialog {
            setTitle(getString(R.string.select_striker))
            setItems(battersArr) { _, w ->
                val sName = battersArr[w]
                striker = getPlayerFromCache(sName)
                striker?.minutesPlayed = 0
                striker?.entryTime = System.currentTimeMillis()

                val remaining = batters.filter { it != sName }.toMutableList()
                remaining.add(0, "None (Play Alone)")
                
                val remainingArr = remaining.toTypedArray()

                showDynamicDialog {
                    setTitle(getString(R.string.select_non_striker))
                    setItems(remainingArr) { _, w2 ->
                        val nsName = remainingArr[w2]
                        if (nsName == "None (Play Alone)") {
                            nonStriker = null
                        } else {
                            nonStriker = getPlayerFromCache(nsName)
                            nonStriker?.minutesPlayed = 0
                            nonStriker?.entryTime = System.currentTimeMillis()
                        }
                        promptBowlerForSecondInnings(bowlers)
                    }
                    setCancelable(false)
                }
            }
            setCancelable(false)
        }
    }

    private fun promptBowlerForSecondInnings(bowlers: List<String>) {
        val bowlersArr = bowlers.toTypedArray()

        showDynamicDialog {
            setTitle("Select Bowler")
            setItems(bowlersArr) { _, w ->
                val bName = bowlersArr[w]
                bowler = getPlayerFromCache(bName)
                finalizeInningsStart()
            }
            setCancelable(false)
        }
    }

    private fun finalizeInningsStart() {
        activeOverSummaryDialog?.dismiss()
        activeOverSummaryDialog = null
        isOverCompleteDialogShowing = false
        isOverTransitionPending = false
        pendingBatsmanReplacementEnd = null
        viewModel?.let {
            it.isOverCompleteDialogShowing = false
            it.isOverTransitionPending = false
            it.pendingBatsmanReplacementEnd = null
        }

        overRuns = 0
        overBowlerRuns = 0
        overWickets = 0
        overBallsList.clear()
        
        val innings = match?.currentInnings
        if (innings === match?.secondInnings) {
            innings?.addCommentary("0.0", "SECOND INNINGS", null, "SETUP_FACT")
            if ((innings?.penalties ?: 0) > 0) {
                val penaltyMsg = "Penalty of ${innings?.penalties} runs awarded to ${innings?.battingTeam}."
                innings?.addCommentary("0.0", penaltyMsg, "P${innings?.penalties}", "FACT")
            }
            
        val introMsg = if (nonStriker != null) {
            "${striker?.name} and ${nonStriker?.name} are at the crease. ${striker?.name} is on strike. ${bowler?.name} will open the attack"
        } else {
            "${striker?.name} is at the crease and will be on strike. ${bowler?.name} will open the attack"
        }
        innings?.addCommentary("0.0", introMsg, null, "SETUP_FACT")
            
            currentBowlerInSpell = bowler?.name
            syncUnifiedCommentary()
        }

        match?.currentInnings?.let { current ->
            if (current.partnerships.isEmpty()) {
                current.startNewPartnership(striker?.name, nonStriker?.name ?: "N/A")
            }
        }

        updateUI()
        saveMatchToDatabase(isFinished = false, isAbandoned = false, isLive = true)
    }

    override fun updateUI() {
        val innings = match?.currentInnings ?: return
        val battingTeam = innings.battingTeam

        val oversLimit = innings.revisedMaxOvers ?: innings.maxOvers
        if (SuperOverHelper.state.isSuperOverActive) {
            tvCurrentTeamName?.text = SuperOverHelper.formatTeamNameWithSuperOver(
                battingTeam ?: "",
                SuperOverHelper.state.superOverNumber
            )
            oversText?.text = SuperOverHelper.formatSuperOverBallDisplay(innings.legalBalls)
        } else {
            tvCurrentTeamName?.text = battingTeam?.uppercase()
            val isOversReduced = innings.revisedMaxOvers != null && innings.revisedMaxOvers != match?.totalOvers
            val dlsSuffix = if (isOversReduced) " [DLS]" else ""
            oversText?.text = "Overs: ${innings.oversDisplay} / $oversLimit$dlsSuffix"
        }
        scoreText?.text = "${innings.totalRuns}/${innings.totalWickets}"

        val crr = innings.currentRunRate
        tvRateValue?.text = String.format(Locale.US, "%.2f", crr)

        val result = calculateMatchResult()
        val isDecided = (result != null && result != "IN-PROGRESS" && result != "LIVE" && !result.contains("FIRST INNINGS OVER")) || isFinished || isAbandoned

        if (isDecided) {
            layoutLiveHeader?.visibility = View.GONE
            tvFinalResultBanner?.visibility = View.VISIBLE
            tvFinalResultBanner?.text = result?.uppercase()
        } else {
            layoutLiveHeader?.visibility = View.VISIBLE
            tvFinalResultBanner?.visibility = View.GONE
            startViewerCountObserver()
            viewerPresenceHandler.removeCallbacks(viewerPresenceRunnable)
            viewerPresenceHandler.post(viewerPresenceRunnable)

            if (SuperOverHelper.state.isSuperOverActive && SuperOverHelper.state.superOverInningsNumber == 2) {
                tvRateLabel?.text = "RRR"
                val target = innings.target ?: (SuperOverHelper.state.superOver1stInningsRuns + 1)
                val needed = target - innings.totalRuns
                val ballsLeft = 6 - innings.legalBalls

                if (ballsLeft >= 0 && needed > 0) {
                    val rrr = if (ballsLeft > 0) (needed.toDouble() / ballsLeft) * 6 else 0.0
                    tvRateValue?.text = String.format(Locale.US, "%.2f", rrr)
                    tvAnalysisLabel?.text = "$needed RUNS NEEDED IN $ballsLeft BALLS"
                } else if (needed <= 0) {
                    tvRateValue?.text = "0.00"
                    tvAnalysisLabel?.text = "TARGET ACHIEVED"
                } else {
                    tvAnalysisLabel?.text = "INNINGS OVER"
                }
            } else if (innings === match?.secondInnings) {
                tvRateLabel?.text = "RRR"
                val target = match?.target ?: 0
                val needed = target - innings.totalRuns
                val ballsLeft = (oversLimit * 6) - innings.legalBalls

                if (ballsLeft >= 0) {
                    val rrr = if (ballsLeft > 0) (needed.toDouble() / ballsLeft) * 6 else 0.0
                    tvRateValue?.text = String.format(Locale.US, "%.2f", rrr)
                    val isDlsTarget = (match?.resourcesLostTeam1 ?: 0.0) > 0.0 ||
                        match?.revisedTarget != null ||
                        innings.revisedTarget != null
                    val dlsSuffix = if (isDlsTarget) " (DLS TARGET)" else ""
                    tvAnalysisLabel?.text = "$needed RUNS NEEDED IN $ballsLeft BALLS$dlsSuffix"
                } else {
                    tvAnalysisLabel?.text = "INNINGS OVER"
                }
            } else if (SuperOverHelper.state.isSuperOverActive && SuperOverHelper.state.superOverInningsNumber == 1) {
                tvRateLabel?.text = "CRR"
                val ballsLeft = (6 - innings.legalBalls).coerceAtLeast(0)
                val maxW = if (ruleEveryPlayerBats) "LAST BATTER" else "MAX 2 WICKETS"
                tvAnalysisLabel?.text = "$ballsLeft BALLS LEFT • $maxW"
            } else {
                tvRateLabel?.text = "CRR"
                val projected = (crr * oversLimit).toInt()
                tvAnalysisLabel?.text = "Projected Score at CRR: $projected"
            }
        }

        for (f in supportFragmentManager.fragments) {
            when (f) {
                is LiveScoringFragment -> f.updateUI(striker, nonStriker, bowler, innings, pshipRuns, pshipBalls)
                is ScorecardFragment -> f.updateUI()
                is CommentaryFragment -> f.updateUI()
                is OversFragment -> f.updateUI()
                is SquadFragment -> f.updateUI()
                is MatchInfoFragment -> f.updateUI(match)
            }
        }
        
        viewModel?.let {
            it.striker.value = striker
            it.nonStriker.value = nonStriker
            it.bowler.value = bowler
            it.updateScore(innings.totalRuns, innings.totalWickets)
            it.updateCommentary(commentary)
            it.updateOverBalls(ArrayList(overBallsList))
        }
    }

    override fun updateUIProvider() {
        updateUI()
    }

    override fun playLottie(assetName: String?) {
        liveFragment?.playCelebration(assetName)
    }

    override fun addPlayerToTeam(
        teamName: String?,
        playerName: String?,
        playerId: String?,
        photoUri: String?,
        jerseyNumber: String?
    ) {
        if (teamName == null || playerName == null) return
        val trimmedPlayerName = playerName.trim()
        val inTeamA = teamANames?.any { it?.trim().equals(trimmedPlayerName, ignoreCase = true) } == true
        val inTeamB = teamBNames?.any { it?.trim().equals(trimmedPlayerName, ignoreCase = true) } == true
        
        if (inTeamA || inTeamB) {
            val existingTeam = if (inTeamA) (match?.teamA ?: "Team A") else (match?.teamB ?: "Team B")
            Toast.makeText(this, "$trimmedPlayerName is already playing in $existingTeam!", Toast.LENGTH_SHORT).show()
            return
        }

        val isTeamA = teamName.trim().equals(match?.teamA?.trim(), ignoreCase = true)
        if (isTeamA && teamANames == null) teamANames = ArrayList()
        if (!isTeamA && teamBNames == null) teamBNames = ArrayList()
        val targetNames = if (isTeamA) teamANames else teamBNames
        
        targetNames?.add(trimmedPlayerName)
        if (playerId != null) nameToIdMap[trimmedPlayerName] = playerId
        if (photoUri != null) photoMap[trimmedPlayerName] = photoUri

        // DYNAMIC SQUAD SIZE & MAX WICKETS RECALCULATION
        val activeCnt = targetNames?.filterNotNull()?.distinct()?.size ?: 0
        if (isTeamA) {
            match?.teamAPlayerCount = maxOf(match?.teamAPlayerCount ?: 0, activeCnt)
        } else {
            match?.teamBPlayerCount = maxOf(match?.teamBPlayerCount ?: 0, activeCnt)
        }

        match?.currentInnings?.let { currInnings ->
            if (currInnings.battingTeam?.trim().equals(teamName.trim(), ignoreCase = true)) {
                val newMaxWickets = if (SuperOverHelper.state.isSuperOverActive) {
                    SuperOverHelper.computeSuperOverMaxWickets(
                        SuperOverHelper.getEligibleBatterCount(targetNames),
                        ruleEveryPlayerBats
                    )
                } else {
                    if (ruleEveryPlayerBats) activeCnt else maxOf(1, activeCnt - 1)
                }
                currInnings.maxWickets = maxOf(currInnings.maxWickets, newMaxWickets)
            }
        }

        val msg = "$playerName added to $teamName"
        match?.currentInnings?.addCommentary("FACT", msg, null, "SQUAD_FACT")
        match?.currentInnings?.commentary?.firstOrNull()?.let { commentary.add(0, it) }
        viewModel?.updateCommentary(commentary)

        // Persist the player if they are new or have a new photo
        AppDatabase.ioExecutor.execute {
            val ctx = applicationContext ?: return@execute
            val db = getInstance(ctx)
            
            val trimmedName = playerName.trim()
            val j = jerseyNumber ?: "0"
            val gId = GullySyncManager.getCurrentGullyId(applicationContext) ?: "local"
            
            val existing = if (playerId != null) {
                db.playerDao().getPlayerById(playerId)
            } else {
                db.playerDao().getPlayerByNameAndJersey(trimmedName, j, gId)
            }

            if (existing == null) {
                val newP = PlayerEntity(trimmedName, j, photoUri).apply { this.gullyId = gId }
                db.playerDao().insertPlayer(newP)
                runOnUiThread {
                    nameToIdMap[playerName] = newP.id
                    nameToIdMap[trimmedName] = newP.id
                }
                
                // CLOUD SYNC: New Player
                GullySyncManager.syncPlayerToCloud(gId, newP)
            } else {
                // EXACT PLAYER EXISTS: Don't update anything, just link to current match if needed
                runOnUiThread { 
                    nameToIdMap[playerName] = existing.id
                    nameToIdMap[trimmedName] = existing.id
                    // Only show toast if this was a manual entry (playerId is null)
                    // If playerId was provided, user intentionally selected this player from database
                    if (playerId == null) {
                        Toast.makeText(applicationContext, "Player '$trimmedName #$j' already exists in this Gully!", Toast.LENGTH_SHORT).show()
                    }
                }
            }
        }
        
        saveMatchToDatabase(isFinished, isAbandoned, isLive = true)
        updateUI()
    }

    override fun hasPlayerBattedOrBowled(playerName: String?): Boolean {
        val trimmed = playerName?.trim()
        if (trimmed.isNullOrEmpty()) return false

        val playerId = nameToIdMap.entries
            .firstOrNull { it.key?.trim().equals(trimmed, ignoreCase = true) }
            ?.value

        fun Player.hasBatOrBowlActivity(): Boolean {
            return ballsFaced > 0 ||
                runsScored > 0 ||
                isOut ||
                ballsBowled > 0 ||
                runsConceded > 0 ||
                wicketsTaken > 0
        }

        val cached = playerStatCache.entries
            .firstOrNull { it.key?.trim().equals(trimmed, ignoreCase = true) }
            ?.value ?: playerId?.let { id -> playerStatCache.values.firstOrNull { it.id == id } }
        if (cached?.hasBatOrBowlActivity() == true) return true

        val mainMatchCached = SuperOverHelper.state.mainMatchPlayerStats?.entries
            ?.firstOrNull { it.key.trim().equals(trimmed, ignoreCase = true) }
            ?.value ?: playerId?.let { id ->
            SuperOverHelper.state.mainMatchPlayerStats?.values?.firstOrNull { it.id == id }
        }
        if (mainMatchCached?.hasBatOrBowlActivity() == true) return true

        if (SuperOverHelper.isBatterDismissedInSuperOver(trimmed)) return true

        val allInnings = buildList {
            match?.firstInnings?.let { add(it) }
            match?.secondInnings?.let { add(it) }
            SuperOverHelper.state.superOver1stInnings?.let { add(it) }
            SuperOverHelper.state.superOver2ndInnings?.let { add(it) }
            SuperOverHelper.state.superOverInnings?.let { add(it) }
            addAll(SuperOverHelper.state.allSuperOverInningsHistory)
        }.distinct()

        for (inn in allInnings) {
            for (b in inn.balls) {
                val wicket = b.wicketDetail
                val isRetirement = wicket?.dismissalType == DismissalType.RETIRED_HURT ||
                    wicket?.dismissalType == DismissalType.RETIRED_OUT ||
                    (wicket == null && b.dismissalInfo?.contains("retired", ignoreCase = true) == true)
                if (b.type == BallType.PENALTY && !isRetirement) continue

                val matchesByName = b.batsmanName?.trim().equals(trimmed, ignoreCase = true) ||
                    b.nonStrikerName?.trim().equals(trimmed, ignoreCase = true) ||
                    b.bowlerName?.trim().equals(trimmed, ignoreCase = true) ||
                    b.outPlayerName?.trim().equals(trimmed, ignoreCase = true)

                val matchesById = playerId != null && (
                    b.batsmanId == playerId ||
                    b.nonStrikerId == playerId ||
                    b.bowlerId == playerId ||
                    wicket?.bowlerId == playerId ||
                    wicket?.dismissedPlayerId == playerId
                )

                if (matchesByName || matchesById) return true
            }
        }

        return false
    }

    override fun removePlayerFromTeam(teamName: String?, playerName: String?) {
        if (teamName == null || playerName == null) return
        val trimmedPlayerName = playerName.trim()
        if (trimmedPlayerName.isEmpty()) return

        val isTeamA = teamName.trim().equals(match?.teamA?.trim(), ignoreCase = true)
        val targetNames = (if (isTeamA) teamANames else teamBNames) ?: return

        val removeIdx = targetNames.indexOfFirst { it?.trim().equals(trimmedPlayerName, ignoreCase = true) }
        if (removeIdx == -1) return

        val activeStrikerName = (if (SuperOverHelper.state.isSuperOverActive) SuperOverHelper.state.superOverStriker?.name else striker?.name)?.trim()
        val activeNonStrikerName = (if (SuperOverHelper.state.isSuperOverActive) SuperOverHelper.state.superOverNonStriker?.name else nonStriker?.name)?.trim()
        val activeBowlerName = (if (SuperOverHelper.state.isSuperOverActive) SuperOverHelper.state.superOverBowler?.name else bowler?.name)?.trim()
        val isActive = trimmedPlayerName.equals(activeStrikerName, ignoreCase = true) ||
            trimmedPlayerName.equals(activeNonStrikerName, ignoreCase = true) ||
            trimmedPlayerName.equals(activeBowlerName, ignoreCase = true)

        if (isActive || hasPlayerBattedOrBowled(trimmedPlayerName)) {
            Toast.makeText(this, "$trimmedPlayerName has already participated (bat/bowl) and cannot be removed.", Toast.LENGTH_SHORT).show()
            return
        }

        val removedName = targetNames.removeAt(removeIdx) ?: trimmedPlayerName

        // Clean up zero-stat cache entries so uninvolved removed players don't leave phantom 0-stat rows.
        // Keep entries if they have fielding stats (catches/stumpings/runOuts) so StatsRecalculator retains their ID.
        val cacheKey = playerStatCache.keys.firstOrNull { it?.trim().equals(trimmedPlayerName, ignoreCase = true) }
        val cachedPlayer = cacheKey?.let { playerStatCache[it] }
        val hasFieldingStats = cachedPlayer != null && (cachedPlayer.catches > 0 || cachedPlayer.stumpings > 0 || cachedPlayer.runOuts > 0)
        if (!hasFieldingStats) {
            if (cacheKey != null) playerStatCache.remove(cacheKey)
            nameToIdMap.keys.filter { it?.trim().equals(trimmedPlayerName, ignoreCase = true) }.forEach { nameToIdMap.remove(it) }
            photoMap.keys.filter { it?.trim().equals(trimmedPlayerName, ignoreCase = true) }.forEach { photoMap.remove(it) }
        }

        // DYNAMIC SQUAD SIZE & MAX WICKETS RECALCULATION
        val activeCnt = targetNames.filterNotNull().map { it.trim() }.distinct().size
        if (isTeamA) {
            match?.teamAPlayerCount = activeCnt
        } else {
            match?.teamBPlayerCount = activeCnt
        }

        match?.currentInnings?.let { currInnings ->
            if (currInnings.battingTeam?.trim().equals(teamName.trim(), ignoreCase = true)) {
                val newMaxWickets = if (SuperOverHelper.state.isSuperOverActive) {
                    SuperOverHelper.computeSuperOverMaxWickets(
                        SuperOverHelper.getEligibleBatterCount(targetNames),
                        ruleEveryPlayerBats
                    )
                } else {
                    if (ruleEveryPlayerBats) activeCnt else maxOf(1, activeCnt - 1)
                }
                currInnings.maxWickets = maxOf(currInnings.totalWickets, newMaxWickets)
            }
        }

        val msg = "$removedName was removed from $teamName mid-match"
        match?.currentInnings?.addCommentary("FACT", msg, null, "SQUAD_FACT")
        match?.currentInnings?.commentary?.firstOrNull()?.let { commentary.add(0, it) }
        viewModel?.updateCommentary(commentary)

        saveMatchToDatabase(isFinished, isAbandoned, isLive = true)
        updateUI()
    }

    override fun showEditCommentaryDialog(context: Context, entry: CommentaryEntry, pos: Int) {
        // Backward compatibility: If baseText is missing, try to extract it from existing text
        if (entry.baseText == null && !entry.text.isNullOrEmpty()) {
            val text = entry.text!!
            if (entry.userNote.isNotEmpty() && text.endsWith(entry.userNote)) {
                entry.baseText = text.substring(0, text.length - entry.userNote.length).trimEnd().trimEnd(',')
            } else {
                entry.baseText = text
            }
        }

        val input = EditText(context).apply {
            hint = "Add Moment..."
            setText(entry.userNote)
            setSelection(entry.userNote.length)
        }

        input.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                if (count == 1 && s?.get(start) == '@') {
                    showMentionSelection(context, input, start)
                }
            }
            override fun afterTextChanged(s: Editable?) {}
        })
        
        val container = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(64, 32, 64, 32)
            addView(input)
        }

        val dialog = ThemeManager.createDynamicBuilder(context)
            .setTitle("Add Moment! ${entry.over}")
            .setView(container)
            .setPositiveButton("Save") { _, _ ->
                val newUserNote = input.text.toString().trim()
                entry.userNote = newUserNote
                
                // Reconstruct the display text
                val raw = entry.baseText ?: entry.text ?: ""
                val hasWicketSummary = raw.contains("\n<b>")
                val actionPart = if (hasWicketSummary) raw.substringBefore("\n<b>") else raw
                val wicketPart = if (hasWicketSummary) "\n<b>" + raw.substringAfter("\n<b>") else ""

                if (newUserNote.isNotEmpty()) {
                    entry.text = "$actionPart\n$newUserNote$wicketPart"
                } else {
                    entry.text = "$actionPart$wicketPart"
                }
                
                commentaryFragment?.updateUI()
                saveMatchToDatabase(isFinished, isAbandoned, isLive = true)
            }
            .setNegativeButton("Cancel", null)
            .create()
        
        dialog.show()
        ThemeManager.colorizeDialog(dialog)
    }

    private fun showMentionSelection(context: Context, input: EditText, mentionIndex: Int) {
        val names = getSortedPlayerNames()
        val array = names.toTypedArray()
        
        val dialog = ThemeManager.createDynamicBuilder(context)
            .setTitle("Mention Player")
            .setItems(array) { _, w ->
                val selectedName = array[w]
                val currentText = input.text
                // Replace '@' with selectedName
                currentText.replace(mentionIndex, mentionIndex + 1, selectedName)
                input.setSelection(mentionIndex + selectedName.length)
            }
            .create()
        
        dialog.show()
        ThemeManager.colorizeDialog(dialog)
    }

    private fun getSortedPlayerNames(): List<String> {
        val names = LinkedHashSet<String>()
        striker?.name?.let { names.add(it) }
        nonStriker?.name?.let { names.add(it) }
        bowler?.name?.let { names.add(it) }

        val battingTeamName = match?.currentInnings?.battingTeam
        
        val battingTeam = if (battingTeamName == match?.teamA) teamANames else teamBNames
        val bowlingTeam = if (battingTeamName == match?.teamA) teamBNames else teamANames

        // Bowling team first (excluding already added)
        bowlingTeam?.mapNotNull { it }?.forEach { names.add(it) }
        // Batting team next (excluding already added)
        battingTeam?.mapNotNull { it }?.forEach { names.add(it) }

        return names.toList()
    }

    private fun createCircleBallView(ctx: Context, b: String, isCommentary: Boolean): View {
        val sizeDip = if (isCommentary) 22f else 24f
        val marginDip = if (isCommentary) 6f else 8f
        
        val size = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, sizeDip, ctx.resources.displayMetrics).toInt()
        val frame = FrameLayout(ctx).apply {
            val lp = LinearLayout.LayoutParams(size, size).apply { setMargins(0, 0, TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, marginDip, ctx.resources.displayMetrics).toInt(), 0) }
            layoutParams = lp
        }
        
        val bgColor = when {
            b.startsWith("P") -> "#D81B60".toColorInt()
            b.endsWith("W") -> "#B71C1C".toColorInt()
            b == "6" -> "#2E7D32".toColorInt()
            b == "4" -> "#EF6C00".toColorInt()
            b.endsWith("WD") || b.endsWith("Wd") -> "#FFB300".toColorInt()
            b.endsWith("NB") -> "#5E35B1".toColorInt()
            b.endsWith("LB") -> "#3949AB".toColorInt()
            b.endsWith("B") -> "#546E7A".toColorInt()
            else -> ThemeManager.getThemeColor(ctx, com.google.android.material.R.attr.colorSurfaceVariant)
        }

        val bg = View(ctx).apply {
            background = androidx.appcompat.content.res.AppCompatResources.getDrawable(ctx, R.drawable.circle_bg_grey)
            backgroundTintList = android.content.res.ColorStateList.valueOf(bgColor)
        }
        val tv = TextView(ctx).apply {
            tag = "custom_color"
            text = b
            val isColoredBall = b.startsWith("P") || b == "4" || b == "6" || b.contains("WD", ignoreCase = true) || b.contains("NB") ||
                                b == "W" || b.endsWith("W") || b.endsWith("LB") || b.endsWith("B")
            setTextColor(if (isColoredBall) Color.WHITE else ThemeManager.getContrastColor(bgColor))
            
            // Standardize text size and prevent wrapping
            val baseSize = if (isCommentary) 10f else 11f
            textSize = if (b.length > 2) baseSize - 1.5f else baseSize
            
            setSingleLine(true)
            includeFontPadding = false
            setPadding(0, 0, 0, 0)
            
            setTypeface(null, Typeface.BOLD)
            gravity = android.view.Gravity.CENTER
            if (b == "0" || b == ".") text = "•"
        }
        frame.addView(bg)
        frame.addView(tv)
        return frame
    }

    class CommentaryAdapter(
        private val data: MutableList<CommentaryEntry?>,
        private val provider: ScoringProvider?
    ) : RecyclerView.Adapter<RecyclerView.ViewHolder>() {


        override fun getItemViewType(position: Int): Int {
            val entry = data[position]
            return if (entry?.type == "OVER_SUMMARY") 1 else 0
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
            return if (viewType == 1) {
                SummaryHolder(
                    LayoutInflater.from(parent.context)
                        .inflate(R.layout.item_commentary_over_summary, parent, false)
                )
            } else {
                StandardHolder(
                    LayoutInflater.from(parent.context)
                        .inflate(R.layout.item_commentary, parent, false)
                )
            }
        }

        override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
            val entry = data[position] ?: return

            if (holder is SummaryHolder) {
                bindSummary(holder, entry)
                return
            }

            val standard = holder as StandardHolder
            val text = entry.text ?: ""

            // Reset view visibility and layout params for recycled views
            standard.itemView.visibility = View.VISIBLE
            standard.itemView.layoutParams = RecyclerView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )

            if ("FACT" == entry.type || "SETUP_FACT" == entry.type || "SQUAD_FACT" == entry.type || "OVER_SUMMARY" == entry.type) {
                standard.itemView.setOnClickListener(null)
                standard.layoutBallRow?.visibility = View.GONE
                standard.layoutBall.visibility = View.GONE

                val trimmedText = text.trim()
                if (trimmedText.equals("Here is the squad:", ignoreCase = true) ||
                    trimmedText.equals("Here is the squad", ignoreCase = true) ||
                    (trimmedText.contains("here is the squad", ignoreCase = true) && !trimmedText.contains(":"))) {
                    
                    // Hide standalone squad intro card completely
                    standard.layoutInningsHeader?.visibility = View.GONE
                    standard.layoutFactCard?.visibility = View.GONE
                    standard.itemView.visibility = View.GONE
                    standard.itemView.layoutParams = RecyclerView.LayoutParams(0, 0)
                    return
                }

                val isHeader = text.contains("FIRST INNINGS") || text.contains("SECOND INNINGS") || text.contains("SUPER OVER") || text.contains("MATCH OVER")
                
                if (isHeader) {
                    standard.layoutInningsHeader?.visibility = View.VISIBLE
                    standard.layoutFactCard?.visibility = View.GONE
                    val baseText = text.replace("-", "").trim()
                    standard.tvInningsTitle?.text = baseText
                } else {
                    standard.layoutInningsHeader?.visibility = View.GONE
                    standard.layoutFactCard?.visibility = View.VISIBLE
                    
                    when {
                        text.contains("Venue:", ignoreCase = true) -> {
                            standard.ivFactIcon?.setImageResource(R.drawable.ic_venue_location)
                            standard.tvFactTag?.text = "VENUE"
                            val formatted = text.replace("Match Venue:", "<b>Match Venue:</b>")
                            standard.tvFactText?.text = fromHtml(formatted)
                        }
                        text.contains("Toss:", ignoreCase = true) -> {
                            standard.ivFactIcon?.setImageResource(R.drawable.ic_stat_star)
                            standard.tvFactTag?.text = "TOSS"
                            val formatted = text.replace("Toss:", "<b>Toss:</b>")
                            standard.tvFactText?.text = fromHtml(formatted)
                        }
                        text.contains("Match Started", ignoreCase = true) -> {
                            standard.ivFactIcon?.setImageResource(R.drawable.ic_info)
                            standard.tvFactTag?.text = "MATCH START"
                            val formatted = text.replace("Match Started", "<b>Match Started</b>")
                            standard.tvFactText?.text = fromHtml(formatted)
                        }
                        text.contains("bats first", ignoreCase = true) && text.contains("Rules:", ignoreCase = true) -> {
                            standard.ivFactIcon?.setImageResource(R.drawable.ic_info)
                            standard.tvFactTag?.text = "SUPER OVER RULES"
                            val clean = text.replace("<b>", "").replace("</b>", "")
                            val formatted = if (clean.contains(" bats first")) {
                                val parts = clean.split(" bats first", limit = 2)
                                "<b>${parts[0].trim()}</b> bats first${parts[1]}"
                            } else {
                                clean
                            }
                            standard.tvFactText?.text = fromHtml(formatted)
                        }
                        text.contains("scored", ignoreCase = true) && text.contains("Runs", ignoreCase = true) -> {
                            standard.ivFactIcon?.setImageResource(R.drawable.ic_stat_bat)
                            standard.tvFactTag?.text = "INNINGS SUMMARY"
                            val formatted = if (text.contains(" scored ")) {
                                val parts = text.split(" scored ", limit = 2)
                                "<b>${parts[0].trim()}</b> scored <b>${parts[1].trim()}</b>"
                            } else {
                                "<b>$text</b>"
                            }
                            standard.tvFactText?.text = fromHtml(formatted)
                        }
                        text.contains("DLS", ignoreCase = true) && text.contains("Target", ignoreCase = true) -> {
                            standard.ivFactIcon?.setImageResource(R.drawable.ic_stat_target)
                            standard.tvFactTag?.text = "DLS REVISED TARGET"
                            val formatted = text.replace("DLS Target:", "<b>DLS Target:</b>")
                                .replace("Target:", "<b>Target:</b>")
                            standard.tvFactText?.text = fromHtml(formatted)
                        }
                        text.contains("Target", ignoreCase = true) -> {
                            standard.ivFactIcon?.setImageResource(R.drawable.ic_stat_target)
                            standard.tvFactTag?.text = "MATCH TARGET"
                            val formatted = text.replace("Target:", "<b>Target:</b>")
                            standard.tvFactText?.text = fromHtml(formatted)
                        }
                        text.contains("won by", ignoreCase = true) || text.contains("won the match", ignoreCase = true) || text.contains("tied", ignoreCase = true) -> {
                            standard.ivFactIcon?.setImageResource(R.drawable.ic_trophy)
                            standard.tvFactTag?.text = "MATCH RESULT"
                            val formatted = if (text.contains(" won ")) {
                                val parts = text.split(" won ", limit = 2)
                                "<b>${parts[0].trim()}</b> won ${parts[1].trim()}"
                            } else {
                                "<b>$text</b>"
                            }
                            standard.tvFactText?.text = fromHtml(formatted)
                        }
                        text.contains("Match Ended", ignoreCase = true) || text.contains("Match Finished", ignoreCase = true) -> {
                            standard.ivFactIcon?.setImageResource(R.drawable.ic_info)
                            standard.tvFactTag?.text = "MATCH END"
                            val formatted = text.replace("Match Ended", "<b>Match Ended</b>")
                            standard.tvFactText?.text = fromHtml(formatted)
                        }
                        text.contains("Retired Hurt", ignoreCase = true) -> {
                            standard.ivFactIcon?.setImageResource(R.drawable.ic_stat_bat)
                            standard.tvFactTag?.text = "PLAYER INJURY"
                            val formatted = if (text.contains(" is ")) {
                                val parts = text.split(" is ", limit = 2)
                                "<b>${parts[0].trim()}</b> is ${parts[1].trim()}"
                            } else {
                                "<b>$text</b>"
                            }
                            standard.tvFactText?.text = fromHtml(formatted)
                        }
                        text.contains("Retired Out", ignoreCase = true) -> {
                            standard.ivFactIcon?.setImageResource(R.drawable.ic_stat_bat)
                            standard.tvFactTag?.text = "PLAYER RETIRED"
                            val formatted = if (text.contains(" is ")) {
                                val parts = text.split(" is ", limit = 2)
                                "<b>${parts[0].trim()}</b> is ${parts[1].trim()}"
                            } else {
                                "<b>$text</b>"
                            }
                            standard.tvFactText?.text = fromHtml(formatted)
                        }
                        text.contains("added to", ignoreCase = true) || text.contains("removed from", ignoreCase = true) -> {
                            standard.ivFactIcon?.setImageResource(R.drawable.ic_card_players)
                            standard.tvFactTag?.text = "SQUAD UPDATE"
                            val formatted = when {
                                text.contains(" added to ", ignoreCase = true) -> {
                                    val parts = text.split(" added to ", limit = 2)
                                    "<b>${parts[0].trim()}</b> added to <b>${parts[1].trim()}</b>"
                                }
                                text.contains("removed from", ignoreCase = true) -> {
                                    val cleanText = text.replace("was removed from", "removed from", ignoreCase = true)
                                    val parts = cleanText.split(" removed from ", limit = 2)
                                    val player = parts[0].trim()
                                    val team = if (parts.size > 1) parts[1].trim() else ""
                                    "<b>$player</b> was removed from <b>$team</b>"
                                }
                                else -> "<b>$text</b>"
                            }
                            standard.tvFactText?.text = fromHtml(formatted)
                        }
                        text.contains("Penalty", ignoreCase = true) -> {
                            standard.ivFactIcon?.setImageResource(R.drawable.ic_info)
                            standard.tvFactTag?.text = "PENALTY AWARDED"
                            val formatted = text.replace("Penalty", "<b>Penalty</b>")
                            standard.tvFactText?.text = fromHtml(formatted)
                        }
                        text.contains("DLS", ignoreCase = true) -> {
                            standard.ivFactIcon?.setImageResource(R.drawable.ic_info)
                            standard.tvFactTag?.text = "DLS APPLIED"
                            val formatted = text.replace("FACT:", "").trim()
                            standard.tvFactText?.text = fromHtml("<b>$formatted</b>")
                        }
                        text.contains("Match Paused", ignoreCase = true) || text.contains("Paused at", ignoreCase = true) -> {
                            standard.ivFactIcon?.setImageResource(R.drawable.ic_info)
                            standard.tvFactTag?.text = "MATCH PAUSED"
                            val formatted = if (text.contains("Match Paused", ignoreCase = true)) {
                                text.replace("Match Paused", "<b>Match Paused</b>", ignoreCase = true)
                            } else {
                                "<b>$text</b>"
                            }
                            standard.tvFactText?.text = fromHtml(formatted)
                        }
                        text.contains("Match Resumed", ignoreCase = true) || text.contains("Resumed at", ignoreCase = true) -> {
                            standard.ivFactIcon?.setImageResource(R.drawable.ic_info)
                            standard.tvFactTag?.text = "MATCH RESUMED"
                            val formatted = if (text.contains("Match Resumed", ignoreCase = true)) {
                                text.replace("Match Resumed", "<b>Match Resumed</b>", ignoreCase = true)
                            } else {
                                "<b>$text</b>"
                            }
                            standard.tvFactText?.text = fromHtml(formatted)
                        }
                        text.contains("Abandoned", ignoreCase = true) -> {
                            standard.ivFactIcon?.setImageResource(R.drawable.ic_info)
                            standard.tvFactTag?.text = "MATCH ABANDONED"
                            standard.tvFactText?.text = fromHtml("<b>$text</b>")
                        }
                        text.contains(":") && ("SQUAD_FACT" == entry.type || text.contains("squad", ignoreCase = true)) -> {
                            standard.ivFactIcon?.setImageResource(R.drawable.ic_card_players)
                            val parts = text.split(":", limit = 2)
                            val teamName = parts[0].trim()
                            val players = parts[1].trim().replace(",", " • ")
                            
                            standard.tvFactTag?.text = "TEAM SQUAD - $teamName"
                            standard.tvFactText?.text = players
                        }
                        text.contains(" Replacing ", ignoreCase = true) -> {
                            standard.ivFactIcon?.setImageResource(R.drawable.ic_stat_bat)
                            standard.tvFactTag?.text = "BATTER REPLACEMENT"
                            val formatted = if (text.contains(" Replacing ")) {
                                val parts = text.split(" Replacing ", limit = 2)
                                val p1 = parts[0].trim()
                                val p2 = parts[1].trim()

                                fun formatNameAndStats(str: String): String {
                                    val trimmed = str.trim()
                                    return if (trimmed.contains("(")) {
                                        val beforeParen = trimmed.substringBefore("(")
                                        val name = beforeParen.substringBeforeLast(" ", beforeParen).trim()
                                        val stats = trimmed.substring(name.length).trim()
                                        "<b>$name</b> $stats"
                                    } else {
                                        "<b>$trimmed</b>"
                                    }
                                }

                                "${formatNameAndStats(p1)} Replacing ${formatNameAndStats(p2)}"
                            } else {
                                text
                            }
                            standard.tvFactText?.text = fromHtml(formatted)
                        }
                        text.contains("last Batter Standing", ignoreCase = true) || text.contains("last batter standing", ignoreCase = true) -> {
                            standard.ivFactIcon?.setImageResource(R.drawable.ic_stat_bat)
                            standard.tvFactTag?.text = "LAST BATTER STANDING"
                            val formatted = if (text.contains(" is ")) {
                                val parts = text.split(" is ", limit = 2)
                                "<b>${parts[0].trim()}</b> is ${parts[1]}"
                            } else {
                                text
                            }
                            standard.tvFactText?.text = fromHtml(formatted)
                        }
                        text.contains("comes to the crease", ignoreCase = true) -> {
                            standard.ivFactIcon?.setImageResource(R.drawable.ic_stat_bat)
                            standard.tvFactTag?.text = "BATSMAN ENTRY"
                            val formatted = if (text.contains(" comes ")) {
                                val parts = text.split(" comes ", limit = 2)
                                val p1 = parts[0].trim()
                                val rest = parts[1]

                                fun formatNameAndStats(str: String): String {
                                    val trimmed = str.trim()
                                    return if (trimmed.contains("(")) {
                                        val beforeParen = trimmed.substringBefore("(")
                                        val name = beforeParen.substringBeforeLast(" ", beforeParen).trim()
                                        val stats = trimmed.substring(name.length).trim()
                                        "<b>$name</b> $stats"
                                    } else {
                                        "<b>$trimmed</b>"
                                    }
                                }

                                "${formatNameAndStats(p1)} comes $rest"
                            } else {
                                text
                            }
                            standard.tvFactText?.text = fromHtml(formatted)
                        }
                        text.contains("at the crease", ignoreCase = true) || text.contains("open the attack", ignoreCase = true) -> {
                            standard.ivFactIcon?.setImageResource(R.drawable.ic_stat_bat)
                            standard.tvFactTag?.text = "OPENING ATTACK"
                            standard.tvFactText?.text = fromHtml(text)
                        }
                        text.contains("comes to the attack", ignoreCase = true) || text.contains("into the attack", ignoreCase = true) || text.contains("comes to bowl", ignoreCase = true) || text.contains(" replaces ", ignoreCase = true) -> {
                            standard.ivFactIcon?.setImageResource(R.drawable.ic_cricket_ball)
                            standard.tvFactTag?.text = "BOWLING CHANGE"
                            val formatted = when {
                                text.contains(" replaces ") -> {
                                    val parts = text.split(" replaces ", limit = 2)
                                    val p1 = parts[0].trim()
                                    val p2 = parts[1].trim()
                                    val b1Formatted = if (p1.contains(" [")) {
                                        val name = p1.substringBefore(" [").trim()
                                        val stats = p1.substring(p1.indexOf(" [")).trim()
                                        "<b>$name</b> $stats"
                                    } else {
                                        "<b>$p1</b>"
                                    }
                                    val b2Formatted = if (p2.contains(" [")) {
                                        val name = p2.substringBefore(" [").trim()
                                        val stats = p2.substring(p2.indexOf(" [")).trim()
                                        "<b>$name</b> $stats"
                                    } else {
                                        "<b>$p2</b>"
                                    }
                                    "$b1Formatted replaces $b2Formatted"
                                }
                                text.contains(" comes ") -> {
                                    val parts = text.split(" comes ", limit = 2)
                                    "<b>${parts[0].trim()}</b> comes ${parts[1]}"
                                }
                                text.contains(" is back ") -> {
                                    val parts = text.split(" is back ", limit = 2)
                                    val bowlerPart = parts[0].trim()
                                    val rest = parts[1]
                                    if (bowlerPart.contains(" [")) {
                                        val name = bowlerPart.substringBefore(" [").trim()
                                        val stats = bowlerPart.substring(bowlerPart.indexOf(" [")).trim()
                                        "<b>$name</b> $stats is back $rest"
                                    } else {
                                        "<b>$bowlerPart</b> is back $rest"
                                    }
                                }
                                else -> text
                            }
                            standard.tvFactText?.text = fromHtml(formatted)
                        }
                        text.contains("WICKET HAUL", ignoreCase = true) -> {
                            standard.ivFactIcon?.setImageResource(R.drawable.ic_trophy)
                            val wCount = text.takeWhile { it.isDigit() }
                            val tagLabel = if (wCount.isNotEmpty()) "MILESTONE - $wCount WICKETS" else "MILESTONE - WICKET HAUL"
                            standard.tvFactTag?.text = tagLabel
                            
                            val formatted = if (text.contains(" for ")) {
                                val parts = text.split(" for ", limit = 2)
                                "<b>${parts[0].trim()}</b> for <b>${parts[1].trim()}</b>"
                            } else {
                                "<b>$text</b>"
                            }
                            standard.tvFactText?.text = fromHtml(formatted)
                        }
                        text.contains("HAT-TRICK", ignoreCase = true) -> {
                            standard.ivFactIcon?.setImageResource(R.drawable.ic_stat_fire)
                            standard.tvFactTag?.text = "MILESTONE - HAT-TRICK"
                            standard.tvFactText?.text = fromHtml("<b>$text</b>")
                        }
                        text.contains("MAIDEN", ignoreCase = true) -> {
                            standard.ivFactIcon?.setImageResource(R.drawable.ic_trophy)
                            standard.tvFactTag?.text = "MILESTONE - MAIDEN OVER"
                            val formatted = if (text.contains("by ")) {
                                val parts = text.split("by ", limit = 2)
                                "<b>${parts[0].trim()}</b> by <b>${parts[1].trim()}</b>"
                            } else {
                                "<b>$text</b>"
                            }
                            standard.tvFactText?.text = fromHtml(formatted)
                        }
                        text.contains("HALF-CENTURY", ignoreCase = true) || text.contains("50 up", ignoreCase = true) -> {
                            standard.ivFactIcon?.setImageResource(R.drawable.ic_trophy)
                            standard.tvFactTag?.text = "MILESTONE - HALF CENTURY"
                            val formatted = if (text.contains("for ")) {
                                val parts = text.split("for ", limit = 2)
                                "${parts[0]}for <b>${parts[1].trim()}</b>"
                            } else {
                                "<b>$text</b>"
                            }
                            standard.tvFactText?.text = fromHtml(formatted)
                        }
                        text.contains("HUNDRED", ignoreCase = true) || text.contains("century", ignoreCase = true) || text.contains("100 up", ignoreCase = true) -> {
                            standard.ivFactIcon?.setImageResource(R.drawable.ic_trophy)
                            standard.tvFactTag?.text = "MILESTONE - CENTURY"
                            val formatted = if (text.contains("for ")) {
                                val parts = text.split("for ", limit = 2)
                                "${parts[0]}for <b>${parts[1].trim()}</b>"
                            } else {
                                "<b>$text</b>"
                            }
                            standard.tvFactText?.text = fromHtml(formatted)
                        }
                        text.contains("30 up", ignoreCase = true) || text.contains("40 up", ignoreCase = true) || text.contains("70 up", ignoreCase = true) || text.contains("80 up", ignoreCase = true) || text.contains("Solid 40", ignoreCase = true) || text.contains("Brilliant 70", ignoreCase = true) || text.contains("Superb innings", ignoreCase = true) || text.contains("Good start", ignoreCase = true) -> {
                            standard.ivFactIcon?.setImageResource(R.drawable.ic_stat_star)
                            val runsNum = when {
                                text.contains("30") -> "30 RUNS"
                                text.contains("40") -> "40 RUNS"
                                text.contains("70") -> "70 RUNS"
                                text.contains("80") -> "80 RUNS"
                                else -> "BATTING"
                            }
                            standard.tvFactTag?.text = "MILESTONE - $runsNum"
                            val formatted = if (text.contains("for ")) {
                                val parts = text.split("for ", limit = 2)
                                "${parts[0]}for <b>${parts[1].trim()}</b>"
                            } else if (text.contains("is ")) {
                                val parts = text.split("is ", limit = 2)
                                "<b>${parts[0].trim()}</b> is ${parts[1]}"
                            } else {
                                text
                            }
                            standard.tvFactText?.text = fromHtml(formatted)
                        }
                        else -> {
                            standard.ivFactIcon?.setImageResource(R.drawable.ic_info)
                            standard.tvFactTag?.text = "MATCH FACT"
                            standard.tvFactText?.text = fromHtml(text)
                        }
                    }
                }
            } else {
                // Ball commentary delivery item
                standard.layoutInningsHeader?.visibility = View.GONE
                standard.layoutFactCard?.visibility = View.GONE
                standard.layoutBallRow?.visibility = View.VISIBLE
                standard.layoutBall.visibility = View.VISIBLE

                standard.itemView.setOnClickListener { v ->
                    provider?.showEditCommentaryDialog(v.context, entry, standard.adapterPosition)
                }

                standard.tvOver.text = entry.over
                val h = entry.highlight ?: ""
                standard.tvBallEvent.text = h

                standard.tvBallText.text = formatBallCommentary(text, h)

                val iconLayout = standard.itemView.findViewById<View>(R.id.layoutCommIcon)
                val bgColor = when {
                    h.startsWith("P") -> "#D81B60".toColorInt()
                    h == "6" -> "#2E7D32".toColorInt()
                    h == "4" -> "#EF6C00".toColorInt()
                    h.endsWith("WD") || h.endsWith("Wd") -> "#FFB300".toColorInt()
                    h.endsWith("NB") -> "#5E35B1".toColorInt()
                    h.endsWith("LB") -> "#3949AB".toColorInt()
                    h.endsWith("B") -> "#546E7A".toColorInt()
                    h.endsWith("W") -> "#D32F2F".toColorInt()
                    "T" == h || "F" == h || "E" == h || "H" == h -> 
                        ThemeManager.getThemeColor(standard.itemView.context, com.google.android.material.R.attr.colorTertiary)
                    else -> ThemeManager.getThemeColor(standard.itemView.context, com.google.android.material.R.attr.colorSurfaceVariant)
                }
                
                iconLayout.backgroundTintList = android.content.res.ColorStateList.valueOf(bgColor)
                standard.tvBallEvent.tag = "custom_color"
                val isColoredBall = h.startsWith("P") || h == "4" || h == "6" || h.contains("WD", ignoreCase = true) || h.contains("NB") ||
                                    h == "W" || h.endsWith("W") || h.endsWith("LB") || h.endsWith("B")
                standard.tvBallEvent.setTextColor(if (isColoredBall) Color.WHITE else ThemeManager.getContrastColor(bgColor))
            }
        }

        private fun fromHtml(html: String): CharSequence {
            return if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.N) {
                android.text.Html.fromHtml(html, android.text.Html.FROM_HTML_MODE_LEGACY)
            } else {
                @Suppress("DEPRECATION")
                android.text.Html.fromHtml(html)
            }
        }

        private fun formatBallCommentary(rawText: String, highlight: String?): CharSequence {
            if (rawText.isEmpty()) return ""

            val lines = rawText.split("\n")
            val formattedLines = mutableListOf<String>()

            for (i in lines.indices) {
                val line = lines[i]
                if (i == 0) {
                    if (!line.contains(" to ")) {
                        formattedLines.add("<b>$line</b>")
                    } else {
                        val parts = line.split(", ", limit = 2)
                        val playersPart = parts[0]
                        val outcomePart = if (parts.size > 1) parts[1] else ""

                        val p = playersPart.split(" to ", limit = 2)
                        val bowler = p[0].trim()
                        val batter = if (p.size > 1) p[1].trim() else ""

                        val formattedPlayers = "<b>$bowler</b> to <b>$batter</b>"

                        val formattedOutcome = when {
                            outcomePart.isEmpty() -> ""
                            highlight == "4" -> ", <font color='#EF6C00'><b>$outcomePart</b></font>"
                            highlight == "6" -> ", <font color='#2E7D32'><b>$outcomePart</b></font>"
                            highlight?.endsWith("WD") == true || highlight?.endsWith("Wd") == true || outcomePart.contains("WIDE", ignoreCase = true) -> 
                                ", <font color='#E6A100'><b>$outcomePart</b></font>"
                            highlight?.endsWith("NB") == true || outcomePart.contains("NO BALL", ignoreCase = true) -> 
                                ", <font color='#7B1FA2'><b>$outcomePart</b></font>"
                            highlight?.endsWith("W") == true || outcomePart.contains("OUT", ignoreCase = true) -> 
                                ", <font color='#D32F2F'><b>$outcomePart</b></font>"
                            else -> ", $outcomePart"
                        }

                        formattedLines.add("$formattedPlayers$formattedOutcome")
                    }
                } else {
                    var sanitizedLine = line
                    if (sanitizedLine.contains("local_")) {
                        val firstLine = lines.getOrNull(0) ?: ""
                        val bowlerFromFirstLine = if (firstLine.contains(" to ")) firstLine.substringBefore(" to ").trim() else null
                        if (bowlerFromFirstLine != null) {
                            sanitizedLine = sanitizedLine.replace(Regex("local_[a-f0-9\\-]+"), bowlerFromFirstLine)
                        }
                    }
                    formattedLines.add(sanitizedLine)
                }
            }

            return fromHtml(formattedLines.joinToString("<br/>"))
        }

        private fun bindSummary(holder: SummaryHolder, entry: CommentaryEntry) {
            val text = entry.text ?: return
            try {
                // Data format: OVER|SCORE|BALLS|B1_NAME|B1_R|B1_B|B2_NAME|B2_R|B2_B|BOWLER|O|M|R|W|OVER_RUNS|IS_MAIDEN
                if (!text.contains("|")) {
                    holder.tvOverNum.text = "Over Summary"
                    holder.tvMatchScore.text = ""
                    holder.tvTotalRuns.text = text
                    return
                }

                val parts = text.split('|')
                if (parts.size < 15) return

                holder.tvOverNum.text = "Over ${parts[0]}"
                holder.tvMatchScore.text = parts[1]
                holder.tvTotalRuns.text = parts[14]
                
                // Maiden Check
                if (parts.size > 15 && parts[15] == "1") {
                    holder.tvMaidenBadge.tag = "custom_color"
                    holder.tvMaidenBadge.visibility = View.VISIBLE
                    holder.tvOverNum.tag = "custom_color"
                    holder.tvOverNum.setTextColor("#B71C1C".toColorInt())
                } else {
                    holder.tvMaidenBadge.visibility = View.GONE
                    holder.tvOverNum.setTextColor(ThemeManager.getSeedColor(holder.itemView.context))
                }

                // Render Balls
                holder.layoutBalls.removeAllViews()
                val balls = parts[2].trim().split(" ").filter { it.isNotEmpty() }
                balls.forEach { b ->
                    val act = holder.itemView.context as? MainActivity
                    if (act != null) {
                        holder.layoutBalls.addView(act.createCircleBallView(holder.itemView.context, b, true))
                    } else {
                        // Fallback if context is not MainActivity
                        holder.layoutBalls.addView(createDefaultSummaryBallView(holder.itemView.context, b))
                    }
                }

                holder.layoutBatters.removeAllViews()
                addSummaryBatterRow(holder.layoutBatters, parts[3], parts[4], parts[5])
                if (parts[6] != "null" && parts[6].isNotEmpty() && parts[6] != "-" && parts[6] != "Unknown") {
                    addSummaryBatterRow(holder.layoutBatters, parts[6], parts[7], parts[8])
                }

                holder.tvBowlerName.text = parts[9]
                holder.tvBowlerStats.text = "${parts[10]}-${parts[11]}-${parts[12]}-${parts[13]}"

            } catch (_: Exception) {
                holder.tvOverNum.text = "Summary"
                holder.tvMatchScore.text = ""
            }
        }

        private fun createDefaultSummaryBallView(ctx: Context, b: String): View {
            val size = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, 22f, ctx.resources.displayMetrics).toInt()
            val frame = FrameLayout(ctx).apply {
                val lp = LinearLayout.LayoutParams(size, size).apply { setMargins(0, 0, 6, 0) }
                layoutParams = lp
            }
            
            val bgColor = when {
                b.startsWith("P") -> "#D81B60".toColorInt()
                b.endsWith("W") -> "#B71C1C".toColorInt()
                b == "6" -> "#2E7D32".toColorInt()
                b == "4" -> "#EF6C00".toColorInt()
                b.endsWith("WD") || b.endsWith("Wd") -> "#FFB300".toColorInt()
                b.endsWith("NB") -> "#5E35B1".toColorInt()
                b.endsWith("LB") -> "#3949AB".toColorInt()
                b.endsWith("B") -> "#546E7A".toColorInt()
                else -> ThemeManager.getThemeColor(ctx, com.google.android.material.R.attr.colorSurfaceVariant)
            }

            val bg = View(ctx).apply {
                background = androidx.appcompat.content.res.AppCompatResources.getDrawable(ctx, R.drawable.circle_bg_grey)
                backgroundTintList = android.content.res.ColorStateList.valueOf(bgColor)
            }
            val tv = TextView(ctx).apply {
                tag = "custom_color"
                text = b
                val isColoredBall = b.startsWith("P") || b == "4" || b == "6" || b.contains("WD", ignoreCase = true) || b.contains("NB") ||
                                    b == "W" || b.endsWith("W") || b.endsWith("LB") || b.endsWith("B")
                setTextColor(if (isColoredBall) Color.WHITE else ThemeManager.getContrastColor(bgColor))
                textSize = 10f
                setTypeface(null, Typeface.BOLD)
                gravity = android.view.Gravity.CENTER
                if (b == "0" || b == ".") text = "•"
            }
            frame.addView(bg)
            frame.addView(tv)
            return frame
        }

        private fun addSummaryBatterRow(container: LinearLayout, name: String, r: String, b: String) {
            val ctx = container.context
            val row = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                setPadding(0, 2, 0, 2)
            }
            val tvName = TextView(ctx).apply {
                text = name
                textSize = 14f
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                setTextColor(ThemeManager.getSeedColor(ctx))
            }
            val tvStats = TextView(ctx).apply {
                text = "$r ($b)"
                textSize = 14f
                setTypeface(null, Typeface.BOLD)
            }
            row.addView(tvName)
            row.addView(tvStats)
            container.addView(row)
        }

        override fun getItemCount(): Int = data.size

        class StandardHolder(v: View) : RecyclerView.ViewHolder(v) {
            val tvOver: TextView = v.findViewById(R.id.tvCommOver)
            val tvBallEvent: TextView = v.findViewById(R.id.tvCommIconText)
            val tvBallText: TextView = v.findViewById(R.id.tvCommText)
            val layoutBall: View = v.findViewById(R.id.layoutCommLeftColumn)

            val layoutInningsHeader: View? = v.findViewById(R.id.layoutInningsHeader)
            val tvInningsTitle: TextView? = v.findViewById(R.id.tvInningsTitle)
            val layoutFactCard: View? = v.findViewById(R.id.layoutFactCard)
            val ivFactIcon: android.widget.ImageView? = v.findViewById(R.id.ivFactIcon)
            val tvFactTag: TextView? = v.findViewById(R.id.tvFactTag)
            val tvFactText: TextView? = v.findViewById(R.id.tvFactText)
            val layoutBallRow: View? = v.findViewById(R.id.layoutBallRow)
        }

        class SummaryHolder(v: View) : RecyclerView.ViewHolder(v) {
            val tvOverNum: TextView = v.findViewById(R.id.tvSummaryOverNum)
            val tvMaidenBadge: TextView = v.findViewById(R.id.tvSummaryMaidenBadge)
            val tvMatchScore: TextView = v.findViewById(R.id.tvSummaryMatchScore)
            val layoutBalls: LinearLayout = v.findViewById(R.id.layoutSummaryBalls)
            val tvTotalRuns: TextView = v.findViewById(R.id.tvSummaryTotalRuns)
            val layoutBatters: LinearLayout = v.findViewById(R.id.layoutSummaryBatters)
            val tvBowlerName: TextView = v.findViewById(R.id.tvSummaryBowlerName)
            val tvBowlerStats: TextView = v.findViewById(R.id.tvSummaryBowlerStats)
        }
    }
}
