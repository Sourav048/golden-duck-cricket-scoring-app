export default {
  async fetch(request, env) {
    if (request.method !== "POST") {
      return new Response("Method Not Allowed", { status: 405 });
    }

    try {
      const payload = await request.json();
      const {
        leagueId,
        fcmTopic,
        type,
        title,
        message,
        senderName,
        senderId,
        senderProfilePic,
        msgId,
        targetRecipientId,
        excludeUserId,
        isPersonalChat,
        matchId,
        isAlertEvent
      } = payload;

      const safeLeague = (leagueId || "").trim();
      const lowerLeague = safeLeague.toLowerCase();
      const topicName = fcmTopic || `league_${lowerLeague.replace(/[^a-zA-Z0-9-_.~%]+/g, "_")}`;
      const tasks = [];

      // 1. OneSignal Dispatch
      const oneSignalAppId = env.ONESIGNAL_APP_ID || "687185da-eba9-45a6-86ff-1ff86a490563";
      let oneSignalApiKey = env.ONESIGNAL_REST_API_KEY || "";
      if (oneSignalApiKey.startsWith("Key ")) {
        oneSignalApiKey = oneSignalApiKey.substring(4).trim();
      }

      if (oneSignalApiKey) {
        const filters = [];
        if (targetRecipientId) {
          filters.push({ field: "tag", key: "user_id", relation: "=", value: targetRecipientId });
        } else {
          // Check all possible tag variations used across app versions
          filters.push({ field: "tag", key: `league_${lowerLeague}`, relation: "exists" });
          filters.push({ operator: "OR" });
          filters.push({ field: "tag", key: `league_${safeLeague}`, relation: "exists" });
          filters.push({ operator: "OR" });
          filters.push({ field: "tag", key: safeLeague, relation: "exists" });
          filters.push({ operator: "OR" });
          filters.push({ field: "tag", key: lowerLeague, relation: "exists" });
          filters.push({ operator: "OR" });
          filters.push({ field: "tag", key: "leagues", relation: "contains", value: `,${safeLeague},` });
          filters.push({ operator: "OR" });
          filters.push({ field: "tag", key: "leagues", relation: "contains", value: `,league_${lowerLeague},` });

          if (excludeUserId) {
            filters.push({ operator: "AND" });
            filters.push({ field: "tag", key: "user_id", relation: "!=", value: excludeUserId });
          }
        }

        const osBody = {
          app_id: oneSignalAppId,
          filters: filters,
          headings: { en: title || senderName || "League Update" },
          contents: { en: message || "" },
          data: {
            type: type || "CHAT",
            leagueId: safeLeague,
            fcmTopic: topicName,
            matchId: matchId || "",
            messageText: message || "",
            msgId: msgId || "",
            senderId: senderId || "",
            senderName: senderName || "",
            senderProfilePic: senderProfilePic || "",
            targetRecipientId: targetRecipientId || "",
            isPersonalChat: !!isPersonalChat,
            isAlertEvent: !!isAlertEvent
          },
          priority: 10
        };

        tasks.push(
          fetch("https://onesignal.com/api/v1/notifications", {
            method: "POST",
            headers: {
              "Content-Type": "application/json",
              "Authorization": `Key ${oneSignalApiKey}`
            },
            body: JSON.stringify(osBody)
          }).then(r => r.json()).catch(e => ({ error: e.message }))
        );
      }

      const results = await Promise.all(tasks);
      return new Response(JSON.stringify({ success: true, topic: topicName, results }), {
        headers: { "Content-Type": "application/json" }
      });
    } catch (err) {
      return new Response(JSON.stringify({ error: err.message }), {
        status: 500,
        headers: { "Content-Type": "application/json" }
      });
    }
  }
};
