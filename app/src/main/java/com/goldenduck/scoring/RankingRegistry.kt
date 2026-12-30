package com.goldenduck.scoring

import android.content.Context
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.util.TypedValue
import android.widget.TextView
import com.google.android.material.imageview.ShapeableImageView
import java.util.concurrent.CopyOnWriteArrayList

object RankingRegistry {
    @Volatile
    var topOverallId: String? = null
    @Volatile
    var topBattingId: String? = null
    @Volatile
    var topBowlingId: String? = null

    @Volatile
    var topOverallName: String? = null
    @Volatile
    var topBattingName: String? = null
    @Volatile
    var topBowlingName: String? = null

    var top3OverallIds: MutableList<String?> = CopyOnWriteArrayList()
    var top3BattingIds: MutableList<String?> = CopyOnWriteArrayList()
    var top3BowlingIds: MutableList<String?> = CopyOnWriteArrayList()

    var cachedGold: Int = 0
    var cachedOrange: Int = 0
    var cachedPurple: Int = 0
    private var cachedDefaultText: Int = 0
    private var lastThemeConfig: Int = -1

    private var lastRefreshTime: Long = 0
    private val REFRESH_COOLDOWN = 5_000L // 5 seconds

    @JvmStatic
    fun refresh(context: Context?, callback: OnRankingsLoaded?) {
        if (context == null) return
        
        val now = System.currentTimeMillis()
        if (now - lastRefreshTime < REFRESH_COOLDOWN) {
            callback?.onLoaded()
            return
        }
        lastRefreshTime = now
        
        val appContext = context.applicationContext
        AppDatabase.ioExecutor.execute {
            try {
                // Clear color cache to force re-fetch from theme
                cachedGold = 0
                lastThemeConfig = -1

                val db = AppDatabase.getInstance(appContext)
                val gId = GullySyncManager.getCurrentGullyId(appContext) ?: "local"
                
                // CRITICAL SAFETY: Wrap stats fetching in try-catch
                try {
                    PhotoUtils.syncAllPlayerPhotos(appContext)
                    db.statsDao().fixOrphanMatchStats()
                    db.statsDao().fixMismatchedGullyMatchStats()
                    val overall = db.statsDao().getOverallRankings(gId) ?: emptyList()
                    val batting = db.statsDao().getBattingRankings(gId) ?: emptyList()
                    val bowling = db.statsDao().getBowlingRankings(gId) ?: emptyList()

                    val newTop3Overall = CopyOnWriteArrayList<String?>()
                    val newTop3Batting = CopyOnWriteArrayList<String?>()
                    val newTop3Bowling = CopyOnWriteArrayList<String?>()

                    overall.take(3).forEach { it?.playerId?.let { id -> newTop3Overall.add(id) } }
                    batting.take(3).forEach { it?.playerId?.let { id -> newTop3Batting.add(id) } }
                    bowling.take(3).forEach { it?.playerId?.let { id -> newTop3Bowling.add(id) } }

                    topOverallId = overall.firstOrNull()?.playerId
                    topOverallName = overall.firstOrNull()?.playerName

                    topBattingId = batting.firstOrNull()?.playerId
                    topBattingName = batting.firstOrNull()?.playerName

                    topBowlingId = bowling.firstOrNull()?.playerId
                    topBowlingName = bowling.firstOrNull()?.playerName

                    top3OverallIds = newTop3Overall
                    top3BattingIds = newTop3Batting
                    top3BowlingIds = newTop3Bowling
                } catch (e: Exception) {
                    Log.e("RANKING", "Stats DAO fetch failed: ${e.message}")
                }

            } catch (e: Exception) {
                Log.e("RANKING", "Refresh failed: ${e.message}")
            }
            callback?.let {
                Handler(Looper.getMainLooper()).post { it.onLoaded() }
            }
        }
    }

    @JvmStatic
    fun applyPrestige(playerId: String?, tvName: TextView?, ivPhoto: ShapeableImageView?, overrideDefaultColor: Int? = null) {
        val cleanName = tvName?.text?.toString()?.replace("*", "")?.trim()
        applyPrestigeInternal(playerId, cleanName, tvName, ivPhoto, overrideDefaultColor)
    }

    @JvmStatic
    fun applyPrestigeByName(playerName: String?, tvName: TextView?, overrideDefaultColor: Int? = null) {
        val cleanName = playerName?.replace("*", "")?.trim()
        applyPrestigeInternal(null, cleanName, tvName, null, overrideDefaultColor)
    }

