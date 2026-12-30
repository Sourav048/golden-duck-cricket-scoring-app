package com.goldenduck.scoring

import android.content.Context
import android.util.Log
import com.google.firebase.messaging.FirebaseMessaging
import com.onesignal.OneSignal
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors

/**
 * Manages OneSignal Tags and App-to-App Notifications via Cloudflare Worker Relay.
 *
 * Removes client-side OneSignal REST API key exposure and uses individual OneSignal tags
 * per league ("league_<id>" = "1") to avoid the 128-character tag truncation limit.
 */
object LeagueNotificationManager {
    private const val TAG = "LeagueNotify"
    private val executor = Executors.newCachedThreadPool()

    // Deployed Cloudflare Worker Relay URL
    private const val RELAY_URL = "https://scoring-notification-relay.souravknhpi048.workers.dev"
    // Optional secret key matching RELAY_SECRET in Cloudflare Worker environment variables
    private const val RELAY_SECRET = ""

    private fun getCanonicalLeagueTag(leagueId: String): String {
        val trimmed = leagueId.trim().lowercase()
        val snake = trimmed.replace("\\s+".toRegex(), "_")
        return "league_$snake"
    }

    /**
     * Converts any league ID into a safe FCM topic string matching [a-zA-Z0-9-_.~%]+
     */
    fun getSafeFcmTopic(leagueId: String): String {
        val sanitized = leagueId.trim().lowercase()
            .replace("[^a-zA-Z0-9-_.~%]+".toRegex(), "_")
        return "league_$sanitized"
    }

    /**
     * Subscribes the user to a specific league via FCM Topic and OneSignal tags.
     */
    fun subscribeToLeague(leagueId: String, userId: String? = null, context: Context? = null) {
        if (leagueId.isBlank()) return
        val tag = getCanonicalLeagueTag(leagueId)
        val fcmTopic = getSafeFcmTopic(leagueId)
        val trimmed = leagueId.trim()
        val effectiveUserId = if (!userId.isNullOrEmpty()) userId else ScoringApp.instance?.getOrCreateUserId()

        // 1. Subscribe to FCM Topic (Unlimited, zero tag caps, native Play Services background wake)
        try {
            FirebaseMessaging.getInstance().subscribeToTopic(fcmTopic)
                .addOnSuccessListener {
                    Log.d(TAG, "Successfully subscribed to FCM topic: $fcmTopic")
                }
                .addOnFailureListener { e ->
                    Log.w(TAG, "Failed to subscribe to FCM topic $fcmTopic: ${e.message}")
                }
        } catch (e: Exception) {
            Log.e(TAG, "Error subscribing to FCM topic: ${e.message}")
        }

        // 2. Maintain OneSignal Tags for backward compatibility
        try {
            // Clean up legacy consolidated "leagues" string tag if present
            try { OneSignal.User.removeTag("leagues") } catch (_: Exception) {}

            OneSignal.User.addTag(tag, "1")
            OneSignal.User.addTag("league_$trimmed", "1")
            OneSignal.User.addTag(trimmed, "1")
            if (!effectiveUserId.isNullOrEmpty()) {
                OneSignal.User.addTag("user_id", effectiveUserId)
            }
            Log.d(TAG, "Subscribed to league tags: $tag, league_$trimmed, $trimmed for user $effectiveUserId")
        } catch (e: Exception) {
            Log.e(TAG, "Error subscribing to league tags: ${e.message}")
        }
    }

    /**
     * Unsubscribes the user from a specific league topic and tag.
     */
    fun unsubscribeFromLeague(leagueId: String, context: Context? = null) {
        if (leagueId.isBlank()) return
        val tag = getCanonicalLeagueTag(leagueId)
        val fcmTopic = getSafeFcmTopic(leagueId)

        // 1. Unsubscribe from FCM Topic
        try {
            FirebaseMessaging.getInstance().unsubscribeFromTopic(fcmTopic)
                .addOnSuccessListener {
                    Log.d(TAG, "Unsubscribed from FCM topic: $fcmTopic")
                }
                .addOnFailureListener { e ->
                    Log.w(TAG, "Failed to unsubscribe from FCM topic $fcmTopic: ${e.message}")
                }
        } catch (e: Exception) {
            Log.e(TAG, "Error unsubscribing from FCM topic: ${e.message}")
        }

        // 2. Remove OneSignal tag
        OneSignal.User.removeTag(tag)
        Log.d(TAG, "Unsubscribed from league tag: $tag")
    }

    /**
     * Syncs all joined leagues by subscribing to individual tag keys for each league.
     */
    fun syncAllSubscribedLeagues(context: Context, leagueIds: List<String>, userId: String? = null) {
        if (!userId.isNullOrEmpty()) {
            OneSignal.User.addTag("user_id", userId)
        }
        // Clean legacy string tag key
        try { OneSignal.User.removeTag("leagues") } catch (_: Exception) {}

        leagueIds.forEach { subscribeToLeague(it, userId, context) }
    }

