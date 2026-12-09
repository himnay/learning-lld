# Low-Level Design Interview Problems (Java 21)

Eighteen classic **low-level design (LLD)** interview problems, each solved as its own Maven module with production-style Java 21 code, tests that prove the tricky cases, a runnable demo, and a README written for a **60-90 minute FAANG-style interview**: requirements, diagrams, concurrency, edge cases, design decisions with their trade-offs, and an interview Q&A.

There is no single "correct" design for any of these problems. Every README states the choices made, the alternatives, why each choice fits the stated requirements, and when the alternative would win.

---

## Problems

| # | Problem | Module | Key concepts | Status |
|---|---|---|---|---|
| 1 | Parking Lot System | [parking-lot-system](parking-lot-system/) | Lock-free spot allocation (skip-list pools + CAS), pricing strategies and decorators, versioned tariffs, idempotent payments | ✅ Done |
| 2 | Movie Ticket Booking System | [movie-ticket-booking-system](movie-ticket-booking-system/) | Per-seat TTL locks, ordered multi-seat locking with rollback, hold/confirm, compensation (refund), tiered refunds | ✅ Done |
| 3 | Elevator System | [elevator-system](elevator-system/) | LOOK scheduling, ETA dispatch by simulation, fire recall and maintenance modes, lock ordering | ✅ Done |
| 4 | Splitwise / Expense Sharing System | [splitwise-expense-sharing-system](splitwise-expense-sharing-system/) | Exact money allocation (largest remainder), append-only ledger, greedy vs optimal (bitmask DP) debt simplification | ✅ Done |
| 5 | Library Management System | [library-management-system](library-management-system/) | Per-ISBN locking, FIFO reservations with holds, fines, inverted-index prefix search | ✅ Done |
| 6 | Notification System | [notification-system](notification-system/) | Retries with backoff and jitter, circuit breakers and failover, DLQ, token-bucket rate limits, quiet hours, fencing tokens | ✅ Done |
| 7 | Chat Application | [chat-application](chat-application/) | Per-conversation sequence numbers, idempotent sends, read receipts, cursor sync, multi-device delivery | ✅ Done |
| 8 | Food Delivery System | [food-delivery-system](food-delivery-system/) | Order state machine, spatial index for partner matching, atomic assignment, coupons, idempotent orders | ✅ Done |
| 9 | ATM System | [atm-system](atm-system/) | State pattern, cash dispensing (greedy + DP), PIN hashing and lockout, hold/confirm/reverse with the bank | ✅ Done |
| 10 | Hotel Management System | [hotel-management-system](hotel-management-system/) | Nightly inventory per room type, holds with idempotent retries, dynamic pricing pipeline, cancellation tiers, overbooking with upgrades and relocation, night audit, housekeeping priority | ✅ Done |
| 11 | Ride-Sharing System | [ride-sharing-system](ride-sharing-system/) | Geohash driver index with neighbour cells, one-at-a-time offers with driver reservation by CAS, surge per zone and ride type, upfront quotes, card holds, GPS-measured fares with jump filtering, cancellation and no-show rules | ✅ Done |
| 12 | Shopping Cart System | [shopping-cart-system](shopping-cart-system/) | Unit-based promotion pipeline (each unit discounted once), best coupon mix by full search with a reason for every unused code, largest-remainder discount split and tax per line, versioned carts changed by CAS with request ids inside the cart, atomic guest-to-account merge, checkout saga with coupon limits and all-or-nothing stock | ✅ Done |
| 13 | File Storage System (Google Drive) | [file-storage-system-google-drive](file-storage-system-google-drive/) | SHA-256 chunks stored once, content-defined (gear hash) chunking, uploads that send only missing chunks without revealing what others store, references with upload pins and grace-period GC, storage reserved at upload start, versions with conflicted copies, inherited roles under one tree lock (no cycles), links and accept-to-own transfers, a trash that sends others' files home, change journal with audiences, consistency scrubber | ✅ Done |
| 14 | Airline Reservation System | [airline-reservation-system](airline-reservation-system/) | Flights as instants across time zones and the date line, connection search with minimum connection times and Pareto-best options, nested fare classes with advance purchase, binomial overbooking, all-or-nothing multi-flight booking under ordered locks with price re-checks and idempotency keys, holds and payment that never hold a lock, seats with exit-row and lap-infant rules, per-class waitlists (best status, first-fit, all flights or none), check-in and oversold gates (upgrades, volunteers, EU261-style compensation), re-accommodation by priority keeping round-trip returns, aircraft swaps, consistency scrubber | ✅ Done |
| 15 | E-commerce Website | [e-commerce-website](e-commerce-website/) | Multi-warehouse inventory with TTL holds (lazy expiry + sweeper) under ordered product locks, allocation as set cover (exact search, greedy fallback) versus nearest first, an orchestrated checkout saga (idempotency keys with fingerprints, compensation, payments in doubt answered pending and retried with the same key, crash recovery), flash sales with pooled stock, lock-free claims on a sharded counter, token buckets and per-customer limits, a transactional outbox with per-order versions and deduplicating inboxes, capture per parcel, cancellation races, short picks rerouted, returns that refund or forgive, consistency scrubbers | ✅ Done |
| 16 | Online Bookstore | [online-bookstore](online-bookstore/) | Works sold as editions with ISBN-10/13 check digits and price history, a Lucene-style index (analyzer, immutable segments with deletion sets, near-real-time refresh rebuilt from the source of truth, lock-free snapshots, merging, BM25 with field boosts, typo tolerance with did-you-mean, relaxed matching, disjunctive and nested facets, snapshot-bound search-after cursors, autocomplete by popularity), Bayesian ratings, Wilson-ranked helpfulness and moderated edits, item-to-item cosine recommendations with series and forward-decayed bestsellers, e-book licence claims against double purchase, strict FIFO backorders, preorders charged by a release job at the lowest price since the order (retried safely with frozen keys and amounts through processor outages), withdrawals that strand nothing, HMAC-signed single-use download links with key rotation, device limits and watermarks, a refund-versus-download race decided under one lock, herd-free back-in-stock alerts, consistency scrubbers | ✅ Done |
| 17 | Social Media Platform | [social-media-platform](social-media-platform/) | Snowflake ids (borrowed milliseconds, clock step-backs ridden out or refused), a follow graph with requests, blocks, mutes, close friends and celebrity hysteresis under handle-ordered pair locks, idempotent posting with fingerprinted keys and a GCRA rate limit, root-governed reply policies, edits with history, tombstone deletes and conversations that keep their shape, hybrid fan-out (batched two-stage push for most, pull for celebrities, each post recording how it was distributed, inactive followers skipped and rebuilt by a k-way merge), read-your-writes, one visibility policy checked at read time (replies inherit the root's audience, leak-free errors), id-cursor and scan-budgeted latest feeds, ranked top feeds (engagement x affinity x decay, diversity, frozen sessions), trending by velocity over a ring of buckets with Bloom filters and Count-Min sketches (public posts only), grouped, deduplicated and retractable notifications, isolated listeners with dead letters, consistency scrubbers | ✅ Done |
| 18 | OTP Generation and Verification System | [otp-generation-and-verification-system](otp-generation-and-verification-system/) | HOTP and TOTP (RFC 4226/6238, every test vector, SHA-1/256/512, 64-bit time), authenticator apps (Base32 secrets and otpauth URIs, setup confirmed by a first code, a one-step window plus learned drift, replay refused by the last step used, pauses doubling to an hour and a bar at 100 wrong codes, hashed single-use recovery codes on their own lockout), hardware tokens (look-ahead, two-code resync), codes by text or email (drawn uniformly, stored only as peppered HMACs bound to the challenge, purpose and payment details, five tries per challenge, doubling resend waits, earlier codes kept valid, newer challenges replacing older ones, fingerprinted idempotency keys, WebOTP origin-bound texts, payment dynamic linking), all-or-nothing limit reservations per address, network (IPv6 /64) and country (SMS pumping budget), escalating address locks, decoys against enumeration, queued delivery with failover and circuit breakers whose hung trials are given up, AES-256-GCM sealed secrets bound to their account with key rotation, constant-time comparison, consistency scrubbers | ✅ Done |

---

## What Every Module Contains

```
<module>/
├── README.md                 the interview write-up (see below)
├── pom.xml
└── src/
    ├── main/java/com/lld/... domain model, services, policies, a runnable *Demo class
    └── test/java/com/lld/... unit, scenario and concurrency tests
```

Each module README follows the same structure, so they are easy to compare:

| Section | Purpose |
|---|---|
| Problem statement, clarifying questions, requirements | Scope the problem the way you would in the first minutes of an interview. |
| Diagrams (only where relevant) | Use case, class, sequence, state machine, activity, data flow. All in Mermaid, rendered by GitHub. |
| Design patterns, principles and best practices | Which patterns and principles are used, where, and why. |
| Concurrency and thread safety | Shared state, the mechanism protecting it, and the test that proves it. |
| Edge cases and cross-questions | Interviewer follow-ups mapped to the answer and to the test covering it. |
| Scaling to production | APIs, schema, distributed shape. |
| Design decisions and trade-offs | Every major choice: alternatives, why, cost, and when the alternative wins. |
| Interview Q&A | Conceptual and follow-up questions with model answers. |
| Complexity, interview plan, how to run | Big-O, a minute-by-minute plan, commands. |

---

## Tech Stack and Conventions

- **Java 21 (LTS)**: records, sealed interfaces with pattern-matching `switch`, virtual threads, `java.time`.
- **Maven** multi-module reactor; one module per problem, no dependencies between modules.
- **JUnit 5 + AssertJ**. No mocking framework: tests use small hand-written fakes and a controllable `Clock`, which keeps them readable and deterministic.
- **Concurrency tests** start many virtual threads behind a `CountDownLatch` "start gun" and assert the invariants (no double booking, exact balances, one winner).
- **Money** is never a `double`: `BigDecimal` or `long` minor units, chosen per problem and justified in its README.
- **Time** is always injected (`Clock`), so expiry, pricing and scheduling rules are testable to the second.

---

## Build, Test and Run

Requirements: JDK 21 or newer, Maven 3.9+.

```bash
# build and test everything
mvn verify

# one module
mvn -pl parking-lot-system verify

# run a module's demo
mvn -q -pl parking-lot-system compile exec:java
```

---

## How to Practise With This Repo

1. Read only the problem statement and clarifying questions of a module.
2. Spend 30-40 minutes designing it yourself: entities, class diagram, the core workflow, concurrency.
3. Compare with the README's diagrams and the "Design decisions and trade-offs" table. Different choices are fine if you can defend them.
4. Go through the edge-case table and the Interview Q&A out loud, as if an interviewer were asking.
5. Read the tests: each one is a precise statement of a rule or an edge case.