    @JvmStatic
    fun getColorForPlayer(context: Context, playerId: String?, playerName: String?): Int {
        ensureColorsCached(context)
        val cleanName = playerName?.replace("*", "")?.trim()
        
        return when {
            playerId != null -> {
                val c = when (playerId) {
                    topOverallId -> cachedGold
                    topBattingId -> cachedOrange
                    topBowlingId -> cachedPurple
                    else -> 0
                }
                if (c != 0) c else {
                    if (cleanName != null) {
                        when (cleanName) {
                            topOverallName -> cachedGold
                            topBattingName -> cachedOrange
                            topBowlingName -> cachedPurple
                            else -> 0
                        }
                    } else 0
                }
            }
            cleanName != null -> {
                when (cleanName) {
                    topOverallName -> cachedGold
                    topBattingName -> cachedOrange
                    topBowlingName -> cachedPurple
                    else -> 0
                }
            }
            else -> 0
        }
    }

    @JvmStatic
    fun getPrestigeGoldColor(context: Context): Int {
        ensureColorsCached(context)
        return cachedGold
    }

    @JvmStatic
    fun getPrestigeOrangeColor(context: Context): Int {
        ensureColorsCached(context)
        return cachedOrange
    }

    @JvmStatic
    fun getPrestigePurpleColor(context: Context): Int {
        ensureColorsCached(context)
        return cachedPurple
    }

    private fun applyPrestigeInternal(playerId: String?, playerName: String?, tvName: TextView?, ivPhoto: ShapeableImageView?, overrideDefaultColor: Int? = null) {
        val name = tvName ?: return
        val context = name.context
        
        ensureColorsCached(context)

        val defaultColorToUse = overrideDefaultColor ?: cachedDefaultText
        val cleanName = playerName?.replace("*", "")?.trim()

        val color = when {
            // Priority 1: Match by Unique ID
            playerId != null -> {
                val c = when (playerId) {
                    topOverallId -> cachedGold
                    topBattingId -> cachedOrange
                    topBowlingId -> cachedPurple
                    else -> 0
                }
                if (c != 0) c else {
                    if (cleanName != null) {
                        when {
                            cleanName.equals(topOverallName, ignoreCase = true) -> cachedGold
                            cleanName.equals(topBattingName, ignoreCase = true) -> cachedOrange
                            cleanName.equals(topBowlingName, ignoreCase = true) -> cachedPurple
                            else -> 0
                        }
                    } else 0
                }
            }
            // Priority 2: Fallback to Name matching only if ID is unavailable
            cleanName != null -> {
                when {
                    cleanName.equals(topOverallName, ignoreCase = true) -> cachedGold
                    cleanName.equals(topBattingName, ignoreCase = true) -> cachedOrange
                    cleanName.equals(topBowlingName, ignoreCase = true) -> cachedPurple
                    else -> 0
                }
            }
            else -> 0
        }

        // ALWAYS clear shadows to prevent "smudge" recycling bugs
        name.setShadowLayer(0f, 0f, 0f, 0)

        if ((color != 0) && !name.text.isNullOrEmpty()) {
            name.setTextColor(color)
            
            ivPhoto?.let {
                it.strokeWidth = 18f
                it.strokeColor = ColorStateList.valueOf(color)
            }
        } else {
            // Reset to the specified default color if not prestige
            name.setTextColor(defaultColorToUse)
            ivPhoto?.let {
                it.strokeWidth = 0f
                it.strokeColor = ColorStateList.valueOf(android.graphics.Color.TRANSPARENT)
            }
        }
    }

    @JvmStatic
    fun isPrestigeColor(color: Int): Boolean {
        if (color == 0) return false
        return color == cachedGold || color == cachedOrange || color == cachedPurple
    }

    private fun ensureColorsCached(context: Context) {
        val currentConfig = context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK
        if (lastThemeConfig == currentConfig && cachedGold != 0) return

        val tv = TypedValue()
        cachedGold = if (context.theme.resolveAttribute(R.attr.prestigeGold, tv, true)) tv.data else -0x2b50c9
        cachedOrange = if (context.theme.resolveAttribute(R.attr.prestigeOrange, tv, true)) tv.data else -0x109400
        cachedPurple = if (context.theme.resolveAttribute(R.attr.prestigePurple, tv, true)) tv.data else -0xa5ff80
        
        cachedDefaultText = if (context.theme.resolveAttribute(com.google.android.material.R.attr.colorOnSurface, tv, true)) {
            tv.data
        } else {
            if (currentConfig == Configuration.UI_MODE_NIGHT_YES) -0x1 else -0x1000000
        }
        
        lastThemeConfig = currentConfig
    }

    fun interface OnRankingsLoaded {
        fun onLoaded()
    }
}
