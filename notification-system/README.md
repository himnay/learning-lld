# Notification System

> Design a service that other teams call to notify users by email, SMS, push and in-app messages, with templates, user preferences, priorities, retries, provider failover, rate limits, quiet hours and delivery tracking.

This is an **infrastructure** LLD question. Interviewers probe reliability patterns more than class hierarchies: **at-least-once delivery with idempotency**, **retry with exponential backoff and jitter**, **circuit breakers and failover**, **dead-letter queues**, **rate limiting (token bucket)**, **priority without starvation**, and **concurrency between workers, cancellations and crash recovery**.

---

## Table of Contents

1. [Problem Statement](#1-problem-statement)
2. [Clarifying Questions](#2-clarifying-questions)
3. [Requirements](#3-requirements)
4. [Use Case Diagram](#4-use-case-diagram)
5. [Data Flow Diagram](#5-data-flow-diagram)
6. [Core Entities](#6-core-entities)
7. [Class Diagram](#7-class-diagram)
8. [Sequence Diagram: Send With Failover and Retry](#8-sequence-diagram-send-with-failover-and-retry)
9. [State Machine Diagrams](#9-state-machine-diagrams)
10. [Activity Diagram: One Worker Step](#10-activity-diagram-one-worker-step)
11. [Reliability Patterns in Detail](#11-reliability-patterns-in-detail)
12. [Design Patterns, Principles and Best Practices](#12-design-patterns-principles-and-best-practices)
13. [Concurrency and Thread Safety](#13-concurrency-and-thread-safety)
14. [Edge Cases and Cross-Questions](#14-edge-cases-and-cross-questions)
15. [Scaling to Production](#15-scaling-to-production)
16. [Design Decisions and Trade-offs](#16-design-decisions-and-trade-offs)
17. [Interview Q&A](#17-interview-qa)
    - [Q1. Why is `send` asynchronous?](#q1-why-is-send-asynchronous)
    - [Q2. What delivery guarantee do you give, and why not exactly-once?](#q2-what-delivery-guarantee-do-you-give-and-why-not-exactly-once)
    - [Q3. A worker crashes right after the provider accepted the message. Walk me through recovery.](#q3-a-worker-crashes-right-after-the-provider-accepted-the-message-walk-me-through-recovery)
    - [Q4. What is a fencing token and why do you need it?](#q4-what-is-a-fencing-token-and-why-do-you-need-it)
    - [Q5. How do you choose retry delays, and why jitter?](#q5-how-do-you-choose-retry-delays-and-why-jitter)
    - [Q6. How do the circuit breaker and failover work together?](#q6-how-do-the-circuit-breaker-and-failover-work-together)
    - [Q7. Why don't permanent failures count against the breaker?](#q7-why-dont-permanent-failures-count-against-the-breaker)
    - [Q8. Failover can cause duplicates. Is that acceptable?](#q8-failover-can-cause-duplicates-is-that-acceptable)
    - [Q9. How do priorities work without starving marketing?](#q9-how-do-priorities-work-without-starving-marketing)
    - [Q10. Why a token bucket instead of a fixed window counter?](#q10-why-a-token-bucket-instead-of-a-fixed-window-counter)
    - [Q11. Why drop LOW but defer NORMAL when a user is over the limit?](#q11-why-drop-low-but-defer-normal-when-a-user-is-over-the-limit)
    - [Q12. How are quiet hours computed across time zones and daylight saving time?](#q12-how-are-quiet-hours-computed-across-time-zones-and-daylight-saving-time)
    - [Q13. Why check preferences twice?](#q13-why-check-preferences-twice)
    - [Q14. Why render templates at intake rather than at send time?](#q14-why-render-templates-at-intake-rather-than-at-send-time)
    - [Q15. How do you send a campaign to 10 million users?](#q15-how-do-you-send-a-campaign-to-10-million-users)
    - [Q16. The SMS vendor allows 100 messages per second for the whole account. Where does that limit live?](#q16-the-sms-vendor-allows-100-messages-per-second-for-the-whole-account-where-does-that-limit-live)
    - [Q17. How would you add WhatsApp as a channel?](#q17-how-would-you-add-whatsapp-as-a-channel)
    - [Q18. How would you build digests ("12 people liked your post")?](#q18-how-would-you-build-digests-12-people-liked-your-post)
    - [Q19. Can you guarantee ordering per user?](#q19-can-you-guarantee-ordering-per-user)
    - [Q20. How did you test all of this without real providers?](#q20-how-did-you-test-all-of-this-without-real-providers)
18. [Complexity](#18-complexity)
19. [Interview Plan (60-90 min)](#19-interview-plan-60-90-min)
20. [Project Structure and How to Run](#20-project-structure-and-how-to-run)

---

## 1. Problem Statement

Product services (orders, auth, social, marketing) send a request such as "notify users U1..Un with template `order-shipped`, variables {...}, category TRANSACTIONAL, priority HIGH, on EMAIL and PUSH". The system must render the right template per user and language, respect each user's preferences and quiet hours, deliver through external providers that are sometimes slow or down, never spam or duplicate, and report what happened to every message.

## 2. Clarifying Questions

| Question | Assumption |
|---|---|
| Channels? | EMAIL, SMS, PUSH (all of a user's devices), IN_APP inbox. |
| Synchronous or asynchronous? | Asynchronous: `send` validates and enqueues, workers deliver. |
| Delivery guarantee? | At-least-once internally, effectively-once to the user through provider idempotency keys. |
| Priorities? | CRITICAL (OTP), HIGH (transactional), NORMAL, LOW (marketing). |
| Can users opt out? | Per (category, channel). SECURITY cannot be turned off; MARKETING is opt-in. |
| Quiet hours? | Per user, in the user's time zone; only for channels that buzz (SMS, push); CRITICAL and SECURITY bypass. |
| Rate limits? | Per (user, channel), e.g. 3 SMS per hour. CRITICAL bypasses; LOW is dropped when over the limit; others wait. |
| Scheduling? | `sendAt` in the future; cancellable until sent. |
| Multiple providers? | Yes, primary and backup per channel. |

## 3. Requirements

**Functional**
- Accept requests with idempotency key, recipients, category, priority, template, variables, channels and optional send time.
- Render templates with locale fallback (fr-CA, then fr, then en) and per-recipient profile attributes; escape HTML in email bodies.
- Fan out per recipient, channel and address (every push device).
- Enforce preferences at intake **and again at send time**; suppress unknown users, missing addresses and bounced addresses.
- Deliver with priority, retries, failover, rate limits and quiet hours.
- Cancel scheduled notifications; dead-letter queue with redrive; delivery receipts (delivered, bounced).
- In-app inbox with unread count.

**Non-functional**
- No message is lost: worker crashes are recovered (visibility timeout).
- No duplicates: idempotent intake, provider idempotency keys, fencing tokens.
- CRITICAL is never stuck behind marketing; marketing never starves.
- A broken provider is isolated quickly (circuit breaker) and does not slow everything else.

## 4. Use Case Diagram

```mermaid
flowchart LR
    producer(["Product service"])
    user(["End user"])
    operator(["Operator / on-call"])
    provider(["Email / SMS / push provider"])
    subgraph system ["Notification System"]
        send(["Send notification"])
        schedule(["Schedule / cancel"])
        prefs(["Manage preferences and quiet hours"])
        inbox(["Read in-app inbox"])
        status(["Track delivery status"])
        dlq(["Inspect DLQ and redrive"])
        receipt(["Report delivery receipt"])
    end
    producer --> send
    producer --> schedule
    producer --> status
    user --> prefs
    user --> inbox
    operator --> dlq
    operator --> status
    send --> provider
    provider --> receipt
```

## 5. Data Flow Diagram

```mermaid
flowchart LR
    producer["Product service"] -- "request + idempotency key" --> p1(("1. Validate, de-duplicate"))
    p1 -- "lookup" --> profiles[("User profiles and preferences")]
    p1 -- "lookup" --> templatesDb[("Templates")]
    p1 -- "rendered deliveries" --> queue[("Delivery queue: scheduled heap + priority FIFOs")]
    queue --> p2(("2. Worker: claim, re-check rules"))
    p2 -- "tokens" --> limits[("Rate-limit buckets")]
    p2 -- "send" --> p3(("3. Router: breaker, failover"))
    p3 --> ext["External providers"]
    p3 -- "transient failure" --> queue
    p3 -- "retries exhausted" --> dlq[("Dead-letter queue")]
    p3 -- "outcome" --> statusDb[("Delivery status")]
    ext -- "webhook: delivered / bounced" --> p4(("4. Receipt handler"))
    p4 --> statusDb
    p4 -- "hard bounce" --> suppression[("Suppression list")]
    suppression --> p1
```

## 6. Core Entities

| Entity | Responsibility |
|---|---|
| `NotificationRequest` (record + builder) | Caller input, including idempotency key. |
| `Notification` | Accepted request with its deliveries. |
| `Delivery` | One message to one address on one channel; state machine with fencing tokens. |
| `UserProfile`, `UserDirectory` | Addresses, device tokens, locale, zone, preferences, quiet hours, attributes. |
| `Template`, `TemplateEngine` | Placeholders, locale fallback, escaping, strict variables. |
| `NotificationProvider`, `SendResult` (sealed) | Provider adapter and its three possible outcomes. |
| `ChannelRouter` | Ordered providers per channel, each behind a `CircuitBreaker`. |
| `DeliveryQueue` | Scheduled min-heap plus per-priority FIFOs with smooth weighted round robin. |
| `TokenBucket`, `RateLimiter` | Exact integer token buckets per (user, channel). |
| `BackoffPolicy`, `ExponentialBackoff` | Delay before each retry, optional full jitter. |
| `NotificationService` | Facade: intake, workers, cancel, receipts, DLQ, recovery sweep. |
| `Dispatcher` (internal) | One worker step. |
| `InAppInbox`, `InAppProvider` | Internal channel. |

## 7. Class Diagram

```mermaid
classDiagram
    direction LR
    class NotificationService {
        +send(NotificationRequest) Notification
        +cancel(notificationId) int
        +dispatchDue() int
        +start(workers)
        +recordReceipt(providerMessageId, ReceiptStatus, reason) boolean
        +deadLetters() List
        +redrive(deliveryId)
        +requeueStuck(timeout) int
    }
    class Dispatcher {
        +processNext() boolean
    }
    class DeliveryQueue {
        -PriorityQueue scheduled
        -Map ready
        +offer(Delivery)
        +poll(now) Optional
    }
    class Delivery {
        -DeliveryStatus status
        -int claimToken
        +claim(now) int
        +requeue(token, readyAt, reason) boolean
        +markSent(token, provider, id) boolean
        +finish(token, outcome, reason) boolean
        +reclaimIfStuck(cutoff, now) boolean
    }
    class ChannelRouter {
        +register(NotificationProvider)
        +send(Delivery) Routed
    }
    class CircuitBreaker {
        +tryAcquire() boolean
        +onSuccess()
        +onFailure()
    }
    class NotificationProvider {
        <<interface>>
        +send(Delivery) SendResult
    }
    class SendResult {
        <<sealed>>
    }
    class RateLimiter {
        +tryAcquire(userId, channel, now) Duration
    }
    class TokenBucket
    class BackoffPolicy {
        <<interface>>
        +delayFor(attempt) Duration
    }
    class TemplateEngine {
        +render(id, channel, locale, vars) Message
    }
    class UserProfile {
        +isEnabled(category, channel) boolean
        +addresses(channel) List
    }
    NotificationService *-- DeliveryQueue
    NotificationService *-- Dispatcher
    NotificationService --> TemplateEngine
    NotificationService --> UserDirectory
    NotificationService "1" o-- "*" Notification
    Notification "1" *-- "*" Delivery
    Dispatcher --> DeliveryQueue
    Dispatcher --> ChannelRouter
    Dispatcher --> RateLimiter
    Dispatcher --> BackoffPolicy
    ChannelRouter "1" *-- "*" CircuitBreaker
    ChannelRouter o-- NotificationProvider
    NotificationProvider ..> SendResult
    RateLimiter "1" *-- "*" TokenBucket
    UserDirectory "1" o-- "*" UserProfile
    NotificationProvider <|.. FakeProvider
    NotificationProvider <|.. InAppProvider
    BackoffPolicy <|.. ExponentialBackoff
```

## 8. Sequence Diagram: Send With Failover and Retry

```mermaid
sequenceDiagram
    participant P as Product service
    participant S as NotificationService
    participant Q as DeliveryQueue
    participant W as Worker (Dispatcher)
    participant R as ChannelRouter
    participant A as SMS primary
    participant B as SMS backup
    P->>S: send(request, key)
    S->>S: key seen? same payload: return existing
    S->>S: validate templates, render per user, fan out
    S->>Q: offer(deliveries)
    S-->>P: Notification (async from here on)
    W->>Q: poll(now) by weighted priority
    Q-->>W: delivery
    W->>W: claim() gives fencing token
    W->>W: preferences still on? quiet hours? rate limit?
    W->>R: send(delivery)
    R->>A: send (breaker CLOSED)
    A-->>R: TransientFailure (timeout)
    R->>R: breaker.onFailure()
    R->>B: send (failover, same attempt)
    alt backup accepts
        B-->>R: Sent(messageId)
        R-->>W: Sent via backup
        W->>W: markSent(token)
    else backup fails too
        B-->>R: TransientFailure
        R-->>W: TransientFailure
        W->>Q: requeue at now + backoff(attempt)
        Note over W,Q: after maxAttempts: DEAD_LETTERED
    end
```

## 9. State Machine Diagrams

### Delivery

```mermaid
stateDiagram-v2
    [*] --> QUEUED : accepted
    [*] --> SUPPRESSED : opted out / no address / unknown user / suppression list
    QUEUED --> SENDING : worker claims (new fencing token)
    QUEUED --> CANCELLED : cancel before sending
    SENDING --> QUEUED : transient failure (backoff), quiet hours, rate limit
    SENDING --> QUEUED : visibility timeout (worker died), old token invalid
    SENDING --> SENT : provider accepted
    SENDING --> FAILED : permanent failure (bad address)
    SENDING --> SUPPRESSED : opted out since, user deleted, LOW over rate limit
    SENDING --> DEAD_LETTERED : retries exhausted
    DEAD_LETTERED --> QUEUED : operator redrive (fresh retry budget)
    SENT --> DELIVERED : receipt
    SENT --> FAILED : hard bounce
```

### Provider circuit breaker

```mermaid
stateDiagram-v2
    [*] --> CLOSED
    CLOSED --> CLOSED : success, or a permanent failure such as a bad address
    CLOSED --> OPEN : failureThreshold transient failures in a row
    OPEN --> OPEN : calls refused at once, the router fails over to the next provider
    OPEN --> HALF_OPEN : openDuration has passed, the next call is the trial
    HALF_OPEN --> HALF_OPEN : other calls refused while the trial runs
    HALF_OPEN --> CLOSED : trial succeeds
    HALF_OPEN --> OPEN : trial fails and the timer restarts
```

Each provider has its own breaker in `ChannelRouter`. A permanent failure (a bad address) counts as a success for the breaker, because it says nothing about the provider's health.

## 10. Activity Diagram: One Worker Step

```mermaid
flowchart TD
    start(["poll(now)"]) --> any{"Anything due?"}
    any -- no --> idle(["Return false / wait"])
    any -- yes --> claim{"claim(): still QUEUED?"}
    claim -- "no (cancelled)" --> skip(["Skip"])
    claim -- yes --> user{"User exists and channel still enabled?"}
    user -- no --> sup1(["SUPPRESSED"])
    user -- yes --> quiet{"Interruptive channel, not urgent, inside quiet hours?"}
    quiet -- yes --> defer1(["Requeue at end of quiet hours"])
    quiet -- no --> crit{"CRITICAL?"}
    crit -- yes --> send
    crit -- no --> token{"Token available?"}
    token -- yes --> send["Router: providers in order, skip open circuits"]
    token -- "no, LOW" --> sup2(["SUPPRESSED: rate limited"])
    token -- "no, other" --> defer2(["Requeue when a token is available"])
    send --> result{"Result"}
    result -- Sent --> sent(["SENT, index provider message id"])
    result -- Permanent --> failed(["FAILED; remove dead push token or suppress address"])
    result -- Transient --> budget{"attempt >= max?"}
    budget -- yes --> dead(["DEAD_LETTERED"])
    budget -- no --> retry(["Requeue at now + backoff(attempt)"])
```

## 11. Reliability Patterns in Detail

**Idempotent intake.** The request is rendered first (no side effects), then `putIfAbsent(idempotencyKey, notification)`. A losing racer returns the winner's notification. Same key with a different payload is rejected. A request that fails validation leaves no trace, so the client can fix it and retry with the same key.

**Retry with exponential backoff and full jitter.** `delay = random(0, min(cap, base * 2^(attempt-1)))`. Exponential growth protects a struggling provider; jitter prevents the thundering herd when thousands of messages failed at the same moment. Only transient failures are retried; permanent failures (invalid number, unregistered device) are not.

**Circuit breaker per provider.** After N consecutive failures the breaker opens and calls fail fast; after a cool-down one trial request is allowed (HALF_OPEN). Permanent failures do not count: a bad address is not a sick provider.

**Failover.** Within one attempt the router tries the next provider. Trade-off: if the primary timed out but actually sent, the user may get two SMS. Acceptable for OTPs, configurable per channel.

**Dead-letter queue.** After `maxAttempts` the delivery is parked with its last error. An operator fixes the cause and redrives it with a fresh retry budget.

**Visibility timeout and fencing tokens.** A worker that claims a delivery gets a token. If it dies, `requeueStuck` takes the claim back after a timeout and increments the token, so a slow (not dead) worker's late result is ignored. Combined with provider idempotency keys (the delivery id), at-least-once processing becomes effectively-once for the user. Test: `workerCrashAfterTheProviderAcceptedIsRecoveredWithoutASecondMessage`.

**Priority without starvation.** Smooth weighted round robin over non-empty priority FIFOs: weights 8/4/2/1 give exactly 8/4/2/1 picks per 15 when all are busy, interleaved rather than in bursts.

**Token bucket with exact arithmetic.** One token is stored as `periodNanos` units, so "2 per hour" refills exactly one token every 30 minutes with no floating-point drift. The bucket also says how long to wait, so deferred messages are scheduled precisely.

## 12. Design Patterns, Principles and Best Practices

### Design patterns

| Pattern | Where | Why it fits here |
|---|---|---|
| **Facade** | `NotificationService` | Producer teams call one API: send, cancel, status, receipts. |
| **Adapter + Strategy** | `NotificationProvider` (`FakeProvider`, `InAppProvider`) | Each vendor's API sits behind the same interface; providers are swapped by configuration. |
| **Chain of responsibility (ordered failover)** | `ChannelRouter` | Try the primary, then the backups, skipping providers whose circuit is open. |
| **Circuit breaker** | `CircuitBreaker`, one per provider | Fail fast while a provider is down; probe with a single trial request. |
| **Strategy** | `BackoffPolicy` (`ExponentialBackoff`), per-channel rate limits | Retry and throttling policies are configured, not coded. |
| **Builder** | `NotificationRequest.Builder`, `NotificationService.Builder` | Many optional parameters with safe defaults. |
| **Observer** | `DeliveryListener` | Metrics, analytics and audit consume delivery updates. |
| **Algebraic data type (sealed interface)** | `SendResult`: `Sent`, `TransientFailure`, `PermanentFailure` | The compiler forces every caller to handle all three outcomes. |
| **Producer-consumer** | `DeliveryQueue` with worker threads | Intake stays fast; workers absorb slow providers. |

### Principles

| Principle | How it shows up | Why |
|---|---|---|
| **Single responsibility** | Queue (ordering), router (provider choice), limiter (throttling), breaker (health), dispatcher (one delivery step), template engine (rendering). | Each piece is small enough to test exhaustively. |
| **Open/closed** | New channel = enum constant + provider + templates; new retry policy = new `BackoffPolicy`. | The dispatch loop never changes for new vendors. |
| **Liskov substitution** | Every provider maps its errors to the three `SendResult` cases and is idempotent per delivery id. | The router can fail over between any providers safely. |
| **Interface segregation** | `NotificationProvider` has three methods: `name`, `channel`, `send`. | A new vendor adapter is trivial to write. |
| **Dependency inversion** | The service receives `UserDirectory`, `TemplateEngine`, `ChannelRouter`, `BackoffPolicy` and a `Clock`. | Tests use fake providers and a mutable clock. |
| **Fail fast at intake** | Templates and variables are validated before anything is stored. | The caller gets the error immediately and can retry with the same idempotency key. |
| **Defence in depth against duplicates** | Idempotency keys at intake, fencing tokens on deliveries, provider de-duplication by delivery id. | Each layer covers a different source: client retries, worker crashes, timeouts. |
| **Privacy and consent by design** | MARKETING is opt-in, SECURITY cannot be disabled, bounced addresses are suppressed. | Compliance and sender reputation are built in, not bolted on. |

### Best practices

| Practice | Where | Why |
|---|---|---|
| Exponential backoff with full jitter | `ExponentialBackoff` | Spreads retries after an outage; avoids a thundering herd. |
| Retry only transient failures | `SendResult` classification | Invalid numbers and dead push tokens are not retried forever. |
| Dead-letter queue with redrive | `deadLetters()`, `redrive()` | Nothing is dropped silently; operators fix the cause and replay. |
| Visibility timeout + fencing token | `requeueStuck`, `Delivery.claim` | Deliveries of crashed workers are recovered; stale workers cannot overwrite newer results. |
| Exact integer token bucket | `TokenBucket` | No floating-point drift; tells the caller exactly how long to wait. |
| Escape untrusted input per channel | HTML escaping in email bodies | Prevents script injection in email clients. |
| Errors are not swallowed | The router turns provider exceptions into transient failures but lets `Error`s propagate; worker futures are joined | Bugs surface in tests instead of hiding as retries. |
| Deterministic tests | `MutableClock`, scripted `FakeProvider`, no mocking framework | Backoff, quiet hours and breakers are tested to the second. |

## 13. Concurrency and Thread Safety

| Shared state | Protection |
|---|---|
| Delivery state | `synchronized` transitions guarded by a fencing token; cancel vs claim is a race one side wins. |
| Queue | One `ReentrantLock` plus a `Condition` for idle workers; readyAt only changes while a delivery is out of the queue, so heap order stays valid. |
| Idempotency index | `ConcurrentHashMap.putIfAbsent` after side-effect-free rendering. |
| Token buckets | `computeIfAbsent` per key, `synchronized` per bucket. |
| Circuit breakers | `synchronized`; HALF_OPEN admits exactly one trial. |
| Profiles | Concurrent sets and maps; preferences re-read at send time. |
| Lock order | Queue lock, then delivery monitor (heap comparator); never the reverse. |

Tests: 20 threads sending the same request create one notification; 8 workers drain 500 deliveries, each sent exactly once; background virtual-thread workers deliver without manual dispatch.

## 14. Edge Cases and Cross-Questions

| # | Interviewer asks | Answer | Test |
|---|---|---|---|
| 1 | Caller retries after a timeout. | Idempotency key returns the same notification; different payload is rejected. | `retriedRequestIsSentOnlyOnce` |
| 2 | Two retries arrive at the same time. | `putIfAbsent`; one notification. | `concurrentRetriesOfOneRequestCreateOneNotification` |
| 3 | User has 2 phones and a tablet. | One push delivery per device token. | `fansOutToEveryChannelAndEveryDevice` |
| 4 | Personalised bulk send. | Profile attributes merged with request variables per recipient. | `bulkSendsArePersonalisedFromProfileAttributes` |
| 5 | Missing template variable. | Rejected at intake; key stays usable. | `badTemplatesAreRejectedUpFrontAndTheKeyStaysUsable` |
| 6 | User opted out of SMS; can they opt out of OTPs? | Respected; SECURITY cannot be turned off; MARKETING is opt-in. | `preferencesAreRespectedButSecurity...` |
| 7 | User opts out after the campaign was scheduled. | Preferences are re-checked at send time. | `optingOutAfterACampaignWasScheduledIsHonoured` |
| 8 | Unknown user or no phone number in a bulk send. | That delivery is suppressed; the rest go out. | `bulkSendSuppressesUnknownUsers...` |
| 9 | Provider times out. | Retry with exponential backoff. | `transientFailuresAreRetriedWithExponentialBackoff` |
| 10 | Provider is down for an hour. | Breaker opens, failover to backup. | `failsOverToTheBackupProvider...` |
| 11 | Every provider is down. | Retries, then DLQ, redrive later. | `exhaustedRetriesGoToTheDeadLetterQueueAndCanBeRedriven` |
| 12 | Invalid device token. | Not retried; token deleted from the profile. | `permanentFailuresAreNotRetriedAndDeadDeviceTokensAreRemoved` |
| 13 | Worker crashes after the provider accepted. | Visibility timeout requeues; provider de-duplicates on delivery id. | `workerCrashAfterTheProviderAccepted...` |
| 14 | Slow worker finishes after its claim was taken back. | Fencing token: its result is ignored. | `fencingTokenIgnoresAStaleWorkersLateResult` |
| 15 | User gets 50 SMS in a minute. | Token bucket: NORMAL waits, LOW dropped, CRITICAL bypasses. | `rateLimitDefersNormal...` |
| 16 | 2 a.m. push for an order update. | Deferred to the end of quiet hours in the user's zone; email and in-app are not delayed; OTP bypasses. | `quietHoursHoldInterruptiveMessagesUntilMorningButNotCodes` |
| 17 | Cancel a scheduled campaign. | QUEUED deliveries become CANCELLED; workers skip them. | `scheduledNotificationCanBeCancelledBeforeItGoesOut` |
| 18 | Marketing floods the queue during an OTP spike. | Weighted round robin: OTPs first, marketing still progresses. | `weightedRoundRobinSharesSlotsEightFourTwoOne` |
| 19 | Email hard-bounces. | Address suppressed for future sends (protects sender reputation). | `receiptsCompleteTheStatusAndHardBouncesSuppressTheAddress` |
| 20 | Duplicate or late webhooks. | Only SENT changes; repeats are ignored. | same |
| 21 | XSS via a variable in an email. | HTML-escaped in email bodies only. | `templatesFallBackByLocaleEscapeEmail...` |
| 22 | fr-CA user, only French and English templates. | fr-CA, then fr, then en. | same |
| 23 | Retry storm after an outage. | Full jitter spreads retries. | `backoffDoublesUpToTheCap...` |
| 24 | SMS longer than 160 characters. | Extension: count GSM-7/UCS-2 segments, warn or truncate; cost per segment. | Extension |
| 25 | "Digest instead of 30 likes". | Extension: aggregate LOW SOCIAL events per user in a window, send one summary. | Extension |
| 26 | Ordering per user. | Not guaranteed across priorities; use a per-user sequence or a single partition key if required. | Design note |

## 15. Scaling to Production

- **Intake API** behind a load balancer; write the notification and its deliveries plus an outbox row in one transaction; return 202 Accepted.
- **Queue**: Kafka topics per priority (or per channel), partitioned by user id; delayed retries via retry topics with increasing delays (1s, 10s, 1m) or a scheduler table polled by `ready_at`.
- **Workers**: separate consumer groups per channel (bulkhead), so a slow SMS vendor cannot use up email capacity.
- **Status store**: Cassandra/DynamoDB keyed by delivery id; secondary index by notification id and by provider message id for webhooks.
- **Rate limits**: Redis token buckets (Lua script for atomic refill-and-take), keys with TTL.
- **Templates**: versioned in a database, cached; changes go through review because they reach millions of users.
- **Observability**: per provider success rate, latency, breaker state, queue lag per priority, DLQ size alarms.
- **Compliance**: unsubscribe link in marketing email, consent records, data deletion (GDPR), regional data residency.

## 16. Design Decisions and Trade-offs

No design is best in every setting. Each row records what this solution chose, what else was considered, why the choice fits these requirements, and what it costs or when the alternative wins.

### Delivery semantics

| Decision | Chosen | Alternatives | Why | Cost / when the alternative wins |
|---|---|---|---|---|
| Guarantee | At-least-once processing + provider idempotency key (delivery id) + fencing tokens | At-most-once; "exactly-once" | No message is lost; duplicates are suppressed where providers support keys | A provider without idempotency can send twice after a crash-after-send |
| Intake | Asynchronous: validate, render, enqueue, return | Send inside the request | Callers never wait on slow vendors; retries become possible | Status must be polled or pushed (listeners, webhooks) |
| Rendering time | At intake (content snapshot) | At send time | Template errors reach the caller immediately; the key stays usable after a rejected request | A scheduled message keeps the content rendered at intake |
| Idempotency | Key maps to the notification; payload compared | No key; database unique constraint only | Safe client retries; conflicting key reuse is reported | Keys must be stored (with a TTL in production) |

### Scheduling and fairness

| Decision | Chosen | Alternatives | Why | Cost / when the alternative wins |
|---|---|---|---|---|
| Priority scheduling | Smooth weighted round robin 8/4/2/1 | Strict priority; separate worker pools per priority | No starvation; picks are interleaved, not bursty | CRITICAL can wait behind about one lower item per cycle; use a dedicated pool for a hard OTP latency SLO |
| Delays (sendAt, backoff, deferrals) | One min-heap ordered by `readyAt` | Timer per delivery; polling a database; Kafka retry topics | One mechanism for every kind of delay, O(log n) | In memory only; production uses retry topics or a scheduler table |

### Resilience

| Decision | Chosen | Alternatives | Why | Cost / when the alternative wins |
|---|---|---|---|---|
| Retry policy | Exponential backoff, full jitter, cap, `maxAttempts`, then DLQ | Fixed delay; immediate retry; retry forever | Protects recovering providers; spreads load | Later attempts take minutes |
| Failure classification | Sealed `SendResult` with three cases | Boolean success; exceptions | The compiler enforces exhaustive handling; permanent errors are not retried | Each vendor's error codes must be mapped |
| Provider outage | Circuit breaker per provider + failover within the same attempt | Retry the same provider; fail over on the next attempt | Fast recovery during outages | If the primary timed out but actually sent, the user may get two messages |
| What trips the breaker | Transient failures only | Every failure | A bad address is not a sick provider | A vendor wrongly answering "invalid" for everything never trips it |
| Exhausted retries | Dead-letter queue + manual redrive | Drop; retry forever | No silent loss; humans decide | Needs tooling and alerting |
| Crash recovery | Visibility timeout (`requeueStuck`) + fencing token | Lease heartbeats; transaction around the send | Simple and safe with idempotent providers | Too short a timeout causes duplicate attempts; too long slows recovery |

### User experience and compliance

| Decision | Chosen | Alternatives | Why | Cost / when the alternative wins |
|---|---|---|---|---|
| Preferences | Checked at intake and again at send time | Intake only | Opting out after a campaign was scheduled is honoured | One more lookup per send |
| Mandatory categories | SECURITY cannot be disabled; MARKETING is opt-in | Everything opt-out | Safety and consent laws | Users cannot silence security alerts |
| Quiet hours | User's time zone; interruptive channels only (SMS, push); CRITICAL and SECURITY bypass | All channels; none | Email and in-app do not wake anyone up | Needs each user's time zone |
| Rate limiting | Token bucket per (user, channel): defer NORMAL/HIGH, drop LOW, CRITICAL bypasses | Fixed window counter; sliding log; drop everything over the limit | Smooth limits with bursts; exact wait time | State per key; a fixed window is simpler but allows double bursts at window edges |
| Bounces and dead tokens | Hard bounce puts the address on a suppression list; dead push tokens are removed | Keep trying | Protects sender reputation and cost | Needs a re-verification flow to lift a suppression |
| HTML escaping | Email bodies only | Everywhere; nowhere | Email clients render HTML; SMS and push are plain text | Variables cannot carry intentional HTML |
| Locale fallback | Exact locale, then language, then English (required) | Fail when missing | Always deliverable | Some users get English |

## 17. Interview Q&A

Follow-up questions an interviewer typically asks once the design is on the board. Try answering before reading the answer.

### Delivery guarantees

#### Q1. Why is `send` asynchronous?

Providers are slow and unreliable; a synchronous call would tie the caller's latency and availability to the slowest vendor and make retries the caller's problem. Intake validates, renders and enqueues in milliseconds; workers deal with the vendors.

#### Q2. What delivery guarantee do you give, and why not exactly-once?

At-least-once processing with idempotent effects. Exactly-once across an external provider is impossible: if the provider accepts and the response is lost, we cannot know whether it sent. We retry and rely on the provider de-duplicating by our delivery id; intake de-duplicates client retries with idempotency keys.

#### Q3. A worker crashes right after the provider accepted the message. Walk me through recovery.

The delivery stays SENDING. `requeueStuck` finds deliveries claimed longer ago than the visibility timeout, increments their fencing token and puts them back in the queue. The next worker sends again with the same delivery id, and the provider returns the original result instead of sending twice. The test asserts one message and two provider calls.

#### Q4. What is a fencing token and why do you need it?

A counter that changes every time a delivery is claimed or reclaimed. A worker must present its token to record a result. If a slow (not dead) worker finishes after its claim was taken back, its token is stale and the result is ignored, so it cannot overwrite the newer attempt.

### Retries and failover

#### Q5. How do you choose retry delays, and why jitter?

`delay = random(0, min(cap, base × 2^(attempt−1)))`. Exponential growth gives a struggling provider room to recover; full jitter spreads thousands of retries that failed at the same moment so they do not hit the provider together when it comes back.

#### Q6. How do the circuit breaker and failover work together?

The router tries providers in order, skipping those whose breaker is open. A transient failure counts against that provider's breaker, and the router immediately tries the next provider within the same attempt. After the cool-down the breaker lets one trial request through; success closes it.

#### Q7. Why don't permanent failures count against the breaker?

"Invalid phone number" says nothing about the provider's health. Counting it would open the circuit because of bad data and push healthy traffic to the backup.

#### Q8. Failover can cause duplicates. Is that acceptable?

If the primary timed out after actually sending, the backup sends again. For OTPs and alerts a rare duplicate beats a missing message. Where duplicates are costly, fail over only on errors known to mean "not sent" (connection refused, 503) and retry the same provider on timeouts.

### Fairness and throttling

#### Q9. How do priorities work without starving marketing?

Smooth weighted round robin over the non-empty priority queues with weights 8/4/2/1. When all are busy, every 15 picks give 8 CRITICAL, 4 HIGH, 2 NORMAL and 1 LOW, interleaved. Strict priority would starve LOW for the whole of an OTP spike.

#### Q10. Why a token bucket instead of a fixed window counter?

A fixed window allows twice the limit around a boundary (end of one window, start of the next). A token bucket refills continuously, allows a controlled burst, and says exactly how long until the next token, so a deferred message is scheduled precisely.

#### Q11. Why drop LOW but defer NORMAL when a user is over the limit?

A promotion delivered an hour late has little value and adds noise; an order update must still arrive. CRITICAL messages (login codes) bypass the limit entirely, because blocking them locks the user out.

#### Q12. How are quiet hours computed across time zones and daylight saving time?

Convert the current instant to the user's zone and check the local time against the window, which may span midnight. If inside, build the end of the window as a local date-time in that zone and convert it back to an instant; `java.time` applies the DST rules during the conversion.

### Users and content

#### Q13. Why check preferences twice?

At intake, to avoid queuing messages nobody wants; at send time, because users can opt out between scheduling and sending (a campaign scheduled for tomorrow). The second check is what makes an opt-out immediate.

#### Q14. Why render templates at intake rather than at send time?

Errors (missing template or variable) reach the caller synchronously, while they can still fix the request. The cost is that scheduled messages carry the content rendered at intake.

### Scale and extensions

#### Q15. How do you send a campaign to 10 million users?

Not as one 10M-recipient request. A campaign job pages through the audience and submits batches with deterministic idempotency keys (`campaign-42-batch-1873`), so restarts are safe. Campaign traffic goes to low-priority topics with their own consumers, and provider-level quotas throttle the whole campaign.

#### Q16. The SMS vendor allows 100 messages per second for the whole account. Where does that limit live?

In the router, as a global token bucket per provider (shared across workers through Redis in production), separate from per-user limits. When it is empty, the delivery is deferred rather than failed.

#### Q17. How would you add WhatsApp as a channel?

Add a `Channel` constant (interruptive), a provider adapter, templates and an address on the user profile. Preferences, quiet hours, limits, retries and failover work without changes.

#### Q18. How would you build digests ("12 people liked your post")?

Collect LOW SOCIAL events per user in a time window (say 30 minutes) and send one summary when the window closes, with one idempotency key per window so it cannot be sent twice.

#### Q19. Can you guarantee ordering per user?

Not across priorities, by design: an OTP should overtake a newsletter. If a stream needs ordering, partition by user id and process each partition in order, or attach a per-user sequence number and let the client reorder.

#### Q20. How did you test all of this without real providers?

Scripted `FakeProvider`s return chosen results, go down on demand and count calls; a `MutableClock` moves time through backoff delays, breaker cool-downs and quiet hours. Concurrency tests run 20 identical requests in parallel and 500 deliveries across 8 workers, asserting each message is sent exactly once.

## 18. Complexity

| Operation | Time |
|---|---|
| `send` with r recipients, c channels, a addresses | O(r × c × (render + a)) |
| Queue `offer` / `poll` | O(log n) heap + O(1) FIFO + O(#priorities) selection |
| Rate-limit check | O(1) |
| Breaker check | O(1) |
| `requeueStuck` sweep | O(deliveries) here; indexed by `claimed_at` in production |

## 19. Interview Plan (60-90 min)

| Minutes | Focus |
|---|---|
| 0-8 | Clarify channels, async, guarantees, priorities, preferences. |
| 8-18 | Entities, class diagram, request to deliveries fan-out. |
| 18-35 | Code intake (idempotency, rendering, preferences) and the worker step. |
| 35-50 | Retries, backoff with jitter, circuit breaker, failover, DLQ. |
| 50-65 | Rate limiting (token bucket), quiet hours, priority scheduling without starvation. |
| 65-80 | Concurrency: claims, cancellation races, crashes, fencing tokens. |
| 80-90 | Production: Kafka, Redis, bulkheads, observability, compliance. |

## 20. Project Structure and How to Run

```
notification-system/
├── src/main/java/com/lld/notification/
│   ├── NotificationSystemDemo.java
│   ├── model/       Channel, Priority, Category, Message, NotificationRequest, Notification, Delivery, DeliveryStatus, ReceiptStatus
│   ├── user/        UserProfile, UserDirectory, QuietHours
│   ├── template/    Template, TemplateEngine
│   ├── provider/    NotificationProvider, SendResult, FakeProvider, InAppProvider, InAppInbox
│   ├── resilience/  TokenBucket, RateLimiter, CircuitBreaker, BackoffPolicy, ExponentialBackoff
│   ├── queue/       DeliveryQueue
│   ├── routing/     ChannelRouter
│   └── service/     NotificationService, Dispatcher, DeliveryListener
└── src/test/java/com/lld/notification/
    ├── support/MutableClock.java
    ├── ComponentsTest.java
    └── NotificationServiceTest.java
```

```bash
mvn -pl notification-system test
mvn -q -pl notification-system compile exec:java
```