    /**
     * Sends a match/scorecard push notification via Cloudflare Worker relay.
     */
    fun sendLeagueNotification(
        leagueId: String,
        title: String,
        body: String,
        matchId: String? = null,
        isAlertEvent: Boolean = false
    ) {
        val payload = JSONObject().apply {
            put("leagueId", leagueId)
            put("fcmTopic", getSafeFcmTopic(leagueId))
            put("title", title)
            put("message", body)
            put("type", "MATCH")
            put("matchId", matchId ?: "")
            put("isAlertEvent", isAlertEvent)
        }
        dispatchToRelay(payload)
    }

    /**
     * Sends a chat push notification via Cloudflare Worker relay.
     */
    fun sendLeagueChatNotification(
        leagueId: String,
        senderName: String,
        messageText: String,
        senderId: String? = null,
        targetRecipientId: String? = null,
        recipientSenderLabel: String? = null,
        isPersonalChat: Boolean = false,
        senderProfilePic: String? = null,
        msgId: String? = null
    ) {
        val hasTargetRecipient = !targetRecipientId.isNullOrEmpty() && targetRecipientId != senderId

        if (hasTargetRecipient) {
            val recipientLabel = recipientSenderLabel ?: "$senderName(Mentioned You🗣️🗣️)"

            // 1. Target recipient who was mentioned or replied to
            val payloadMentioned = JSONObject().apply {
                put("leagueId", leagueId)
                put("fcmTopic", getSafeFcmTopic(leagueId))
                put("title", recipientLabel)
                put("message", messageText)
                put("messageText", messageText)
                put("type", "CHAT")
                put("senderId", senderId ?: "")
                put("senderName", recipientLabel)
                put("senderProfilePic", senderProfilePic ?: "")
                put("msgId", msgId ?: "")
                put("targetRecipientId", targetRecipientId)
                put("isPersonalChat", isPersonalChat)
            }
            dispatchToRelay(payloadMentioned)

            // 2. Broadcast to everyone else in the league
            val payloadOthers = JSONObject().apply {
                put("leagueId", leagueId)
                put("fcmTopic", getSafeFcmTopic(leagueId))
                put("title", senderName)
                put("message", messageText)
                put("messageText", messageText)
                put("type", "CHAT")
                put("senderId", senderId ?: "")
                put("senderName", senderName)
                put("senderProfilePic", senderProfilePic ?: "")
                put("msgId", msgId ?: "")
                put("excludeUserId", targetRecipientId)
                put("isPersonalChat", isPersonalChat)
            }
            dispatchToRelay(payloadOthers)
        } else {
            // Normal message broadcast
            val payload = JSONObject().apply {
                put("leagueId", leagueId)
                put("fcmTopic", getSafeFcmTopic(leagueId))
                put("title", senderName)
                put("message", messageText)
                put("messageText", messageText)
                put("type", "CHAT")
                put("senderId", senderId ?: "")
                put("senderName", senderName)
                put("senderProfilePic", senderProfilePic ?: "")
                put("msgId", msgId ?: "")
                put("isPersonalChat", isPersonalChat)
            }
            dispatchToRelay(payload)
        }
    }

    private fun dispatchToRelay(jsonPayload: JSONObject) {
        if (RELAY_URL.contains("workers.dev") && RELAY_URL.contains("golden-duck-relay.workers.dev")) {
            Log.w(TAG, "RELAY_URL is currently using default placeholder. Ensure you replace RELAY_URL with your deployed Cloudflare Worker URL!")
        }

        executor.execute {
            var attempt = 0
            val maxAttempts = 3
            var success = false

            while (attempt < maxAttempts && !success) {
                attempt++
                var conn: HttpURLConnection? = null
                try {
                    conn = (URL(RELAY_URL).openConnection() as HttpURLConnection).apply {
                        requestMethod = "POST"
                        setRequestProperty("Content-Type", "application/json; charset=UTF-8")
                        setRequestProperty("User-Agent", "GoldenDuckApp/7.2 (Android; Dalvik/2.1.0)")
                        if (RELAY_SECRET.isNotBlank()) {
                            setRequestProperty("x-relay-secret", RELAY_SECRET)
                        }
                        connectTimeout = 8000
                        readTimeout = 8000
                        doOutput = true
                    }
                    conn.outputStream.use { os ->
                        os.write(jsonPayload.toString().toByteArray(Charsets.UTF_8))
                    }
                    val code = conn.responseCode
                    if (code in 200..299) {
                        Log.d(TAG, "Notification dispatched to relay successfully on attempt $attempt")
                        success = true
                    } else if (code in 500..599 && attempt < maxAttempts) {
                        Log.w(TAG, "Relay returned HTTP error $code on attempt $attempt, retrying...")
                        try { Thread.sleep(500L * attempt) } catch (_: InterruptedException) {}
                    } else {
                        Log.e(TAG, "Relay returned HTTP error code: $code")
                        break
                    }
                } catch (e: Exception) {
                    Log.e(TAG, "Attempt $attempt failed to dispatch notification to relay: ${e.message}")
                    if (attempt < maxAttempts) {
                        try { Thread.sleep(500L * attempt) } catch (_: InterruptedException) {}
                    }
                } finally {
                    try { conn?.disconnect() } catch (_: Exception) {}
                }
            }
        }
    }
}
