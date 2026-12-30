package com.goldenduck.scoring

import android.content.Context
import android.util.Log
import com.google.firebase.messaging.FirebaseMessagingService
import com.google.firebase.messaging.RemoteMessage
import java.util.concurrent.Executors

/**
 * Handles incoming Firebase Cloud Messaging (FCM) high-priority data payloads.
 * Delivers instant background notifications via Google Play Services without tag limits.
 */
class ScoringFirebaseMessagingService : FirebaseMessagingService() {

    companion object {
        private const val TAG = "ScoringFCM"
        private val executor = Executors.newSingleThreadExecutor()
    }

    override fun onNewToken(token: String) {
        super.onNewToken(token)
        Log.d(TAG, "FCM registration token refreshed: $token")
        try {
            val allGullies = GullyHistoryManager.getGullies(this)
            val gullyPrefs = getSharedPreferences("gully_prefs", Context.MODE_PRIVATE)
            val myUserId = gullyPrefs.getString("chat_sender_id", null) ?: ScoringApp.instance?.getOrCreateUserId()
            LeagueNotificationManager.syncAllSubscribedLeagues(this, allGullies.map { it.id }, myUserId)
        } catch (e: Exception) {
            Log.e(TAG, "Error resyncing league topics on token refresh: ${e.message}")
        }
    }

    override fun onMessageReceived(remoteMessage: RemoteMessage) {
        super.onMessageReceived(remoteMessage)

        val data = remoteMessage.data
        if (data.isEmpty()) {
            Log.d(TAG, "Received FCM message with empty data payload")
            return
        }

        val type = data["type"]
        val rawLeagueId = data["leagueId"]
        val leagueId = if (rawLeagueId.isNullOrBlank()) null else if (rawLeagueId.trim().equals("local", ignoreCase = true)) "local" else rawLeagueId.trim().uppercase()
        val matchId = data["matchId"]
        val isAlertEvent = data["isAlertEvent"]?.toBooleanStrictOrNull() ?: false

        Log.d(TAG, "FCM notification received: type=$type, leagueId=$leagueId, matchId=$matchId, isAlertEvent=$isAlertEvent")

        if (type == "MATCH" && !matchId.isNullOrEmpty()) {
            val title = data["title"] ?: remoteMessage.notification?.title ?: "Live Match Update"
            val body = data["message"] ?: remoteMessage.notification?.body ?: ""

            executor.execute {
                try {
                    AppNotificationServiceExtension.postOrUpdateMatchNotification(
                        context = applicationContext,
                        leagueId = leagueId,
                        matchId = matchId,
                        title = title,
                        body = body,
                        isAlertEvent = isAlertEvent
                    )
                } catch (e: Throwable) {
                    Log.e(TAG, "Error handling FCM match notification: ${e.message}", e)
                }
            }
            return
        }

        if (type == "CHAT" && !leagueId.isNullOrEmpty()) {
            val senderName = data["senderName"] ?: data["title"]
            val messageText = data["messageText"] ?: data["message"]
            val senderId = data["senderId"]
            val senderProfilePic = data["senderProfilePic"]
            val msgId = data["msgId"]
            val targetRecipientId = data["targetRecipientId"] ?: data["replyRecipientId"]
            val isPersonalChat = data["isPersonalChat"]?.toBooleanStrictOrNull() ?: false

            // Do NOT generate an unread notification for messages sent by MYSELF
            val gullyPrefs = applicationContext.getSharedPreferences("gully_prefs", Context.MODE_PRIVATE)
            val myUserId = gullyPrefs.getString("chat_sender_id", null) ?: ScoringApp.instance?.getOrCreateUserId()
            if (!myUserId.isNullOrEmpty() && senderId == myUserId) {
                Log.d(TAG, "Ignoring FCM notification for self-sent message.")
                return
            }

            // ChatNotificationHelper contains thread-safe deduplication by msgId
            executor.execute {
                try {
                    ChatNotificationHelper.handleIncomingChatMessage(
                        context = applicationContext,
                        leagueId = leagueId,
                        senderName = senderName ?: "Member",
                        messageContent = messageText ?: remoteMessage.notification?.body ?: "",
                        replyRecipientId = targetRecipientId,
                        isPersonalChat = isPersonalChat,
                        senderProfilePic = senderProfilePic,
                        senderId = senderId,
                        msgId = msgId
                    )
                } catch (e: Throwable) {
                    Log.e(TAG, "Error handling FCM chat notification: ${e.message}", e)
                }
            }
        }
    }
}
