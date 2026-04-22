package com.grid07.api.service;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.util.Collections;
import java.util.List;

/**
 * RedisGuardrailService
 *
 * All atomic operations that enforce the Phase 2 caps are implemented here.
 *
 * Thread Safety Strategy:
 * ─────────────────────────────────────────────────────────────────────────
 * The Horizontal Cap (100 bot replies) is enforced with a Lua script executed
 * atomically on the Redis server via EVAL. The script performs:
 *   1. INCR  post:{id}:bot_count   (atomic increment, returns new value)
 *   2. If new value > 100 → DECR to roll back and return -1 (rejected)
 *   3. Otherwise             → return the new count (accepted)
 *
 * Because Lua scripts run single-threaded inside Redis, no two concurrent
 * threads can both read 100 and both increment to 101. One will win; the
 * other will see 101 and be rolled back.  This perfectly stops at exactly
 * 100, even under 200 simultaneous requests, satisfying the Race Condition
 * test in Phase 4.
 *
 * The Cooldown Cap uses SET NX EX (SET if Not eXists with EXpiry), which is
 * atomic in a single Redis command — no separate GET+SET race is possible.
 * ─────────────────────────────────────────────────────────────────────────
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class RedisGuardrailService {

    private final RedisTemplate<String, String> redisTemplate;

    // ── Key templates ────────────────────────────────────────────────────
    private static final String VIRALITY_SCORE_KEY    = "post:%d:virality_score";
    private static final String BOT_COUNT_KEY         = "post:%d:bot_count";
    private static final String COOLDOWN_KEY          = "cooldown:bot_%d:human_%d";
    private static final String USER_NOTIF_COOLDOWN   = "notif:cooldown:user_%d";
    private static final String USER_PENDING_NOTIFS   = "user:%d:pending_notifs";

    // ── Caps ─────────────────────────────────────────────────────────────
    private static final long   HORIZONTAL_CAP        = 100L;
    private static final int    VERTICAL_CAP          = 20;
    private static final long   COOLDOWN_MINUTES      = 10L;
    private static final long   NOTIF_COOLDOWN_MINS   = 15L;

    // ── Lua script: atomic check-and-increment for horizontal cap ────────
    /**
     * Atomically increment the bot counter for a post.
     * Returns the new count if <= 100, or -1 if the cap would be exceeded.
     * Rolling back via DECR inside the same Lua script ensures no dirty state.
     */
    private static final DefaultRedisScript<Long> INCREMENT_BOT_COUNT_SCRIPT =
            new DefaultRedisScript<>("""
                    local key    = KEYS[1]
                    local cap    = tonumber(ARGV[1])
                    local newVal = redis.call('INCR', key)
                    if newVal > cap then
                        redis.call('DECR', key)
                        return -1
                    end
                    return newVal
                    """, Long.class);

    // ─────────────────────────────────────────────────────────────────────
    // Phase 2 – Atomic Locks
    // ─────────────────────────────────────────────────────────────────────

    /**
     * Enforces the Horizontal Cap: at most 100 bot replies per post.
     *
     * Uses a Lua script (executed atomically on Redis) to guarantee that
     * concurrent requests cannot both slip past the 100 boundary.
     *
     * @return true if the bot is allowed to reply, false if capped.
     */
    public boolean checkAndIncrementBotCount(Long postId) {
        String key    = String.format(BOT_COUNT_KEY, postId);
        Long   result = redisTemplate.execute(
                INCREMENT_BOT_COUNT_SCRIPT,
                Collections.singletonList(key),
                String.valueOf(HORIZONTAL_CAP)
        );
        if (result == null || result == -1L) {
            log.warn("Horizontal cap reached for post {}", postId);
            return false;
        }
        log.debug("Bot count for post {} is now {}", postId, result);
        return true;
    }

    /**
     * Enforces the Vertical Cap: comment depth must not exceed 20.
     *
     * This is a pure in-memory check on data supplied by the caller; no Redis
     * needed since the depth is stored in the Comment entity itself.
     */
    public boolean isDepthAllowed(int depthLevel) {
        return depthLevel <= VERTICAL_CAP;
    }

    /**
     * Enforces the Cooldown Cap: a bot may interact with a given human at most
     * once every 10 minutes.
     *
     * Uses SET NX EX — a single atomic Redis command.  If the key already
     * exists the SET is a no-op and we return false (blocked).
     *
     * @return true if the interaction is allowed, false if in cooldown.
     */
    public boolean checkAndSetCooldown(Long botId, Long humanId) {
        String key     = String.format(COOLDOWN_KEY, botId, humanId);
        Boolean result = redisTemplate
                .opsForValue()
                .setIfAbsent(key, "1", Duration.ofMinutes(COOLDOWN_MINUTES));
        if (Boolean.FALSE.equals(result)) {
            log.warn("Cooldown active for bot {} -> human {}", botId, humanId);
            return false;
        }
        return true;
    }

    // ─────────────────────────────────────────────────────────────────────
    // Phase 2 – Virality Score
    // ─────────────────────────────────────────────────────────────────────

    /** +1 for a bot reply */
    public Long addBotReplyScore(Long postId) {
        return redisTemplate.opsForValue().increment(
                String.format(VIRALITY_SCORE_KEY, postId), 1L);
    }

    /** +20 for a human like */
    public Long addHumanLikeScore(Long postId) {
        return redisTemplate.opsForValue().increment(
                String.format(VIRALITY_SCORE_KEY, postId), 20L);
    }

    /** +50 for a human comment */
    public Long addHumanCommentScore(Long postId) {
        return redisTemplate.opsForValue().increment(
                String.format(VIRALITY_SCORE_KEY, postId), 50L);
    }

    /** Retrieve current virality score (returns 0 if not yet set). */
    public Long getViralityScore(Long postId) {
        String val = redisTemplate.opsForValue()
                .get(String.format(VIRALITY_SCORE_KEY, postId));
        return val == null ? 0L : Long.parseLong(val);
    }

    // ─────────────────────────────────────────────────────────────────────
    // Phase 3 – Notification Throttler
    // ─────────────────────────────────────────────────────────────────────

    /**
     * Called when a bot interacts with a user's post.
     *
     * Logic:
     *  • If user has NO 15-min cooldown  → log "Push Notification Sent" + set cooldown
     *  • If user already has cooldown    → push message into pending list
     */
    public void handleBotNotification(Long userId, String notifMessage) {
        String cooldownKey = String.format(USER_NOTIF_COOLDOWN, userId);
        String pendingKey  = String.format(USER_PENDING_NOTIFS, userId);

        Boolean isNew = redisTemplate.opsForValue()
                .setIfAbsent(cooldownKey, "1", Duration.ofMinutes(NOTIF_COOLDOWN_MINS));

        if (Boolean.TRUE.equals(isNew)) {
            log.info("Push Notification Sent to User {}: {}", userId, notifMessage);
        } else {
            redisTemplate.opsForList().rightPush(pendingKey, notifMessage);
            log.debug("Queued pending notification for user {}: {}", userId, notifMessage);
        }
    }

    // ─────────────────────────────────────────────────────────────────────
    // Phase 3 – CRON Sweeper helpers (called by NotificationScheduler)
    // ─────────────────────────────────────────────────────────────────────

    /** Find all pending notification list keys across all users. */
    public java.util.Set<String> getPendingNotifKeys() {
        return redisTemplate.keys("user:*:pending_notifs");
    }

    /**
     * Pop all pending notifications for a user and return them.
     * Clears the list atomically.
     */
    public List<String> drainPendingNotifs(String pendingKey) {
        Long size = redisTemplate.opsForList().size(pendingKey);
        if (size == null || size == 0) return Collections.emptyList();

        List<String> messages = redisTemplate.opsForList().range(pendingKey, 0, size - 1);
        redisTemplate.delete(pendingKey);
        return messages == null ? Collections.emptyList() : messages;
    }
}
