package com.grid07.api.service;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Set;

/**
 * NotificationScheduler – Phase 3 CRON Sweeper
 *
 * Runs every 5 minutes (simulating a 15-min production sweep).
 * Scans all users with pending notifications in Redis, pops the messages,
 * logs a summarised notification, and clears the list.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class NotificationScheduler {

    private final RedisGuardrailService redisGuardrailService;

    /**
     * Scheduled every 5 minutes.
     * cron = "0 *\/5 * * * *"  → every 5 minutes at second 0.
     */
    @Scheduled(cron = "0 */5 * * * *")
    public void sweepPendingNotifications() {
        log.info("[CRON] Starting pending notification sweep...");

        Set<String> pendingKeys = redisGuardrailService.getPendingNotifKeys();
        if (pendingKeys == null || pendingKeys.isEmpty()) {
            log.info("[CRON] No pending notifications found.");
            return;
        }

        for (String pendingKey : pendingKeys) {
            // Extract userId from key pattern: user:{id}:pending_notifs
            String userId = extractUserId(pendingKey);

            List<String> messages = redisGuardrailService.drainPendingNotifs(pendingKey);
            if (messages.isEmpty()) continue;

            // Build summarised message
            String summary = buildSummary(messages);
            log.info("[CRON] Summarized Push Notification for User {}: {}", userId, summary);
        }

        log.info("[CRON] Notification sweep complete.");
    }

    /**
     * Builds a human-readable summary from a list of notification messages.
     * E.g., ["Bot Alpha replied", "Bot Beta replied", "Bot Gamma replied"]
     *   →  "Bot Alpha and 2 others interacted with your posts."
     */
    private String buildSummary(List<String> messages) {
        if (messages.size() == 1) {
            return messages.get(0) + ".";
        }
        return messages.get(0) + " and " + (messages.size() - 1) + " others interacted with your posts.";
    }

    private String extractUserId(String key) {
        // key format: user:{id}:pending_notifs
        String[] parts = key.split(":");
        return parts.length >= 2 ? parts[1] : "unknown";
    }
}
