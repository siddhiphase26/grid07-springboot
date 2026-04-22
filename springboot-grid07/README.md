# Grid07 – Spring Boot API with Redis Guardrails

A high-performance Spring Boot 3 microservice featuring a Redis virality engine, atomic concurrency locks, and a smart notification batching system.

---

## Tech Stack

| Layer | Technology |
|---|---|
| Language | Java 17 |
| Framework | Spring Boot 3.2 |
| Database | PostgreSQL 16 |
| Cache / Guardrails | Redis 7 (via Spring Data Redis + Lettuce) |
| ORM | JPA / Hibernate |
| Containerisation | Docker Compose |

---

## Quick Start

### 1. Start infrastructure
```bash
docker-compose up -d
```
This brings up PostgreSQL on `5432` and Redis on `6379`. Hibernate auto-creates the schema on first boot.

### 2. Run the application
```bash
./mvnw spring-boot:run
```
The API is available at `http://localhost:8080`.

### 3. Import Postman collection
Import `Grid07_API.postman_collection.json` into Postman and set the collection variables (`base_url`, `post_id`, `user_id`, `bot_id`) before testing.

---

## API Endpoints

| Method | Path | Description |
|---|---|---|
| POST | `/api/seed/users` | Create a test user |
| POST | `/api/seed/bots` | Create a test bot |
| POST | `/api/posts` | Create a new post |
| GET | `/api/posts/{postId}` | Get post + virality score |
| POST | `/api/posts/{postId}/like` | Human likes a post (+20 virality) |
| POST | `/api/posts/{postId}/comments` | Add a comment (guardrails enforced for bots) |

---

## Architecture Overview

```
Client Request
      │
      ▼
 PostController / CommentController
      │
      ▼
 CommentService
      │
      ├─── RedisGuardrailService  ◄─── Redis (gatekeeper)
      │         │
      │    [All checks pass?]
      │         │ Yes
      ▼         ▼
  CommentRepository ──► PostgreSQL (source of truth)
```

**Redis is the gatekeeper. PostgreSQL is the source of truth.**
Database writes only happen after all Redis guardrails approve the request.

---

## Phase 2 – Thread Safety for Atomic Locks

This is the most critical section of the implementation.

### The Problem: Race Conditions
Under 200 concurrent bot comment requests, a naive GET → check → INCR sequence in Java would fail:

```
Thread 1: GET bot_count → 99 → (context switch)
Thread 2: GET bot_count → 99 → INCR → 100 ✅
Thread 1:                      INCR → 101 ❌ ← race condition!
```

### The Solution: Lua Script Executed Atomically on Redis

All three guardrails use Redis atomic primitives:

#### 1. Horizontal Cap (100 bot replies) — Lua Script via EVAL
```lua
local key    = KEYS[1]
local cap    = tonumber(ARGV[1])
local newVal = redis.call('INCR', key)
if newVal > cap then
    redis.call('DECR', key)   -- roll back
    return -1                  -- rejected
end
return newVal                  -- accepted
```

Redis executes Lua scripts **single-threaded and atomically**. No two threads can both see 100 and both increment to 101 — one will win with 100 (accepted), the other will see 101, roll back to 100, and return -1 (rejected). The counter stays exactly at 100 under 200 concurrent requests.

This is implemented via Spring Data Redis's `execute(RedisScript<T>, ...)`.

#### 2. Cooldown Cap (bot→human, 10 min) — SET NX EX
```
SET cooldown:bot_1:human_1 1 NX EX 600
```
`SET NX` (Set if Not eXists) is a **single atomic Redis command** — there is no separate GET + SET window for a race condition to exploit. Returns `null` (key existed → blocked) or `OK` (key set → allowed).

#### 3. Vertical Cap (depth ≤ 20)
Pure value comparison on the `depthLevel` field from the incoming request. No Redis needed — checked before any Redis writes occur.

### Fail-Fast Order
Guardrail checks execute in this order before any DB write:
1. **Vertical Cap** (cheapest — no Redis)
2. **Cooldown Cap** (SET NX EX — single atomic Redis command)
3. **Horizontal Cap** (Lua script — most expensive, runs last)

If any check fails, a `429 Too Many Requests` is returned immediately and no DB transaction is opened.

---

## Phase 3 – Notification Engine

### Throttler
When a bot interacts with a user's post:
- If user has **no** 15-min cooldown key → log `"Push Notification Sent to User {id}"` + set cooldown
- If user **has** a cooldown key → push message into `user:{id}:pending_notifs` Redis List

### CRON Sweeper (`NotificationScheduler`)
- Runs every **5 minutes** (simulating 15-min production sweep)
- Scans all `user:*:pending_notifs` keys
- Pops all messages, builds a summary, logs:
  ```
  Summarized Push Notification for User 1: Bot Alpha and 3 others interacted with your posts.
  ```
- Deletes the Redis list for that user

---

## Phase 4 – Corner Cases

| Test | How it's handled |
|---|---|
| **Race Condition (200 concurrent bots)** | Lua script atomic INCR with rollback — stops exactly at 100 |
| **Statelessness** | Zero Java in-memory state — all counters/cooldowns/lists in Redis only |
| **Data Integrity** | Redis guardrail checks run before `@Transactional` DB writes — DB is never written if guardrails reject |

---

## Redis Key Reference

| Key | Type | Purpose |
|---|---|---|
| `post:{id}:virality_score` | String (counter) | Running virality score |
| `post:{id}:bot_count` | String (counter) | Total bot replies on a post |
| `cooldown:bot_{id}:human_{id}` | String (TTL 10 min) | Bot→Human interaction cooldown |
| `notif:cooldown:user_{id}` | String (TTL 15 min) | Per-user notification cooldown |
| `user:{id}:pending_notifs` | List | Queued notification strings |
