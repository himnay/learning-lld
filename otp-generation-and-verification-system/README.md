# OTP Generation and Verification System

> Design a one-time password service. It sends short codes by text message or email to confirm sign-ins, password resets, new contact details and payments, and checks what the user types. It also supports authenticator apps (TOTP), hardware tokens (HOTP) and recovery codes as a second factor. Codes must be unpredictable, short-lived and single-use, and the service must stand up to brute force, SMS fraud and account enumeration.

A six-digit code looks trivial. The hard parts are elsewhere:
- **Guessing.** A code has a million values. Without limits an attacker tries them all in minutes; with limits, the limits themselves (per code, per address, per network, per account) and the way they combine decide the odds, and a careless limit lets an attacker lock the real owner out.
- **Storage.** A leaked table of codes must reveal nothing, yet a million values are reversed from any unkeyed hash, salted or slow, in moments. Authenticator secrets cannot be hashed at all, because the server must compute the same codes as the phone.
- **Time.** Phone clocks drift and texts arrive late or out of order. A code must still work, but never twice.
- **Cost and fraud.** Every text costs money. SMS pumping fraud makes a service send thousands of texts to premium numbers whose operators pay the fraudster, and one person's number can be bombed with codes.
- **Enumeration.** "No account uses this number" tells an attacker who has an account.
- **Delivery.** Gateways fail and time out. Asking for a code must not wait on one, and a dead one must be skipped.
- **Binding.** A code sent to sign in must not reset a password; a code shown for a €120 payment must not approve €1,200.
- **Races.** Two requests carrying the right code at once must not both succeed; sixteen guesses at once must not get more than five tries.

This module models all of it in memory:
- HOTP (RFC 4226) and TOTP (RFC 6238) with HMAC-SHA1, SHA-256 and SHA-512, checked against every RFC test vector, including a time in the year 2603.
- Authenticator apps: secrets as long as the hash output, Base32 and an `otpauth://` URI for the QR code, setup confirmed by a first code, a window of one step either side, drift learned from each success, replays refused by remembering the last step used, pauses of 1 minute doubling to an hour, a bar after 100 wrong codes in a row, and hashed single-use recovery codes on a lockout of their own.
- Hardware tokens: a look-ahead of 10 presses and resynchronisation with two consecutive codes.
- Codes by text or email: drawn uniformly and never stored (only an HMAC under a pepper, bound to the challenge, the purpose and the payment details), 5 minutes each inside a 15-minute challenge, 5 tries in total, up to 3 codes with a doubling resend wait, earlier codes still valid, newer challenges replacing older ones, idempotency keys, and texts with an origin-bound line for automatic filling.
- Abuse limits taken all or nothing: per address per hour and per day, per network (an IPv6 /64 counts as one), per country calling code (the SMS pumping budget), a lock on an address after 10 wrong codes in a row that doubles each time, a per-network failure limit, and decoy challenges for addresses with no account.
- Delivery through gateways in priority order on an executor, with failover, circuit breakers (closed, open, half-open with one trial that cannot hang) and receipts that never hold the code.
- Authenticator secrets sealed with AES-256-GCM bound to the account, with key ids, rotation, rewrap and retirement.
- Constant-time comparison everywhere, limiters and lockouts that clean up after themselves, and a `check()` that recomputes every invariant.

---

## Table of Contents

1. [Problem Statement](#1-problem-statement)
2. [Clarifying Questions](#2-clarifying-questions)
3. [Requirements](#3-requirements)
4. [Use Case Diagram](#4-use-case-diagram)
5. [Core Entities](#5-core-entities)
6. [Class Diagram](#6-class-diagram)
7. [Sequence Diagram: Sending a Code](#7-sequence-diagram-sending-a-code)
8. [Sequence Diagram: Verifying a Code](#8-sequence-diagram-verifying-a-code)
9. [Sequence Diagram: Setting Up an Authenticator App](#9-sequence-diagram-setting-up-an-authenticator-app)
10. [Sequence Diagram: A Failing Gateway and the Circuit Breaker](#10-sequence-diagram-a-failing-gateway-and-the-circuit-breaker)
11. [State Machine Diagrams](#11-state-machine-diagrams)
12. [Activity Diagram: Checking an Authenticator Code](#12-activity-diagram-checking-an-authenticator-code)
13. [HOTP and TOTP in Detail](#13-hotp-and-totp-in-detail)
14. [Authenticator Apps in Detail](#14-authenticator-apps-in-detail)
15. [Hardware Tokens in Detail](#15-hardware-tokens-in-detail)
16. [Sent Codes in Detail](#16-sent-codes-in-detail)
17. [Abuse Prevention in Detail](#17-abuse-prevention-in-detail)
18. [Delivery in Detail](#18-delivery-in-detail)
19. [Secrets at Rest in Detail](#19-secrets-at-rest-in-detail)
20. [Limiters and Lockouts in Detail](#20-limiters-and-lockouts-in-detail)
21. [Data Flow Diagram](#21-data-flow-diagram)
22. [Design Patterns, Principles and Best Practices](#22-design-patterns-principles-and-best-practices)
23. [Concurrency and Thread Safety](#23-concurrency-and-thread-safety)
24. [Edge Cases and Cross-Questions](#24-edge-cases-and-cross-questions)
25. [Scaling to Production](#25-scaling-to-production)
26. [Design Decisions and Trade-offs](#26-design-decisions-and-trade-offs)
27. [Interview Q&A](#27-interview-qa)
    - [Q1. Explain HOTP and TOTP in a sentence each.](#q1-explain-hotp-and-totp-in-a-sentence-each)
    - [Q2. Why HMAC and not simply SHA-1(secret + counter)?](#q2-why-hmac-and-not-simply-sha-1secret--counter)
    - [Q3. SHA-1 is broken. Why use it?](#q3-sha-1-is-broken-why-use-it)
    - [Q4. How long should the secret be, and why show it in Base32?](#q4-how-long-should-the-secret-be-and-why-show-it-in-base32)
    - [Q5. Why 30-second steps and six digits?](#q5-why-30-second-steps-and-six-digits)
    - [Q6. How do you draw a sent code? Why not Math.random, or abs(nextInt()) % 1000000?](#q6-how-do-you-draw-a-sent-code-why-not-mathrandom-or-absnextint--1000000)
    - [Q7. How do you tolerate clock drift without widening the window for everyone?](#q7-how-do-you-tolerate-clock-drift-without-widening-the-window-for-everyone)
    - [Q8. How do you stop a TOTP code from being used twice, even across servers?](#q8-how-do-you-stop-a-totp-code-from-being-used-twice-even-across-servers)
    - [Q9. Why is a replayed code not counted as a failure?](#q9-why-is-a-replayed-code-not-counted-as-a-failure)
    - [Q10. Why does every unexpired code of a challenge work after a resend?](#q10-why-does-every-unexpired-code-of-a-challenge-work-after-a-resend)
    - [Q11. Why compare in constant time when each challenge allows only five tries?](#q11-why-compare-in-constant-time-when-each-challenge-allows-only-five-tries)
    - [Q12. What does the user see when something fails, and why so careful?](#q12-what-does-the-user-see-when-something-fails-and-why-so-careful)
    - [Q13. Why can't the TOTP secret be hashed like a password?](#q13-why-cant-the-totp-secret-be-hashed-like-a-password)
    - [Q14. Why HMAC with a pepper and not bcrypt for sent codes?](#q14-why-hmac-with-a-pepper-and-not-bcrypt-for-sent-codes)
    - [Q15. How do you rotate the pepper and the vault key?](#q15-how-do-you-rotate-the-pepper-and-the-vault-key)
    - [Q16. Why bind the owner into the encryption?](#q16-why-bind-the-owner-into-the-encryption)
    - [Q17. How do recovery codes work, and why are they the weak point?](#q17-how-do-recovery-codes-work-and-why-are-they-the-weak-point)
    - [Q18. What are the odds that an attacker guesses a code?](#q18-what-are-the-odds-that-an-attacker-guesses-a-code)
    - [Q19. What is SMS pumping, and how do you stop it?](#q19-what-is-sms-pumping-and-how-do-you-stop-it)
    - [Q20. How do you stop the code page from telling an attacker who has an account?](#q20-how-do-you-stop-the-code-page-from-telling-an-attacker-who-has-an-account)
    - [Q21. Can an attacker lock a user out?](#q21-can-an-attacker-lock-a-user-out)
    - [Q22. Why limit IPv6 by /64?](#q22-why-limit-ipv6-by-64)
    - [Q23. Why reserve and cancel, instead of checking every limit and then counting?](#q23-why-reserve-and-cancel-instead-of-checking-every-limit-and-then-counting)
    - [Q24. Thousands of users share one carrier NAT address. Aren't network limits unfair to them?](#q24-thousands-of-users-share-one-carrier-nat-address-arent-network-limits-unfair-to-them)
    - [Q25. Why not send the text inside the request?](#q25-why-not-send-the-text-inside-the-request)
    - [Q26. How does the circuit breaker avoid hammering a dead gateway, and how does it notice recovery?](#q26-how-does-the-circuit-breaker-avoid-hammering-a-dead-gateway-and-how-does-it-notice-recovery)
    - [Q27. A gateway accepts a text, but it never arrives. What then?](#q27-a-gateway-accepts-a-text-but-it-never-arrives-what-then)
    - [Q28. What makes a good OTP message?](#q28-what-makes-a-good-otp-message)
    - [Q29. Why idempotency keys, and why scope them?](#q29-why-idempotency-keys-and-why-scope-them)
    - [Q30. Does OTP stop phishing?](#q30-does-otp-stop-phishing)
    - [Q31. Is SMS OTP still acceptable? What about SIM swap?](#q31-is-sms-otp-still-acceptable-what-about-sim-swap)
    - [Q32. How do push approvals and passkeys compare?](#q32-how-do-push-approvals-and-passkeys-compare)
    - [Q33. What about voice calls as a fallback?](#q33-what-about-voice-calls-as-a-fallback)
    - [Q34. How would you build this on Redis?](#q34-how-would-you-build-this-on-redis)
    - [Q35. How does it work across several regions?](#q35-how-does-it-work-across-several-regions)
    - [Q36. What would you monitor?](#q36-what-would-you-monitor)
    - [Q37. How do you test time, randomness and races deterministically?](#q37-how-do-you-test-time-randomness-and-races-deterministically)
28. [Complexity](#28-complexity)
29. [Interview Plan (60-90 min)](#29-interview-plan-60-90-min)
30. [Project Structure and How to Run](#30-project-structure-and-how-to-run)

---

## 1. Problem Statement

Design a service that generates and verifies one-time passwords:

1. Send a short numeric code by SMS or email to confirm a sign-in, a password reset, a new phone number or email address, or a payment, and check what the user types.
2. Support authenticator apps (TOTP) and hardware tokens (HOTP) as a second factor, with recovery codes for a lost device.
3. Codes must be unpredictable, short-lived and single-use, and must work only for the purpose (and the payment) they were issued for.
4. Limit guessing, resending and sending, per code, per address, per network and per country, and stop persistent guessing.
5. Never keep codes or secrets in a form that a database leak would expose.
6. Survive failing SMS gateways without making anyone wait on one.
7. Be safe under concurrent use, and scale to millions of codes a day.

## 2. Clarifying Questions

| Question | Assumption |
|---|---|
| Which channels? | SMS and email for sent codes; authenticator apps (TOTP) and hardware tokens (HOTP) for codes made on the user's device. Voice calls, push approvals and passkeys are discussed in the Q&A. |
| Code length? | 6 digits by default (6 to 8 allowed): a million values, easy to type from a notification. |
| How long does a sent code live? | 5 minutes. The challenge it belongs to lasts 15 minutes whatever resends happen, and no code outlives it. |
| How many tries? | 5 wrong codes per challenge, in total across resends. A resend never restores tries. |
| Resends? | Up to 3 codes per challenge: a resend after 30 s, the next after 60 s. Earlier codes keep working until they expire, because texts arrive out of order. |
| Asking again? | A new challenge for the same address and purpose replaces the old one, whose codes stop working. |
| Send limits? | 5 codes per address per hour and 10 per day; 20 requests per network per hour, an IPv6 /64 counting as one network; 1,000 texts per country calling code per hour. |
| Lockouts? | An address with 10 wrong codes in a row, across challenges, is locked for 15 minutes, then 30, 60, up to 4 hours. An authenticator pauses after 5 wrong codes for 1 minute, doubling up to an hour, and after 100 in a row stays locked until a recovery code is used. A network with 50 wrong codes in an hour is refused until its oldest failure is an hour old. |
| Unknown addresses? | A sign-in or password reset for an address with no account gets a decoy: the same response and limits, nothing sent, and no code ever works. Confirming a new address always sends. |
| Payments? | A payment code names the amount and payee in the message, and verifies only with the same details (dynamic linking). |
| TOTP parameters? | HMAC-SHA1, 6 digits and 30-second steps, which nearly every app supports. One step either side is accepted, plus a learned drift of up to 10 steps. |
| HOTP? | A look-ahead of 10 presses; resynchronisation with two consecutive codes within 100 presses. |
| Recovery codes? | 10 codes of 10 Base32 characters (50 bits each), shown once, stored hashed, each used once. |
| Storage? | Sent codes and recovery codes as HMAC-SHA256 under a pepper kept outside the database; authenticator secrets encrypted with AES-256-GCM under a key that can be rotated. |
| Out of scope | Accounts and passwords, the session after verification, WebAuthn and passkeys, voice codes and multiple regions. Discussed in the Q&A. |

## 3. Requirements

**Functional**
- Sent codes: send (SMS or email, a purpose, optional payment details, an idempotency key), resend, verify, sweep.
- Authenticators: begin setup (secret and URI), confirm with a first code (returns recovery codes), verify, use a recovery code, regenerate recovery codes, disable.
- Hardware tokens: register a seed, verify, resynchronise.
- Keys: rotate the vault key, rewrap secrets, retire old keys.
- Delivery: gateways in priority order with failover, circuit breakers and receipts.
- A `check()` over both services.

**Non-functional**
- **Unguessable**: codes drawn uniformly from a cryptographic generator, and the odds of a guess bounded by the limits (section 17).
- **Single use**, even when two requests carry the right code at the same moment.
- **Nothing useful in a leaked database**: no codes, no plaintext secrets, and no sealed secret that works on another account.
- **No oracles**: unknown challenges read as expired ones, unknown addresses as known ones, and a check takes the same time whichever candidate matched.
- **Fast requests**: sending is queued; checking costs a few HMACs.
- **Bounded memory**: limiter logs, lockouts, challenges and setups are swept.
- **Messages written for people**: every refusal says why and, where it helps, how long to wait.

## 4. Use Case Diagram

```mermaid
flowchart LR
    user(["User"])
    attacker(["Attacker"])
    gateway(["SMS and email gateways"])
    ops(["Operator"])
    subgraph service["OTP service"]
        uc1(["Ask for a code"])
        uc2(["Resend a code"])
        uc3(["Verify a code"])
        uc4(["Confirm a payment"])
        uc5(["Set up an authenticator app"])
        uc6(["Verify an app code"])
        uc7(["Use a recovery code"])
        uc8(["Register or resync a token"])
        uc9(["Rotate keys"])
        uc10(["Sweep and check"])
    end
    user --> uc1
    user --> uc2
    user --> uc3
    user --> uc4
    user --> uc5
    user --> uc6
    user --> uc7
    user --> uc8
    attacker -. "floods, probes" .-> uc1
    attacker -. "guesses" .-> uc3
    attacker -. "guesses with a stolen password" .-> uc6
    uc1 --> gateway
    uc2 --> gateway
    uc4 -. "is a kind of" .-> uc1
    ops --> uc9
    ops --> uc10
```

## 5. Core Entities

| Entity | What it is |
|---|---|
| Challenge | One request for a sent code: a random 128-bit id, the destination, the purpose, the payment details and their hash, real or decoy, an end time, the codes issued (a hash and an expiry each), the tries used and a status. |
| `Destination` | A normalised phone number (E.164) or email address, its mask and, for a phone, its country calling code. |
| `SendRequest` | Channel, address as typed, purpose, payment details, client IP and idempotency key. |
| `ChallengeView` | What the app may show: id, channel, purpose, masked address, expiry, when a resend is allowed, and codes sent. |
| `Verification` | An outcome (verified, wrong code, expired, used, locked), the tries left and a message. |
| Account | One user's sealed TOTP secret, last step accepted, learned drift, hashed recovery codes, sealed HOTP seed and counter. |
| `Enrollment` | The secret in Base32 groups, the `otpauth://` URI and when the setup expires. |
| `Sealed` | Key id, nonce, and ciphertext with its GCM tag. |
| `Message`, `Receipt` | A text or email to send (its `toString` leaves out the text), and what happened to it (status, gateway, failures), never the text. |
| `SlidingWindowLimiter` | Exact rolling-window counts per key, with reservations that can be cancelled. |
| `Lockout` | Failures in a row per key, with doubling locks and a hard limit. |
| `CircuitBreaker` | Closed, open or half-open, one per gateway. |

## 6. Class Diagram

```mermaid
classDiagram
    class OtpSystem {
        +codes() CodeService
        +authenticators() AuthenticatorService
        +courier() Courier
        +vault() SecretVault
        +check() List~String~
    }
    class CodeService {
        +send(request) ChallengeView
        +resend(challengeId, ip) ChallengeView
        +verify(challengeId, code, context, ip) Verification
        +sweep() int
        +check() List~String~
    }
    class AuthenticatorService {
        +begin(user, label) Enrollment
        +confirm(user, code) List~String~
        +verify(user, code) Verification
        +useRecoveryCode(user, code) Verification
        +regenerateRecoveryCodes(user, code) List~String~
        +disable(user, code)
        +enrollHotp(user, seed, counter)
        +verifyHotp(user, code) Verification
        +resyncHotp(user, first, second) Verification
        +rewrapSecrets() int
        +sweep() int
    }
    class Courier {
        +dispatch(message)
        +available(channel) boolean
        +receipts(challengeId) List~Receipt~
    }
    class Provider {
        <<interface>>
        +name() String
        +channel() Channel
        +deliver(to, text)
    }
    class Directory {
        <<interface>>
        +knows(channel, address) boolean
    }
    class CircuitBreaker {
        +allow() boolean
        +success()
        +failure()
    }
    class SlidingWindowLimiter {
        +reserve(key) Reservation
        +record(key)
        +waitFor(key) Duration
        +sweep() int
    }
    class Lockout {
        +fail(key) int
        +succeed(key)
        +lockedFor(key) Duration
        +barred(key) boolean
    }
    class CodeHasher {
        +hash(parts) bytes
        +same(a, b)$ boolean
    }
    class SecretVault {
        +seal(secret, context) Sealed
        +open(sealed, context) bytes
        +rotate(keyId, key)
        +rewrap(sealed, context) Sealed
        +retire(keyId)
    }
    class Hotp {
        +generate(secret, counter, digits, algorithm)$ String
    }
    class Totp {
        +step(at, period)$ long
        +at(secret, at, period, digits, algorithm)$ String
    }
    OtpSystem *-- CodeService
    OtpSystem *-- AuthenticatorService
    OtpSystem *-- Courier
    OtpSystem *-- SecretVault
    CodeService --> Courier
    CodeService --> CodeHasher
    CodeService --> Directory
    CodeService *-- SlidingWindowLimiter
    CodeService *-- Lockout
    AuthenticatorService --> SecretVault
    AuthenticatorService --> CodeHasher
    AuthenticatorService *-- Lockout
    AuthenticatorService ..> Totp
    AuthenticatorService ..> Hotp
    Totp ..> Hotp
    Courier o-- Provider
    Courier *-- CircuitBreaker
```

## 7. Sequence Diagram: Sending a Code

```mermaid
sequenceDiagram
    participant App
    participant CS as CodeService
    participant Lim as Limits and locks
    participant Dir as Directory
    participant H as CodeHasher
    participant C as Courier
    participant W as Delivery worker
    App->>CS: send(SMS, "+44 7700 900123", LOGIN, ip, key)
    CS->>CS: normalise to +447700900123, look up the idempotency key
    CS->>Lim: address locked? any SMS gateway up?
    CS->>Lim: reserve number per hour, per day, network, country
    alt a limit refuses
        Lim-->>CS: refused, with how long to wait
        CS->>Lim: cancel the reservations already granted
        CS-->>App: "We've sent several codes to +44 ••••••••23. Try again in 60 min."
    else every limit grants
        CS->>Dir: knows(+447700900123)?
        CS->>CS: draw the code uniformly, a 128-bit challenge id
        CS->>H: HMAC(pepper, id, purpose, payment, code)
        CS->>CS: keep only the hash, expire the older challenge
        CS->>C: dispatch(message), after every lock is released
        CS-->>App: masked number, expiry, when a resend is allowed
        C->>W: queue the delivery
        W->>W: sms-primary, else sms-backup
    end
```

## 8. Sequence Diagram: Verifying a Code

```mermaid
sequenceDiagram
    participant App
    participant CS as CodeService
    participant Ch as Challenge monitor
    participant L as Address lockout
    participant H as CodeHasher
    App->>CS: verify(id, "368 391", ip)
    CS->>CS: read the digits, refuse "12a456" before counting
    CS->>CS: network over its failure limit? refuse
    CS->>Ch: lock the challenge
    alt used, failed or expired
        CS-->>App: "This code was already used." and the like
    else address locked
        CS-->>App: "Too many wrong codes for +44 ••••••••23. Try again in 15 min."
    else pending
        CS->>H: hash(id, purpose, payment, digits)
        CS->>CS: compare with every live code in constant time
        alt a match on a real challenge
            CS->>L: succeed(address)
            CS-->>App: VERIFIED, the challenge is used up
        else no match, or a decoy
            CS->>L: fail(address), count the try and the network failure
            CS-->>App: WRONG_CODE with tries left, LOCKED on the fifth
        end
    end
```

## 9. Sequence Diagram: Setting Up an Authenticator App

```mermaid
sequenceDiagram
    participant U as User
    participant Phone as Authenticator app
    participant AS as AuthenticatorService
    participant V as SecretVault
    U->>AS: begin(ana, ana@mail.example)
    AS->>AS: 20 random bytes, the SHA-1 output size
    AS->>V: seal(secret, "totp:ana") with AES-256-GCM
    AS-->>U: secret in Base32 groups and an otpauth URI for the QR code
    U->>Phone: scan the QR code
    Phone-->>U: 492039
    U->>AS: confirm(ana, 492039)
    AS->>V: open the waiting secret
    AS->>AS: HOTP at steps now-1, now and now+1
    alt a step matches
        AS->>AS: switch on, remember the step
        AS-->>U: ten recovery codes, shown once and stored hashed
    else no step matches
        AS-->>U: "That code doesn't match. Check that your phone sets its clock automatically..."
    end
```

## 10. Sequence Diagram: A Failing Gateway and the Circuit Breaker

```mermaid
sequenceDiagram
    participant C as Courier
    participant B as Breaker of sms-primary
    participant P as sms-primary
    participant S as sms-backup
    C->>B: allow()?
    B-->>C: yes, CLOSED
    C->>P: deliver
    P-->>C: gateway timeout
    C->>B: failure(), the third in a row opens it
    C->>S: deliver
    S-->>C: accepted
    Note over C: receipt SENT by sms-backup after "sms-primary: gateway timeout"
    C->>B: allow()? for the next message
    B-->>C: no, OPEN, skip at once
    C->>S: deliver
    Note over B: 30 s later the breaker is HALF_OPEN
    C->>B: allow()?
    B-->>C: yes, one trial
    C->>P: deliver
    P-->>C: accepted
    C->>B: success(), CLOSED again
```

## 11. State Machine Diagrams

### A challenge

```mermaid
stateDiagram-v2
    [*] --> Pending: send, the first code issued
    Pending --> Pending: resend, up to 3 codes, the wait doubling
    Pending --> Pending: wrong code with tries left
    Pending --> Verified: right code on a real challenge
    Pending --> Failed: fifth wrong code
    Pending --> Expired: every code expired, 15 minutes up, or a newer challenge for the purpose
    Verified --> [*]: swept once its 15 minutes are over
    Failed --> [*]: swept once its 15 minutes are over
    Expired --> [*]: swept once its 15 minutes are over
```

### A circuit breaker

```mermaid
stateDiagram-v2
    [*] --> Closed
    Closed --> Closed: success, or fewer than 3 failures in a row
    Closed --> Open: third failure in a row
    Open --> HalfOpen: 30 s cool-off
    HalfOpen --> Closed: the trial succeeds
    HalfOpen --> Open: the trial fails
    HalfOpen --> HalfOpen: the trial is silent for 30 s, so the next caller gets a new one
```

### An authenticator account

```mermaid
stateDiagram-v2
    [*] --> Waiting: begin
    Waiting --> Waiting: begin again, a new secret
    Waiting --> [*]: 10 minutes pass, swept
    Waiting --> On: confirm with a correct code
    On --> On: verify, recovery code, regenerate, rewrap
    On --> Paused: fifth wrong code in a row
    Paused --> On: the pause ends, 1 then 2, 4 up to 60 min
    Paused --> On: a recovery code
    On --> Barred: 100th wrong code in a row
    Barred --> On: a recovery code
    On --> [*]: disable with a current code
```

### An address's lockout

```mermaid
stateDiagram-v2
    [*] --> Clear
    Clear --> Counting: wrong code
    Counting --> Clear: right code
    Counting --> Locked: tenth wrong code in a row
    Locked --> Counting: the lock ends, the next one twice as long, up to 4 h
    Counting --> [*]: a day with no failures, swept
```

## 12. Activity Diagram: Checking an Authenticator Code

```mermaid
flowchart TD
    begin(["verify(user, code)"]) --> digits{"Six digits once spaces and hyphens are dropped?"}
    digits -- no --> malformed(["Refuse: 'A code is 6 digits', no try counted"])
    digits -- yes --> on{"Is the app switched on?"}
    on -- no --> off(["Refuse: not on for this account"])
    on -- yes --> barred{"Barred after 100 wrong codes in a row?"}
    barred -- yes --> recover(["LOCKED: use a recovery code"])
    barred -- no --> paused{"Paused?"}
    paused -- yes --> wait(["LOCKED: try again in N min, the code is not checked"])
    paused -- no --> steps["Candidates: now-1 to now+1, and the same around now+drift"]
    steps --> compute["Compute every candidate's code and compare each in constant time"]
    compute --> match{"Matches a step after the last one accepted?"}
    match -- yes --> accept["Remember the step and the drift, capped at 10"]
    accept --> ok(["VERIFIED, failures cleared"])
    match -- no --> replay{"Matches only steps already used?"}
    replay -- yes --> used(["USED: wait for the next code, no failure counted"])
    replay -- no --> fail["Count a failure"]
    fail --> limit{"Fifth in a row, or the 100th?"}
    limit -- yes --> pause(["LOCKED: pause 1, 2, 4 up to 60 min, or bar"])
    limit -- no --> wrong(["WRONG_CODE: N tries left"])
```

## 13. HOTP and TOTP in Detail

HOTP (RFC 4226) turns a secret and a counter into a code:

```
HOTP(K, C) = Truncate(HMAC(K, C)) mod 10^digits
TOTP(K, t) = HOTP(K, floor(t / 30 s))
```

1. **The counter** is hashed as 8 bytes, big-endian. TOTP (RFC 6238) is HOTP with the counter taken from the clock: the number of whole 30-second periods since 1970.
2. **Dynamic truncation** picks 4 of the HMAC's bytes. The low 4 bits of the last byte give an offset from 0 to 15, and the 4 bytes from there make a number whose top bit is cleared, leaving 31 bits.
3. **The code** is that number mod 10^6, padded with zeros to six digits.

The RFC's first test value, for the secret `12345678901234567890` and counter 0:

| Step | Value |
|---|---|
| HMAC-SHA-1 | `cc93cf18508d94934c64b65d8ba7667fb7cde4b0` |
| Last byte `b0`, low 4 bits | offset 0 |
| Bytes 0 to 3 | `cc93cf18` |
| Top bit cleared | `4c93cf18` = 1,284,755,224 |
| mod 10^6 | **755224** |

What interviewers probe:
- **Why clear the top bit?** So that the 4 bytes mean the same number whether a platform reads them as signed or unsigned. Java's `int` is signed: without the mask, `cc93cf18` would be negative, and so would the code (`truncationClearsTheTopBit`).
- **Why a dynamic offset and not always the first 4 bytes?** If HMAC is a good pseudorandom function, any 4 bytes would do. The RFC's dynamic offset was a cheap hedge, and every app implements it, so it is not optional.
- **Modulo bias.** 2^31 is not a multiple of 10^6. Codes 000000 to 483647 come up 2,148 times in 2^31 and the others 2,147 times, so the likeliest codes are 1 in 2,147 (0.05%) likelier than the rest. That is harmless. With 8 digits the ratio is 22 to 21 (about 5%), still harmless. With 9 it would be 3 to 2, which is one reason codes stop at 8 digits (`lengthsOutsideSixToEightAreRefused`).
- **Is HMAC-SHA-1 still safe?** SHA-1 collisions (SHAttered, 2017) break collision resistance. HMAC's security rests on the compression function being a pseudorandom function, which collisions do not break. RFC 6238 also allows SHA-256 and SHA-512, and this design supports them (`sha256Authenticators`). But some apps ignore the URI's `algorithm` parameter and use SHA-1 whatever it says, so SHA-1 is the default.
- **Secret length.** RFC 4226 requires at least 128 bits and recommends 160. Secrets here are as long as the hash output (20, 32 or 64 bytes), as in RFC 6238's test vectors. A longer one adds nothing: a code can never be stronger than the hash behind it.
- **The year 2038.** The step is computed from 64-bit epoch seconds with `Math.floorDiv`. RFC 6238's vector at 20,000,000,000 s (the year 2603, step 666,666,666) passes (`stepIsWholePeriodsSinceTheEpoch`). A 32-bit signed time would wrap in January 2038, and RFC 6238 requires implementations to go past it.
- **Codes are strings.** One code in ten starts with 0. Codes are kept and compared as strings of digits, so `012345` is never `12345` (`leadingZerosAreKept`).

## 14. Authenticator Apps in Detail

**Setup.**
1. `begin` draws a secret as long as the hash output (20 bytes for SHA-1), seals it, and keeps it as a pending setup for 10 minutes.
2. It returns the secret in Base32 groups of four, for typing, and an `otpauth://` URI in the key URI format most apps read, for the QR code: `otpauth://totp/Example%20App:ana%40mail.example?secret=DWQ2...&issuer=Example%20App&algorithm=SHA1&digits=6&period=30`. The label and issuer are percent-encoded with `%20` for spaces, because some apps would show a `+` literally.
3. `confirm` needs a code from the app. That proves the person scanned the right secret into a working app with a sane clock, before the account depends on it. Only then is the app switched on, and ten recovery codes are returned. A wrong code leaves it off (`confirmSwitchesOn`).
4. Another `begin` replaces a pending secret. An account that is already on refuses a new setup until it is turned off, so a stolen session cannot quietly swap in the attacker's app (`setupExpiresAndCannotRepeat`).

**Base32** (RFC 4648) uses the letters A to Z and the digits 2 to 7. It leaves out 0, 1, 8 and 9, which look like O, I, B and g. Decoding forgives what people do when they type a secret: lower case, spaces, hyphens and missing padding. A look-alike digit is refused, naming the character, instead of being guessed at (`lookAlikesAreRefused`).

**The window and learned drift.** The server's step is `now = floor(time / 30 s)`. The phone's clock may be off, and a code typed at second 29 of a step may arrive in the next one. So the server accepts:
- the steps from `now - 1` to `now + 1` (`window = 1`, the one step of delay RFC 6238 recommends);
- the steps from `now + drift - 1` to `now + drift + 1`, where `drift` is the offset of this user's last success, clamped to ±10 steps.

After each success, `drift = matched step - now`. A phone whose clock falls behind a little each day is followed one step per success, up to 11 steps (5.5 minutes) behind (`driftIsLearned`). A phone with no history is held to one step either side. This is the resynchronisation RFC 6238 describes in section 6. The demo's ana:

| Phone clock | Matched step | Steps accepted | Drift after |
|---|---|---|---|
| right | now | now ± 1 | 0 |
| 30 s slow | now - 1 | now ± 1 | -1 |
| 60 s slow | now - 2 | now ± 1 and now - 1 ± 1 | -2 |
| 90 s slow | now - 3 | now ± 1 and now - 2 ± 1 | -3 |

**Replay.** The step of each accepted code is remembered (`lastStep`), and only later steps are accepted. The same code typed twice, or an older code still inside the window, is refused as `USED`: "This code was already used. Wait for the next one." No failure is counted, because the person submitting twice is usually the owner (`replayIsRefused`). A code seen over a shoulder or read off a screen after the owner used it is worthless. Replay protection does not stop a real-time phishing relay, which uses the code first (Q30). A phone that was ahead and is then corrected must wait until its codes pass the last accepted step: accepted steps never go back (`correctedPhoneWaits`).

**Constant time.** Every candidate step's code is computed and compared with `MessageDigest.isEqual` before anything is decided. The work is the same whether the input matched the first candidate, the last or none. So response times reveal nothing about which step matched, or whether it was an old one.

**Brute force.**

| Rule | Value | Why |
|---|---|---|
| Pause | After 5 wrong codes in a row: 1 min, then 2, 4, 8 ... up to 60 min | Slows guessing to 5 an hour at best, while someone who mistypes waits a minute. During a pause the code is not even checked, so a paused attacker learns nothing (`lockoutEscalates`). |
| Bar | After 100 wrong codes in a row: locked until a recovery code is used | Pauses alone still allow 120 guesses a day, 43,800 a year: enough to get in with about 12% probability, at three codes accepted per guess. NIST SP 800-63B caps consecutive failures at 100 (`hundredWrongCodesBarTheApp`). |
| Recovery codes | Their own counter, same rules | Guessing app codes (which needs the password first) can pause or bar the app, but never blocks the owner's recovery codes. A recovery code lifts both (`recoveryCodesWorkDuringAPause`). |
| Forgetting | After 30 days with no failures | Someone who mistypes now and then never builds up a pause. An attacker gets at most 99 guesses a month without tripping the bar. |

With the bar, an attacker who has the password gets at most 100 guesses, each matching at most 3 codes in a million (6 while a drift is learned): at most 6 × 10^-4 in all. After that they would need a recovery code.

**Recovery codes.**
- Ten codes, each 10 characters from the lower-case Base32 alphabet, so 50 random bits each. They are shown once as `abcde-fghij`, and typed in any case, with or without the hyphen or spaces.
- Stored as `HMAC(pepper, "recovery", user, code)`: a leaked table reveals none of them, and a code cannot be moved to another user.
- Using one removes it. The response says how many are left, and from two left on, asks the user to make new ones.
- Regenerating needs a current app code and replaces all ten, so a stolen session cannot mint codes (`recoveryCodes`).
- Every stored hash is compared before deciding, in constant time.

**Turning it off** needs a current code. It removes the app, any token and the recovery codes together, and setup can then start again (`disableNeedsACurrentCode`).

## 15. Hardware Tokens in Detail

A hardware token is a key fob with a button and a display. Each press shows the HOTP code of its counter and adds one to it. The server keeps its own copy of the counter, which falls behind whenever the button is pressed and the code is not used.

- **Look-ahead.** A code is accepted if it matches any of the next 10 counter values (RFC 4226, section 7.4). The server's counter then moves past the match, so that code and every earlier one stop working: that is what makes HOTP single-use (`lookAheadAcceptsUnseenPresses`). A guess matches one of 10 codes, 10^-5 per guess, which is why the look-ahead stays small.
- **Resynchronisation.** A token pressed more than 10 times unseen is refused. The user then types two consecutive codes. The server searches the next 100 counter values for a pair matching both, and moves its counter past them. A guessed pair matches at a given position with probability 10^-12, so at most 10^-10 per attempt (`resyncWithTwoCodes`, `resyncNeedsConsecutiveCodesNearby`).
- **Replay.** A used code is refused as wrong, and costs a try. To tell a replay from a guess the server would have to compute codes behind its counter too; this design does not, because tokens are rarely double-submitted.
- **Seeds** come from the token's maker in Base32 and must be at least 128 bits (RFC 4226). They are sealed like app secrets, under the context `hotp:<user>` (`tokenSeedsAreChecked`).
- **One lockout per user** covers the app and the token. Both are the same account's second factor, and an attacker should not get two budgets of guesses.

## 16. Sent Codes in Detail

**A challenge** is one request for a code. Its id is 128 random bits (26 Base32 characters). The app sends it back with the code, and it cannot be guessed, so nobody can spend someone else's tries or answer someone else's challenge.

Each code:
- **Is drawn uniformly** with `random.nextInt(1_000_000)`, which rejects out-of-range draws internally. `Math.abs(random.nextInt()) % 1_000_000` would be biased, because 2^31 is not a multiple of 10^6, and for `Integer.MIN_VALUE` it would even be negative. Production passes a `SecureRandom`; tests and the demo pass a seeded generator.
- **Lives 5 minutes**, and never past the challenge's end, 15 minutes after it started (`challengeLifetimeCapsCodes`).
- **Is never stored.** Only `HMAC-SHA256(pepper, challenge id, purpose, SHA-256(payment details), code)` is kept, each part prefixed by its length so that different splits never collide (`codeHashesAreKeyedAndUnambiguous`).

**Why a peppered HMAC?** A six-digit code has a million values. Anyone holding a table of plain SHA-256 hashes, salted or not, recovers every code by trying all million, in milliseconds. Even bcrypt at a typical cost falls in minutes on one GPU, inside the code's five-minute life, while making every check slow for the service. A keyed hash needs no slowness: without the pepper, a 256-bit key kept outside the database (in a KMS or HSM in production), the table is useless.

What each bound part prevents:

| Part | Prevents |
|---|---|
| Challenge id | A code from one challenge working on another, even for the same person and purpose |
| Purpose | A sign-in code confirming a password reset sent to the same number (`codesAreBoundToTheirChallengeAndPurpose`) |
| Payment details, hashed | A code shown for 120.00 EUR to Lake Bakery approving 1200.00 EUR to someone else |
| Length prefixes | `"ab" + "c"` and `"a" + "bc"` hashing alike |

**Tries.** A challenge allows 5 wrong codes in total, across its resends. The fifth ends the challenge, and even the right code is then refused (`wrongCodesCountDown`). Malformed input, such as "12a456", five digits or nothing, is refused before a try is counted, because a typo is not a guess (`malformedInputIsNotATry`). Input is normalised first: spaces, hyphens, a no-break space, and full-width or Arabic-Indic digits all read as ASCII digits (`typedCodesAreNormalised`).

**Resends.** A challenge sends up to 3 codes. The first resend is allowed after 30 seconds, the second after 60 more (`resendWaitDoubles`). A resend never restores tries. **Every unexpired code keeps working**: texts arrive out of order, and someone who asked twice often types the first code after the second arrives (`resendKeepsEarlierCodesWorking`). The cost is that up to 3 live codes triple a guess's odds, which the limits allow for (section 17).

**A new challenge replaces the old.** Asking again for the same address and purpose ends the earlier challenge: its codes stop working and it cannot be resent (`newChallengeSupersedesTheOld`). Each address then has at most one live challenge per purpose, however often someone asks.

**Idempotency keys.** A client that times out and retries sends the same key, and gets the same challenge without a second text (`idempotentRetries`). Keys are:
- **scoped to the destination**, so the same key for another number is unrelated, and one client's keys never collide with another's;
- **fingerprinted** with the purpose and payment details, so the same key for a different request is refused instead of being answered with the wrong challenge;
- **remembered for 10 minutes** (`idempotencyKeysExpire`).

**What the message says.** It names the app, the purpose and the expiry, and says never to share the code (`sendingATextCode`). Texts end with an origin-bound line, `@app.example #368391`, in the WebOTP format. Phones and browsers offer to fill the code in, but only on `app.example`, so a phishing page on another domain never gets it filled automatically. Emails carry no such line, and say instead that the reader may ignore a code they did not ask for (`emailWording`).

**Payment codes (dynamic linking).** A payment code needs the payment details. The text names them ("to confirm paying 120.00 EUR to Lake Bakery"), and their hash is bound into the code's hash. Verifying with a changed amount or payee, or with none, reads as a wrong code (`paymentCodesAreBoundToThePayment`). PSD2's strong customer authentication rules call this dynamic linking: malware that changes a payment after the user saw it cannot reuse the code. Runs of spaces are closed up before hashing, so formatting cannot break the binding.

**No oracles.** An unknown challenge id reads exactly like an expired one (`codesExpire`), and probing unknown ids counts as a network failure (section 17).

## 17. Abuse Prevention in Detail

| Limit | Default | Counted per | Stops |
|---|---|---|---|
| Codes per address per hour | 5 | normalised address | Bombing one person with texts; guessing one person's codes |
| Codes per address per day | 10 | normalised address | The same, paced to stay under the hourly limit |
| Requests per network per hour | 20 | IPv4 address or IPv6 /64 | One client asking for codes to many addresses |
| Texts per country calling code per hour | 1,000 | +44, +882 ... | SMS pumping: the cost of fraud, capped per country |
| Tries per challenge | 5 | challenge | Guessing one code |
| Address lock | 10 wrong codes in a row: 15 min, doubling to 4 h | normalised address | Guessing across many challenges |
| Network failures per hour | 50 | IPv4 address or IPv6 /64 | One client guessing at many challenges, or probing challenge ids |

**The order of checks when sending.**
1. Parse and normalise the address. `+44 7700 900123`, `0044 (7700) 900-123` and `+44.7700.900123` are one number, so writing it differently gets no new allowance (`perNumberLimits`).
2. A live idempotency key returns its challenge.
3. A locked address, or a channel with no gateway available, is refused before any allowance is used.
4. Every limit is reserved, all or nothing.
5. Only then is the address looked up (real or decoy), the code drawn, the older challenge ended and the message queued.

**All or nothing.** Each limiter's `reserve` returns a reservation that can be cancelled. If the network limit refuses after the number's limits granted, both number slots are given back (`refusalsGiveBackEarlierSlots`). Without this, a refused request would still use up the victim's allowance: an attacker whose network is over its limit could keep asking for codes to a victim's number and stop the victim getting any.

**The odds of guessing a sent code.**
- A try matches with probability (codes live) / 10^6: at most 3 × 10^-6, with three codes live.
- One address gets at most 10 codes a day, and each code faces at most the 5 tries of its challenge. So the live codes summed over all tries come to at most 50 a day: **at most 5 × 10^-5 per address per day**, whatever the attacker does.
- A year of continuous attack on one address reaches under 2%. That is why a sent code is best used as a second factor after a password, and why high-value actions use 8 digits (0.02% a year), an authenticator app or a passkey.
- An attacker spreading guesses over many accounts is bounded per network instead: 20 sends and 50 failures an hour. A botnet with many addresses gets around that, which is why production also watches global failure rates (section 25).

**SMS pumping**, also called artificially inflated traffic: a fraudster makes the service send texts to premium-rate or partner numbers whose operator pays the fraudster for each one. Per-address limits do not help, because the fraudster uses many numbers in a range they profit from. The defences here are:
- **a budget per country calling code per hour**, so pumping one country costs at most the budget, while other countries and email keep working (`countryBudget`; the demo sets the budget to 10 to show it);
- **the per-network limit**;
- **decoys use the budget too** (see below).

In production add: blocking premium and unallocated ranges; watching the conversion rate (codes verified ÷ codes sent) per country and prefix, and cutting a budget when it drops; a CAPTCHA or app attestation before sending; and offering email or an app first.

**Enumeration.** For purposes that act on an existing account (sign-in, password reset, payments), a request for an address with no account gets a **decoy** challenge. It has the same response, the same limits (the country budget included), the same answers to wrong codes and the same lockouts. But nothing is sent, and no code can verify, not even by chance: its stored hashes are random bytes (`decoysForUnknownAddresses`). So the page cannot be used to learn who has an account. Confirming a new address (`CONTACT`) always sends a real code, because that address is not expected to have an account (`contactCodesAreAlwaysReal`).

Decoys use up allowance they do not need, on purpose. If they did not, the country budget or the hourly limit would run out for known numbers but not for unknown ones, and the refusals would tell them apart. The address is looked up after the limits on both paths, and sending is asynchronous, so the response time does not depend on whether a text goes out.

**Lockout as a weapon.** Any limit keyed by something an attacker knows, such as a phone number, can be used against its owner.
- Address locks escalate (15 min, 30, 60, 120, 240) but **never become permanent**. A permanent lock on a public phone number would let anyone lock anyone out of text codes.
- A wrong code must be tried against a challenge, and every challenge must be sent, so the send limits bound how fast anyone can lock an address. The victim also gets the texts, which warns them.
- The authenticator's permanent bar is safe because only someone who knows the password can reach it, and the owner's recovery codes are counted separately.
- The remaining risk is real: an attacker can use up a number's daily allowance. Q21 covers the mitigations.

**Networks.** An IPv4 address is one network. An IPv6 subscriber usually gets a whole /64 and can use any of its 2^64 addresses, so IPv6 limits apply to the /64 (`perNetworkLimit`). An IPv4-mapped address (`::ffff:192.0.2.1`) counts as its IPv4 address, and a zone id is ignored, so neither gets round the limit (`networks`). The cost is shared addresses: thousands of phones behind one carrier-grade NAT share an IPv4 address. That is why the network limits are generous, and are one signal among several rather than the main defence (Q24).

**Probing.** Verifying against an unknown challenge id counts as a network failure, so guessing ids is limited like guessing codes (`networkFailureLimit`).

## 18. Delivery in Detail

- **Off the request.** `send` stores the hash, queues the message on an `Executor` and returns. A worker then talks to the gateway. Asking for a code never waits on a slow gateway, and no lock is held while a message is handed over (`deliveryIsQueuedAndNeverLogsTheCode`). In production the executor is a queue (SQS, Kafka) with workers.
- **Failover.** A channel's gateways are tried in priority order. A gateway that times out or throws anything, even an unexpected exception, counts as failing, and the next one takes the message (`failsOverToTheNextGateway`, `unexpectedErrorsFailOver`).
- **Circuit breakers**, one per gateway (`circuitOpensAfterThreeFailures`, `halfOpenTrial`):

| State | Behaviour | Leaves when |
|---|---|---|
| CLOSED | Calls go through; failures in a row are counted | The third failure in a row: OPEN |
| OPEN | Calls are skipped at once, so messages go straight to the next gateway | 30 s later: HALF_OPEN |
| HALF_OPEN | One trial call goes through; the others skip | The trial succeeds: CLOSED. It fails: OPEN. It has not reported back after 30 s: the next caller gets a new trial |

  The last rule matters. A trial call that hangs would otherwise leave the breaker half-open for ever, skipping a gateway that may have recovered (`hungTrialIsGivenUp`).
- **No gateway, no limit used.** If every gateway for a channel has an open circuit, a request is refused before any limit is reserved, with a pointer to email or the app. Email keeps working while texts are down (`noGatewayNoText`).
- **Receipts** record each message's status (QUEUED, SENT or FAILED), the gateway that sent it, and why earlier gateways failed. They never hold the text, and `Message.toString()` leaves it out, so codes never reach a log. A receipt is only replaced, never re-added, so a delivery that finishes after its challenge was swept leaves nothing behind.

## 19. Secrets at Rest in Detail

Sent codes and recovery codes are hashed. Authenticator secrets and token seeds cannot be, because the server must compute the same codes as the phone. They are encrypted instead.

- **AES-256-GCM.** Authenticated encryption: a changed bit in the ciphertext or the nonce makes `open` fail instead of returning a wrong secret (`tamperingIsDetected`).
- **A fresh 96-bit random nonce per seal.** Sealing one secret twice gives different ciphertexts, so equal secrets cannot be spotted in the table (`sealingTwiceDiffers`). With random nonces, one key should seal fewer than 2^32 secrets (NIST SP 800-38D), and rotation keeps each key well under that.
- **The owner as associated data.** Each secret is sealed with `totp:<user>` or `hotp:<user>` as GCM's additional authenticated data. A sealed secret copied onto another account's row does not open there, so someone who can write to the database cannot move an authenticator between accounts (`sealedSecretsAreBoundToTheirAccount`).
- **Key ids, rotation, rewrap and retirement.** Every sealed value names its key. `rotate` makes a new key current while older keys still open what they sealed. `rewrapSecrets` reseals everything under the current key, including setups still waiting for their first code. Only then may the old key be retired (`rotationRewrapAndRetire`, `rotationKeepsEveryFactorWorking`). Retiring too early is caught by `check()`, which opens every secret (`checkCatchesSecretsThatNoLongerOpen`).
- **Short-lived plaintext.** An opened secret lives in a byte array that is zeroed in a `finally` block as soon as the codes are computed. Java cannot promise there is no copy elsewhere, but it keeps the window small.
- **Two keys, two jobs.** The pepper (for hashes) and the vault key (for secrets) are separate, so compromising or rotating one leaves the other alone. Neither is stored in the database it protects.

In production this is envelope encryption: the vault key is a data key, encrypted by a master key that never leaves a KMS or HSM. Services unwrap the data key at startup and keep it in memory, and rotating the master key rewraps only the data keys.

## 20. Limiters and Lockouts in Detail

**Sliding window log.** `SlidingWindowLimiter` keeps, per key, the times of up to `limit` recent events, and allows an event when fewer than `limit` happened in the last window. It is exact. A fixed window that counts per clock hour would allow 5 at 09:59 and 5 more at 10:00, ten in two minutes (`noBurstAtTheBoundary`). Memory is O(limit) per active key, which is small for limits of 5 to 50. A sliding window counter (two fixed windows, weighted) uses O(1) per key with a small error, and would suit bigger limits such as the country budget of 1,000.
- Every read and change of a key's log runs inside `ConcurrentHashMap.compute`, so it is atomic without a lock of its own. The time is read inside it too, so logs stay in order.
- `reserve` returns a `Reservation` whose `cancel` removes exactly the event it added. A refusal says how long until the oldest event ages out (`cancelledReservationsGiveTheSlotBack`).
- `record` counts an event whether or not the limit is reached, as failures need, and keeps only the newest `limit` times. That is enough to answer "how long until it is under the limit", and stays bounded.
- `sweep` drops logs whose events have all aged out, and a log emptied by any operation is removed in the same step, so idle keys cost nothing (`recordAndSweep`).

**Lockout.** `Lockout` counts failures in a row per key, under a policy:

| Policy | Addresses (sent codes) | Users (apps and tokens) |
|---|---|---|
| Failures before a lock | 10 | 5 |
| First lock, doubling up to | 15 min, up to 4 h | 1 min, up to 1 h |
| Hard limit (barred until a success) | none | 100 in a row |
| Forgotten when unlocked and quiet for | 1 day | 30 days |

Each key's state is an immutable record replaced inside `compute`, so concurrent failures are never lost. A sweep removes a state only if it is unchanged since the sweep looked. While a key is locked, callers refuse without checking the code. A lock lasts `base × 2^locks`, capped at the maximum, with the exponent capped too so it cannot overflow (`lockoutDoublesAndForgets`, `hardLimitBarsUntilASuccess`).

## 21. Data Flow Diagram

```mermaid
flowchart LR
    client(["App or browser"])
    api["API: send, resend, verify, setup"]
    subgraph sent["Sent codes"]
        cs["CodeService"]
        limits[("Limiter logs and lockouts")]
        store[("Challenges: code hashes only")]
        keys[("Idempotency keys")]
    end
    subgraph apps["Authenticators"]
        as["AuthenticatorService"]
        accounts[("Accounts: sealed secrets, last step, drift, hashed recovery codes")]
    end
    kms[("KMS: pepper and vault key")]
    dir[("Account directory")]
    queue[["Delivery queue"]]
    workers["Delivery workers with circuit breakers"]
    sms(["SMS gateways"])
    mail(["Email gateway"])
    phone(["User's phone or inbox"])
    client --> api
    api --> cs
    api --> as
    cs <--> limits
    cs <--> store
    cs <--> keys
    cs -- "known address?" --> dir
    cs -- "message with the code" --> queue
    queue --> workers
    workers --> sms
    workers --> mail
    workers -- "receipts, never the text" --> store
    as <--> accounts
    kms -. "pepper" .-> cs
    kms -. "pepper and vault key" .-> as
    sms -. "text" .-> phone
    mail -. "email" .-> phone
    phone -. "the user types the code" .-> client
```

## 22. Design Patterns, Principles and Best Practices

### Design patterns

| Pattern | Where | Why it fits here |
|---|---|---|
| **Facade and composition root** | `OtpSystem` | Builds the services with what they share (clock, random generator, keys, courier) and offers `check()` over both. Production swaps the generator, the keys and the executor in one place. |
| **Strategy** | `Provider`, `Directory`, `Executor`, `Clock`, `RandomGenerator`, `HmacAlgorithm` | Gateways, account lookup, threading, time and randomness are injected, so tests are deterministic and production changes none of the services. |
| **Chain of responsibility (failover)** | `Courier.deliver` | Gateways are tried in order until one takes the message. |
| **Circuit breaker** | `CircuitBreaker` | Stops calling a dead gateway, and tries it with one call before trusting it again. |
| **State machine** | Challenge status, breaker state, lockout state | Each has a few states and explicit moves between them, so every refusal comes from the state, not from scattered flags. |
| **Value objects** | `Destination`, `SendRequest`, `ChallengeView`, `Verification`, `Sealed`, `Receipt`, the lockout's state | Immutable records: normalised once, and safe to share between threads. |
| **Idempotency key** | `SendRequest.withKey` | A retried request returns the first challenge without a second text. |
| **Producer and consumer** | `Courier.dispatch` on an `Executor` | Requests return at once; workers deal with slow gateways. |
| **Reservation with compensation** | `SlidingWindowLimiter.reserve` and its `cancel` | Several limits are taken all or nothing without a global lock. |
| **Null object** | Decoy challenges | An unknown address takes the same path as a known one, minus the message, so nothing branches where it could be seen. |
| **Envelope encryption with key ids** | `SecretVault`, `Sealed.keyId` | Keys rotate without downtime, and every secret says which key opens it. |
| **Lock striping** | 64 stripes in `CodeService` | Serialises sends per address in fixed memory, instead of a lock object per address that must be cleaned up. |
| **Scrubber** | `sweep()`, `check()` | Memory stays bounded, and the invariants are recomputed from the state. |

### Principles

| Principle | Where | Why |
|---|---|---|
| **Single responsibility** | Hashing (`CodeHasher`), encryption (`SecretVault`), limits (`SlidingWindowLimiter`, `Lockout`), delivery (`Courier`), wording (`Templates`), parsing (`Destination`, `CodeFormat`) | Each security property lives in one small class that can be reviewed and tested alone. |
| **Dependency inversion** | The services depend on `Provider`, `Directory`, `Executor`, `Clock` and `RandomGenerator` | The core does not know which gateway, database or thread pool it runs with. |
| **Open/closed** | `Provider`, `Purpose`, `HmacAlgorithm` | A new gateway, purpose or hash is an addition, not a change to the services. |
| **Defence in depth** | Tries per challenge, address locks, network limits, country budgets, peppered hashes, AEAD, constant time | Each layer assumes another may fail: a leaked table, a botnet, a timing probe. |
| **Fail closed** | A secret that will not open, a retired key, a tampered ciphertext, no gateway | Refuse rather than guess: a secret that does not open is an error, never a pass. |
| **Least information** | Masked addresses, unknown ids that read as expired, decoys, receipts without text | Responses and logs reveal only what the user needs. |
| **No calls out under a lock** | Messages are dispatched after the stripe and challenge locks are released | A slow gateway can never block other requests. |
| **Kerckhoffs's principle** | Standard algorithms only: RFC 4226 and 6238, HMAC-SHA256, AES-GCM | Security rests on the keys, never on the code being secret. This repository can be public. |

### Best practices

| Practice | Where |
|---|---|
| Codes drawn uniformly from a cryptographic generator | `nextInt(bound)`, never `abs(nextInt()) % n`; `SecureRandom` in production |
| Constant-time comparison, with every candidate computed first | `CodeHasher.same`, TOTP matching, recovery codes, HOTP resync |
| A peppered HMAC, never a plain hash, for low-entropy codes | `CodeHasher` |
| AEAD, with associated data binding the owner | `SecretVault`, with `totp:<user>` |
| Key ids on everything encrypted | `Sealed.keyId` |
| Normalise before limiting | `Destination.parse`, `Networks.of` |
| Validate input before counting a try | `CodeFormat.digits` |
| Codes are strings, not numbers | `CodeFormat.pad` |
| Zero secrets after use | `Arrays.fill` in `finally` blocks |
| Bounded memory | Limiter logs trimmed to the limit; sweeps for challenges, keys, setups and lockouts |
| Messages written for people, with waits that read naturally | `Waits.describe`: "30 s", "15 min", "2 h" |
| Every RFC test vector checked | `HotpTest`, `TotpTest`, `Base32Test` |
| Deterministic, mutation-checked tests | A test clock, a seeded generator and a manual executor. Each guard was removed once to see a test fail. |

## 23. Concurrency and Thread Safety

| Shared state | Protection | Guarantee (and test) |
|---|---|---|
| Sends to one address | One of 64 lock stripes, chosen by the address | The idempotency check, the limits and replacing the older challenge happen as one step per address (`sendsRespectTheHourlyLimit`). |
| A challenge's codes, tries and status | The challenge's monitor | Sixteen threads typing the right code: exactly one succeeds (`oneCodeOneSuccess`). Sixteen guessing: five tries between them (`guessesNeverExceedTheLimit`). |
| Limiter logs | `ConcurrentHashMap.compute` per key | Each reserve, record or cancel is one atomic step. |
| Lockout states | Immutable states replaced in `compute` | No failure is lost; a sweep removes only states that did not change. |
| An authenticator account | The account's monitor | Sixteen threads typing one app code: exactly one is accepted (`authenticatorCodeOnceUnderRace`). Disabling and regenerating check the code and change the account in one step. |
| Pending setups | Conditional `remove` and `replace` | A sweep or a rewrap never removes or overwrites a newer setup. |
| Vault keys | `rotate` and `retire` synchronized; the current key id volatile | New seals use the current key; rotation never blocks opening. |
| Circuit breakers | Synchronized methods | Exactly one caller gets the half-open trial. |
| Receipts | Concurrent maps; receipts replaced, never re-added | A late delivery cannot bring back a swept challenge's receipt. |

**Lock order.** Sending and resending take the address's stripe, then the challenge's monitor. Ending an older challenge takes its monitor after the new one's is released, under the same stripe (it is the same address). Verifying takes only the challenge's monitor, and account monitors are taken alone. Nothing calls a gateway while holding a lock: messages are dispatched after every lock is released. So no cycle exists, and no deadlock is possible.

**Two soft limits, on purpose.** Two checks are not atomic with their counting:
- The network failure limit is read before a verify and counted after it. A burst of concurrent wrong codes from one network can pass the 50 by the number of requests in flight.
- The address lock is checked under one challenge's monitor and counted in the lockout. Concurrent wrong codes against the address's other live challenges (at most one per purpose) can overshoot the 10 by a few.

Both could be exact: verify could take the address's stripe, and could reserve a failure slot before checking and cancel it on success. That would serialise every verify for an address and briefly count right codes as failures, while the limit that decides a code's odds, tries per challenge, is already exact.

**Tests.** `ConcurrencyTest` holds sixteen threads at a latch and releases them together for each race above, then checks the exact counts and runs `check()`.

## 24. Edge Cases and Cross-Questions

| # | Interviewer asks | Answer | Test |
|---|---|---|---|
| 1 | Do you follow RFC 4226 exactly? | The ten HOTP values of RFC 4226 come out for counters 0 to 9 with the RFC's 20-byte secret. | `rfc4226Vectors` |
| 2 | Walk me through dynamic truncation. | The last byte's low four bits pick the offset; the four bytes from there, top bit cleared, as the RFC's worked examples show. | `truncationMatchesTheRfcWorkedExamples` |
| 3 | A hash full of 0xff bytes? | The top bit is cleared, so the number is never negative. | `truncationClearsTheTopBit` |
| 4 | A code that starts with 0? | Codes are strings of digits: 012345 keeps its zero. | `leadingZerosAreKept` |
| 5 | 8-digit codes? 5? 9? | 6 to 8: an 8-digit code keeps two more digits of the same number; 5 and 9 are refused. | `lengthsOutsideSixToEightAreRefused` |
| 6 | TOTP with SHA-1? | All six RFC 6238 test times give the RFC's 8-digit codes. | `sha1Vectors` |
| 7 | And SHA-256? | The same, with the RFC's 32-byte seed. | `sha256Vectors` |
| 8 | And SHA-512? | The same, with the RFC's 64-byte seed. | `sha512Vectors` |
| 9 | What happens in 2038? | Nothing: the step is a 64-bit count of 30-second periods, and the RFC's vector for the year 2603 passes. | `stepIsWholePeriodsSinceTheEpoch` |
| 10 | Is your Base32 standard? | RFC 4648's test strings encode exactly, padded or not, and decode back. | `rfc4648Vectors` |
| 11 | The user types the secret by hand, in lower case with spaces? | Accepted: case, spaces, hyphens and missing padding are forgiven. | `decodingForgivesHowPeopleType` |
| 12 | They type 0 for O, or 1 for I? | Refused with the character named, rather than guessed at. | `lookAlikesAreRefused` |
| 13 | Secrets of any length? | Any bytes survive encoding and decoding unchanged. | `anyBytesRoundTrip` |
| 14 | Someone copies ana's sealed secret onto ben's row? | It does not open: the account is GCM's associated data. | `sealedSecretsAreBoundToTheirAccount` |
| 15 | Two users with the same secret: does it show in the table? | No: each seal has a fresh nonce, so the ciphertexts differ. | `sealingTwiceDiffers` |
| 16 | One bit of a sealed secret is flipped? | The GCM tag catches it, in the ciphertext or the nonce. | `tamperingIsDetected` |
| 17 | How do you rotate the encryption key? | Rotate, rewrap, then retire: old secrets open until they are rewrapped. | `rotationRewrapAndRetire` |
| 18 | Why not SHA-256 of the code? | A million codes are reversed at once; the hash is keyed by the pepper and length-prefixed. | `codeHashesAreKeyedAndUnambiguous` |
| 19 | "123 456", or full-width digits? | Spaces, hyphens, a no-break space, full-width and Arabic-Indic digits all read as 123456. | `typedCodesAreNormalised` |
| 20 | Letters, or five digits? | Refused with a message saying what a code looks like. | `malformedCodesAreRefused` |
| 21 | How do waits read? | "30 s", "15 min", "2 h", rounded up. | `waitsReadNaturally` |
| 22 | +44 7700 900123 or 0044 (7700) 900-123? | One number, masked to its country code and last two digits. | `phoneNumbersAreNormalised` |
| 23 | A number without its country code? | Refused with an example of the right form; so are numbers too short, too long, with letters or starting +0. | `badPhoneNumbersAreRefused` |
| 24 | An email in capitals with spaces around it? | Trimmed and lower-cased; no dotted domain, two @ or inner spaces are refused. | `emailAddresses` |
| 25 | How do you know a number's country? | Calling codes are prefix-free: +1 and +7, the two-digit codes listed, otherwise three digits. | `callingCodesArePrefixFree` |
| 26 | IPv6 users can rotate addresses. | Limits apply to the /64; an IPv4-mapped address counts as its IPv4 address. | `networks` |
| 27 | What does the text say? | The purpose, the expiry, never to share it, and the origin-bound line; the response shows only the masked number. | `sendingATextCode` |
| 28 | And the email? | It says the reader may ignore it, and has no origin-bound line; a contact code names what it confirms. | `emailWording` |
| 29 | A payment code? | It needs the payment details, and names them in the text. | `paymentCodesNameThePayment` |
| 30 | The client retries after a timeout? | The same idempotency key returns the same challenge, with no second text; reused for another purpose, it is refused. | `idempotentRetries` |
| 31 | How long is a key remembered? | Ten minutes; after that it starts a new challenge. | `idempotencyKeysExpire` |
| 32 | No client address, a blank key, no destination? | Refused before anything happens. | `malformedRequestsAreRefused` |
| 33 | The right code twice? | Accepted once; then "This code was already used." | `rightCodeVerifiesOnce` |
| 34 | How many tries? | Five per challenge. Each wrong code says how many are left, and the fifth ends it. | `wrongCodesCountDown` |
| 35 | Does a typo like 12a456 cost a try? | No: malformed input is refused before a try is counted. | `malformedInputIsNotATry` |
| 36 | An expired code? An unknown challenge id? | Both read "This code has expired", so ids are no oracle. | `codesExpire` |
| 37 | A sign-in code used for a password reset? | Refused: the purpose is bound into the hash. | `codesAreBoundToTheirChallengeAndPurpose` |
| 38 | Malware changes the payment after the code is sent? | The changed amount or payee reads as a wrong code. | `paymentCodesAreBoundToThePayment` |
| 39 | Texts arrive out of order after a resend? | The earlier code still works; tries are not restored. | `resendKeepsEarlierCodesWorking` |
| 40 | The user hammers "resend"? | 30 s, then 60 s, then no more: three codes per challenge. | `resendWaitDoubles` |
| 41 | The user starts again? | The new challenge replaces the old, whose codes stop working. | `newChallengeSupersedesTheOld` |
| 42 | Can resends keep a challenge alive for ever? | No: it ends 15 minutes after it started. | `challengeLifetimeCapsCodes` |
| 43 | Someone bombs one number with texts? | The sixth in an hour is refused however the number is written; the eleventh in a day waits for the day. | `perNumberLimits` |
| 44 | One client asks for codes to many numbers? | The network limit refuses it, and a whole IPv6 /64 is one network. | `perNetworkLimit` |
| 45 | SMS pumping? | A budget per country per hour caps it; other countries and email still work. | `countryBudget` |
| 46 | Does a refused send use up the number's allowance? | No: slots granted earlier are given back. | `refusalsGiveBackEarlierSlots` |
| 47 | Guessing across many challenges? | Ten wrong codes in a row lock the number for 15 minutes, the next ten for 30. | `numberLockEscalates` |
| 48 | A bot guessing at many challenges, or probing ids? | The network failure limit stops it, and unknown ids count. | `networkFailureLimit` |
| 49 | Can the reset page tell who has an account? | No: an unknown address gets a decoy that looks and limits the same but sends nothing. | `decoysForUnknownAddresses` |
| 50 | Confirming a new number that no account has? | Always a real code. | `contactCodesAreAlwaysReal` |
| 51 | A gateway fails? | The next one sends, and the receipt says which one and why. | `failsOverToTheNextGateway` |
| 52 | A gateway throws a NullPointerException? | It counts as failing, and the next gateway still sends. | `unexpectedErrorsFailOver` |
| 53 | A gateway is down for an hour? | After three failures its circuit opens and it is skipped. | `circuitOpensAfterThreeFailures` |
| 54 | When do you try it again? | After 30 s, with one trial: failure reopens the circuit, success closes it. | `halfOpenTrial` |
| 55 | The trial call hangs? | Given up after another 30 s, so the breaker cannot stay half-open. | `hungTrialIsGivenUp` |
| 56 | Every SMS gateway is down? | Refused at once, with a pointer to email or the app, before any limit is used. | `noGatewayNoText` |
| 57 | Does the request wait for the gateway? Is the code logged? | No and no: delivery is queued, and receipts and logs never hold the text. | `deliveryIsQueuedAndNeverLogsTheCode` |
| 58 | What does setup show? | A 20-byte secret in Base32 groups of four, and an otpauth URI. | `setupShowsSecretAndUri` |
| 59 | When is the app switched on? | When it shows a correct code, which returns ten recovery codes. | `confirmSwitchesOn` |
| 60 | A setup abandoned halfway? Set up twice? | It expires after 10 minutes; an account already on refuses another. | `setupExpiresAndCannotRepeat` |
| 61 | The phone's clock is 30 s off? | One step either side is accepted, not two. | `windowOfOneStep` |
| 62 | Someone replays a code? | Refused as used, without counting a failure. | `replayIsRefused` |
| 63 | A phone that slowly falls behind? | Followed one step per success, up to 11 steps; a phone with no history is held to one. | `driftIsLearned` |
| 64 | A phone that was ahead is corrected? | It waits until its codes pass the last step used. | `correctedPhoneWaits` |
| 65 | Brute force on the app? | Five wrong codes pause it for a minute, the next five for two; no code is checked during a pause. | `lockoutEscalates` |
| 66 | An attacker with the password guesses for months? | After 100 wrong codes in a row the app stays locked until a recovery code is used. | `hundredWrongCodesBarTheApp` |
| 67 | Do the attacker's guesses lock the owner out? | No: recovery codes have their own counter, work during a pause and lift it. | `recoveryCodesWorkDuringAPause` |
| 68 | Recovery codes? | Single use, typed in any case; regenerating needs a current code and replaces them all. | `recoveryCodes` |
| 69 | Turning it off? | Needs a current code; afterwards nothing works and setup can start again. | `disableNeedsACurrentCode` |
| 70 | SHA-256 authenticators? | A 32-byte secret, a URI that says so, and codes checked with SHA-256. | `sha256Authenticators` |
| 71 | A token pressed a few times unseen? | The look-ahead of 10 accepts it, and older codes stop working. | `lookAheadAcceptsUnseenPresses` |
| 72 | A token pressed 40 times? | Refused until two consecutive codes resynchronise it. | `resyncWithTwoCodes` |
| 73 | Any two codes to resynchronise? | They must be consecutive, and within 100 presses. | `resyncNeedsConsecutiveCodesNearby` |
| 74 | A weak token seed? | Under 128 bits is refused. | `tokenSeedsAreChecked` |
| 75 | A fixed or a sliding window? | Sliding: after five at 09:59, a sixth at 10:00 is refused. | `noBurstAtTheBoundary` |
| 76 | Can a reservation be undone? | Cancelling gives the slot back; cancelling a refusal changes nothing. | `cancelledReservationsGiveTheSlotBack` |
| 77 | Memory for failure logs? | Logs keep only the newest events, and sweeps forget keys whose events aged out. | `recordAndSweep` |
| 78 | How does a lockout escalate? | It doubles up to its cap, a success clears it, and a quiet day forgets it. | `lockoutDoublesAndForgets` |
| 79 | And its hard limit? | No wait and no sweep frees a barred key; only a success does. | `hardLimitBarsUntilASuccess` |
| 80 | Two requests with the right code at once? | Exactly one succeeds. | `oneCodeOneSuccess` |
| 81 | Sixteen guesses at once? | Five tries between them, never more. | `guessesNeverExceedTheLimit` |
| 82 | Sixteen sends to one number at once? | Exactly five texts. | `sendsRespectTheHourlyLimit` |
| 83 | One app code from sixteen threads? | Exactly one is accepted. | `authenticatorCodeOnceUnderRace` |
| 84 | Memory for ended challenges? | Swept with their receipts and idempotency keys. | `sweepForgetsEndedChallenges` |
| 85 | Abandoned setups? | Swept once expired; confirming one then says it expired. | `sweepForgetsUnconfirmedSetups` |
| 86 | Key rotation in a live system? | Every factor keeps working, setups still waiting included. | `rotationKeepsEveryFactorWorking` |
| 87 | How would you know a secret no longer opens? | `check()` opens every secret and reports the one that does not. | `checkCatchesSecretsThatNoLongerOpen` |

## 25. Scaling to Production

- **Sent-code state in Redis**, or another store with atomic scripts. A challenge is a hash with a 15-minute TTL: id, address, purpose, payment hash, code hashes with their expiries, tries and status. Verifying is one Lua script that checks the status, compares, counts the try and sets the status, so check-and-count stays atomic across servers, as the challenge's monitor makes it here. Limiter logs are sorted sets (`ZADD`, `ZREMRANGEBYSCORE` and `ZCARD` in one script) or sliding window counters; lockouts are hashes with TTLs; idempotency keys are `SET key value NX EX 600`. TTLs replace most of `sweep()`.
- **Authenticator state in the user database.** `last_step` is updated with compare-and-set: `UPDATE factors SET last_step = ? WHERE user_id = ? AND last_step < ?`. Two servers verifying the same code race, and only one update succeeds.
- **Keys in a KMS or HSM.** The pepper and the data keys are unwrapped at startup and held in memory, with key ids for rotation. Some deployments compute the HMAC inside the HSM, so the pepper never leaves it.
- **Delivery.** A queue (SQS, Kafka) between the API and the senders. Senders per provider, with timeouts, retries with backoff and circuit breakers. Delivery receipts arrive by webhook and move a message to DELIVERED or UNDELIVERED. Routing per country picks the provider with the best delivery and price, with voice or email as fallbacks.
- **Fraud controls.** The conversion rate (verified ÷ sent) per country, prefix and network, with alerts and automatic budget cuts. Blocklists of premium and unallocated ranges. A CAPTCHA or device attestation (Play Integrity, App Attest) before sending. Per-account limits in the sign-in service, on top of the per-address ones here.
- **Multiple regions.** A challenge stays in the region that created it: its id carries a region prefix, and verifies are routed there. Per-address limits live with the challenge's region; the country budget is a global counter, or regional shares reconciled every few seconds. TOTP needs only the sealed secret and `last_step`, which travel with the user's record, with one writing region per user so the compare-and-set holds.
- **Observability.** Metrics: sends, verifies and outcomes by purpose, channel and country; delivery latency and failures per provider; breaker states; lockouts and decoys. Logs never hold codes, secrets or full phone numbers. Setup, disabling, recovery code use and regeneration are audit events, and the user is told about each by another channel.
- **Standards.** NIST SP 800-63B treats SMS as a restricted authenticator, because of SIM swap and number porting, and caps consecutive failures at 100. PSD2's strong customer authentication rules require dynamic linking for payments, and at most five consecutive failed attempts before a block. Phone numbers and email addresses are personal data under GDPR: keep them only as long as needed, and mask them in logs.

## 26. Design Decisions and Trade-offs

No design is best in every setting. Each row records what this solution chose, what else was considered, why the choice fits these requirements, and what it costs or when the alternative wins.

### Codes and algorithms

| Decision | Chosen | Alternatives | Why | Cost / when the alternative wins |
|---|---|---|---|---|
| Code length | 6 digits; 6 to 8 allowed | 4 digits; 8 everywhere; letters and digits | Easy to type from a notification; the limits bound the odds | 4 digits are a hundred times weaker. 8 digits suit payments and other high-value actions; letters are slower to type on a phone. |
| Sent codes | Random, drawn uniformly, stored as a hash | HOTP of a per-user counter; a TOTP per user | Nothing to predict, and no per-user secret to keep | A derived code needs no storage at all, but needs a secret per user and makes every code computable by whoever holds it |
| TOTP hash | HMAC-SHA-1 by default; SHA-256 and SHA-512 possible | SHA-256 by default | Every app supports SHA-1, and HMAC-SHA-1 is not weakened by SHA-1's collisions | Some apps ignore the algorithm parameter and show wrong codes. SHA-256 suits a deployment whose own app reads the codes. |
| TOTP window | One step either side, plus a learned drift of up to 10 | Two or more steps fixed; no drift | Three codes in a million per guess, while slow clocks are followed | A wider fixed window forgives a badly set phone on the first try, at more risk per guess |
| TOTP replay | Remember the last step; a replay is USED and not counted | Remember used codes; count replays as failures | One number per user, and an owner who submits twice is not punished | A phone corrected from ahead must wait. Remembering codes instead would allow an earlier step's code after a later one. |
| HOTP replay | Reads as wrong and costs a try | Look behind the counter to report USED | Simpler; tokens are rarely submitted twice | A double submit from a token costs a try |
| Lockout scope | One per user, for the app and the token | One per factor | One budget of guesses per account | A broken token can pause the app too |

### Storage

| Decision | Chosen | Alternatives | Why | Cost / when the alternative wins |
|---|---|---|---|---|
| Sent codes | HMAC-SHA256 under a pepper | Plaintext; SHA-256; bcrypt or Argon2 | A leaked table reveals nothing, and checking is cheap | The pepper must live in a KMS and be rotated with key ids. A slow hash adds little against a million values. |
| Authenticator secrets | AES-256-GCM, the owner as associated data, key ids | Plaintext; database-level encryption only; an HSM that computes the codes | A database dump or a moved row is useless | Key management work. An HSM that computes codes keeps secrets out of application memory entirely, at more cost and latency. |
| Recovery codes | 50 random bits, HMAC under the pepper | bcrypt or Argon2 without a pepper; 80 or more bits | A cheap check; the pepper defeats offline guessing | If the pepper leaks with the table, 2^50 can be searched offline. A slow hash or longer codes add margin at a cost to every use or to typing. |
| Keys | One pepper and one vault key, separate | One key for both; a key per purpose | Each job's key rotates alone | Rotating the pepper needs a key id per hash, and old peppers kept while recovery codes use them (Q15) |

### Tries, resends and challenges

| Decision | Chosen | Alternatives | Why | Cost / when the alternative wins |
|---|---|---|---|---|
| Tries | 5 per challenge, never restored by a resend | 5 per code; restored by resends | Resends cannot buy more guesses | Someone who mistypes five times must start again |
| Earlier codes after a resend | Keep working until they expire | Only the newest code works | Texts that arrive out of order do not fail the user | Up to 3 live codes triple a guess's odds |
| Code life | 5 minutes, inside a 15-minute challenge | 10 minutes; 30 seconds; no cap | Covers slow delivery while keeping the window short | Congested networks sometimes deliver later than 5 minutes |
| A new challenge | Ends the older one for the same address and purpose | Keep both | At most one live challenge per purpose | Two tabs asking at once: the first tab's code stops working |
| Idempotency keys | Per destination, fingerprinted, kept 10 minutes | Global; per client; kept for a day | No collisions between users, and misuse is refused | A client retrying after 10 minutes sends another text |

### Abuse

| Decision | Chosen | Alternatives | Why | Cost / when the alternative wins |
|---|---|---|---|---|
| Limiter | Sliding window log | Fixed window; token bucket; sliding window counter | Exact, and cheap for limits of 5 to 50 | O(limit) memory per key. A counter is O(1) with a small error; a token bucket allows bursts on purpose. |
| Several limits | Reserve all or nothing, cancel on refusal | Check all, then count all; count as you go | No allowance used by refusals, and no global lock | A cancelled slot is briefly held where another request could have used it |
| Address lockout | Escalating, never permanent | Permanent after N failures; none | Phone numbers are public: a permanent lock would let anyone lock anyone out | Persistent guessing stays possible, at 50 code-tries a day: under 2% a year |
| App lockout | Escalating, and barred at 100 in a row | Escalating only; barred sooner | NIST's cap, and only someone with the password can reach it | An attacker with the password can bar the owner, who then needs a recovery code |
| Unknown addresses | Decoys with the same limits | Say "no account"; send anyway | No enumeration, and no cost | Someone who mistypes their address gets no hint |
| Network key | The IPv4 address, or the IPv6 /64 | The full IP address; a /48; the ASN | Matches how addresses are handed out | Users behind one carrier NAT share a limit. A /48 per customer would give one customer 65,536 networks. |
| Country budget | Fixed, per calling code per hour | Per prefix; set by conversion rate | A simple cap on the worst case | A busy country can reach a fixed budget legitimately; production budgets follow conversion rates |

### Delivery

| Decision | Chosen | Alternatives | Why | Cost / when the alternative wins |
|---|---|---|---|---|
| Sending | Queued on an executor | Inline in the request | Requests return at once, without a gateway's latency | Delivery status arrives later; the response cannot say "delivered" |
| Gateway choice | Priority order, with failover | Round robin; cheapest per country; send through two at once | Simple and predictable | Sending through two gateways at once improves delivery at twice the cost |
| Breaker | Failures in a row, a fixed cool-off, one trial | A failure rate over a window; a growing cool-off | Easy to reason about and test | A gateway failing one call in three never opens; a rate-based breaker would catch it |

### Concurrency and memory

| Decision | Chosen | Alternatives | Why | Cost / when the alternative wins |
|---|---|---|---|---|
| Serialising sends per address | 64 lock stripes | A lock object per address; one global lock | Fixed memory, nothing to clean up | Unrelated addresses on one stripe briefly wait for each other |
| Locks when verifying | The challenge's monitor only | The address's stripe as well | Verifications of different challenges run in parallel | The address lock and the network failure limit can overshoot by a few (section 23) |
| Clean-up | An explicit `sweep()` | Expiring maps (Caffeine); TTLs in Redis | No library; explicit and testable | Someone must schedule it; Redis TTLs do it for free in production |

## 27. Interview Q&A

Follow-up questions an interviewer typically asks once the design is on the board. Try answering before reading the answer.

### Algorithms

#### Q1. Explain HOTP and TOTP in a sentence each.

HOTP is `Truncate(HMAC-SHA-1(secret, counter)) mod 10^6`: the device and the server each keep a counter that moves forward with every code. TOTP is the same with the counter replaced by the number of 30-second periods since 1970, so the two stay in step through their clocks instead of a shared counter. Truncation takes the 4 bytes at the offset named by the hash's last 4 bits and clears the top bit. Both are symmetric: the server holds the same secret as the device. That is why the secret must be encrypted rather than hashed (Q13), and why anyone who learns the secret can make codes for ever.

#### Q2. Why HMAC and not simply SHA-1(secret + counter)?

A bare hash of a secret and a message is not a safe keyed hash. With Merkle-Damgård hashes such as SHA-1 and SHA-256, knowing `H(secret ‖ m)` lets anyone compute `H(secret ‖ m ‖ padding ‖ more)` without the secret (length extension). HMAC is proven to be a pseudorandom function under weaker assumptions than collision resistance, which is exactly the property a code generator needs. And it is the standard: every authenticator app computes HMAC, so nothing else would interoperate.

#### Q3. SHA-1 is broken. Why use it?

SHA-1's collision resistance is broken: two inputs with the same hash can be found. HMAC does not rely on collision resistance, only on the compression function behaving like a pseudorandom function, and no attack threatens HMAC-SHA-1 in that sense. The design supports SHA-256 and SHA-512 too. SHA-1 is the default because some apps ignore the URI's `algorithm` parameter and use SHA-1 whatever it says: a user scanning a SHA-256 secret into such an app would see codes that never work. A deployment that controls its own app can default to SHA-256.

#### Q4. How long should the secret be, and why show it in Base32?

At least 128 bits (RFC 4226), 160 recommended. Here the secret is as long as the hash output, so 160 bits for SHA-1. Base32 is for people who cannot scan the QR code and type the secret in. It ignores case, and it has no 0, 1, 8 or 9 to confuse with O, I, B and g. Base64 would mix cases and add `+`, `/` and `=`. The secret is shown once and never again: if the user loses it, they set up again.

#### Q5. Why 30-second steps and six digits?

Thirty seconds is RFC 6238's default, and most apps support nothing else. It is long enough to read and type a code, and short enough that a code read over a shoulder dies soon. With the one-step window, a code is accepted for up to 90 seconds. Six digits are a million values: easy to hold in short-term memory and type, while the lockouts keep the odds per account small (Q18). A longer period would make delays matter less, but would keep stolen codes alive longer, and apps would not follow it.

#### Q6. How do you draw a sent code? Why not Math.random, or abs(nextInt()) % 1000000?

`Math.random` and `java.util.Random` are linear congruential generators with 48 bits of state: a few outputs reveal the state and predict every later code. `abs(nextInt()) % 1_000_000` adds two bugs: modulo bias, because 2^31 is not a multiple of 10^6, and a negative result for `Integer.MIN_VALUE`, whose absolute value does not fit an `int`. The design draws with `nextInt(1_000_000)` from a `RandomGenerator`, which rejects out-of-range draws so every code is equally likely. Production passes one shared `SecureRandom` (thread-safe, seeded once); tests pass a seeded `Random` through the same interface, so every run is the same.

### Verification

#### Q7. How do you tolerate clock drift without widening the window for everyone?

The server accepts two windows of one step either side: one around its own step, one around its step shifted by the drift of this user's last success. After each success the drift becomes the matched step minus the server's step, clamped to ±10. Most users have no drift, so both windows coincide and three codes are accepted. A drifting phone gets up to six, around where its codes actually are. An attacker cannot move the window: the drift changes only on a success. The server's own clock must be right too, so servers run NTP and alert on skew.

#### Q8. How do you stop a TOTP code from being used twice, even across servers?

The account remembers the step of the last accepted code, and accepts only later steps. Within one server, the account's monitor makes check-and-update atomic: sixteen threads typing one code get one success (`authenticatorCodeOnceUnderRace`). Across servers, `last_step` is updated with compare-and-set: `UPDATE factors SET last_step = 101 WHERE user_id = ? AND last_step < 101`. Two servers that both accepted step 101 race on that row, and only one sees an updated row; the other answers "already used".

#### Q9. Why is a replayed code not counted as a failure?

Because the person replaying it is usually the owner: a double click, a retried request, or typing the code again after a slow page. Counting those would pause honest users. An attacker replaying a code learns only that a code they already had was valid once. Wrong guesses still count, so the lockout is unaffected.

#### Q10. Why does every unexpired code of a challenge work after a resend?

Texts arrive out of order and late. Someone who taps "resend" and then receives the first text will type the first code. If only the newest code worked, that user would fail, ask again, and may fail again: one of the commonest support complaints about text codes. The cost is up to three live codes, which triples a guess's odds. The limits are set with that in mind: the bound of 5 × 10^-5 per address per day already counts every live code (Q18).

#### Q11. Why compare in constant time when each challenge allows only five tries?

For sent codes, what is compared is an HMAC, so a timing leak would show at most how many leading bytes of a keyed hash matched, which says nothing about the code. For TOTP, a loop that stops at the first match would reveal which step matched: the user's drift, or whether a guess equalled an old code. Constant time is cheap, and it removes a class of bug nobody then has to reason about. So the rule is simple: compute every candidate, compare each with `MessageDigest.isEqual`, and decide only afterwards.

#### Q12. What does the user see when something fails, and why so careful?

| Case | Message |
|---|---|
| Wrong code | "That code is wrong. 4 tries left." |
| Fifth wrong code | "That code is wrong, and that was the last try. Ask for a new code." |
| Expired, or an unknown id | "This code has expired. Ask for a new one." |
| Used | "This code was already used." |
| Malformed | "A code is 6 digits" (no try counted) |
| Resend too soon | "You can ask for another code in 30 s" |
| Address limit | "We've sent several codes to +44 ••••••••23. Try again in 60 min." |
| Address locked | "Too many wrong codes for +44 ••••••••23. Try again in 15 min." |
| Country budget, or no gateway | "We can't send texts to +882 numbers right now. Use email or your authenticator app." |

Each message tells an honest user what happened and what to do next, with waits rounded up so they never come back too soon. None tells an attacker anything new: no "no such account", addresses masked, an unknown challenge reading as an expired one, and a payment mismatch reading as a plain wrong code rather than naming the field that differed.

### Storage

#### Q13. Why can't the TOTP secret be hashed like a password?

To check a code, the server computes `HMAC(secret, step)`, so it needs the secret itself; a hash of the secret cannot compute codes. The secret is encrypted instead: AES-256-GCM, with the owner as associated data and key ids for rotation. The real fix for server-side secrets is asymmetric: with passkeys (WebAuthn) the server stores only a public key, and a leak of it lets nobody sign in (Q32).

#### Q14. Why HMAC with a pepper and not bcrypt for sent codes?

A slow hash protects passwords because the space of likely passwords is large. A six-digit code has a million values. Even bcrypt at a typical cost falls in minutes on one GPU, within the code's own five-minute life, while making every check slow and costly for the service. A pepper solves it differently: without a 256-bit key that lives outside the database, the table is worthless however fast the hash. Someone who has both the pepper and the table has broken into the application servers, where they could read codes as they are sent anyway.

#### Q15. How do you rotate the pepper and the vault key?

The vault key: every sealed secret names its key. Rotate (new secrets use the new key), rewrap everything (open with the old key, seal with the new), then retire the old key; `check()` proves nothing still needs it. The pepper is harder, because hashes cannot be rewrapped without the code. Store a pepper id with each hash. Sent-code hashes die within 15 minutes, so the old pepper can be retired a quarter of an hour after the switch. Recovery codes live for years: either keep old peppers until every user has regenerated, or ask users to regenerate. This module uses one pepper; production adds the pepper id.

#### Q16. Why bind the owner into the encryption?

Without it, someone who can write to the database, through SQL injection or as a rogue administrator, could copy the sealed secret of their own authenticator onto a victim's row, and then pass the victim's second factor with their own phone. With the user and the factor as GCM's associated data, a ciphertext opens only on the row it was sealed for (`sealedSecretsAreBoundToTheirAccount`). Code hashes bind the challenge id and purpose for the same reason.

#### Q17. How do recovery codes work, and why are they the weak point?

Ten codes of 50 random bits each, shown once, stored as peppered HMACs, each usable once. Regenerating needs a current app code. They have their own lockout, so an attacker's guesses at app codes cannot block them. They are the weak point because account recovery is what attackers go after once the second factor is strong: printed codes get photographed, and support teams get talked into resetting factors. Real systems add notifications for every recovery event, waiting periods before recovery takes effect, and identity checks for support-led recovery.

### Abuse

#### Q18. What are the odds that an attacker guesses a code?

For a sent code, a try matches with probability (live codes) / 10^6, so at most 3 × 10^-6. One address gets at most 10 codes a day, and each code faces at most its challenge's 5 tries, so live codes summed over all tries come to at most 50 a day: **at most 5 × 10^-5 per address per day**, whatever the attacker does. A year of continuous attack on one address stays under 2%, which is why sent codes belong after a password, and why 8 digits (0.02% a year) or an app suit high-value actions. For an authenticator app, an attacker who already has the password gets at most 100 guesses before the bar, each matching at most 3 codes in a million (6 while a drift is learned): at most 6 × 10^-4 in all. Without the bar, pauses alone would allow 120 guesses a day, about 12% over a year.

#### Q19. What is SMS pumping, and how do you stop it?

A fraudster gets a service to send texts to premium-rate or partner numbers, and the operator of those numbers shares the fee with them. It looks like real traffic: many different numbers, each asked once or twice, often in countries the service has few users in. Per-address limits do nothing against it. This design caps it with a budget per country calling code per hour, so an attack costs at most the budget while other countries and email keep working (`countryBudget`), plus the per-network limit. Production adds the strongest signal, the conversion rate: real users verify most codes they ask for, pumped numbers verify none. A falling rate for a country or prefix cuts its budget automatically. Add blocklists of premium and unallocated ranges, a CAPTCHA or app attestation before sending, and email or the app as the first choice.

#### Q20. How do you stop the code page from telling an attacker who has an account?

For purposes that need an account, an unknown address gets a decoy challenge: the same response, masked address, limits, wrong-code answers and lockouts, but nothing is sent and nothing can verify (`decoysForUnknownAddresses`). Decoys use the same limits, the country budget included, because limits that ran out only for known numbers would tell them apart. The lookup happens after the limits on both paths, and sending is asynchronous, so timing does not differ. This is worthless if another page leaks the same fact: the password step, the sign-up form ("this number is already registered") and the reset form must all answer alike.

#### Q21. Can an attacker lock a user out?

Partly, and the design bounds it. Someone who knows a phone number can use up its allowance (5 an hour, 10 a day), and can trigger address locks by sending wrong codes to challenges they started, at most 15 minutes, then 30, up to 4 hours. Locks never become permanent, because the number is public. The victim receives the texts, which warns them, and email and the app still work. Production adds device cookies, as OWASP recommends: a browser that signed in successfully gets a signed cookie, and requests carrying it are counted separately, so an attacker cannot lock the owner's known devices out. A CAPTCHA before sending raises the attacker's cost further. The authenticator's permanent bar is different: only someone with the password can reach it, and recovery codes still work.

#### Q22. Why limit IPv6 by /64?

An IPv6 subscriber is usually given at least a /64, often a /56 or /48, and devices pick new addresses inside it all the time (privacy extensions). A limit per IPv6 address would let one subscriber use 2^64 fresh addresses. The /64 is the smallest block a subscriber normally controls, so it plays the part an IPv4 address plays. A subscriber with a /56 still has 256 networks; limiting at /56 or /48 instead is stricter, at the risk of grouping unrelated users where providers hand out smaller blocks. An IPv4-mapped IPv6 address is reduced to its IPv4 address, or it would be a way round the limit (`networks`).

#### Q23. Why reserve and cancel, instead of checking every limit and then counting?

Checking every limit and then counting is not atomic: between the check and the count another request can take the last slot, and both get through. Counting as you go, without giving anything back, uses up a slot whenever a later limit refuses, so an attacker over their network limit could still drain a victim's number. A reservation is atomic in each limiter, and cancelling makes the set all or nothing (`refusalsGiveBackEarlierSlots`), without a global lock over several limiters. The cost is that a slot cancelled a moment later was briefly unavailable to someone else.

#### Q24. Thousands of users share one carrier NAT address. Aren't network limits unfair to them?

They can be, which is why the network limits are generous (20 sends and 50 failures an hour), never become permanent, and are one signal among several. The per-challenge tries and per-address limits, which do not depend on the network, are the main defence. In production, known carrier NAT ranges get higher limits, and requests are also keyed by device signals (a device cookie, app attestation), so a single abusive client behind the NAT can be limited without limiting everyone.

### Sending and delivery

#### Q25. Why not send the text inside the request?

A gateway call takes hundreds of milliseconds and sometimes times out after seconds. Inside the request it would hold a thread, and here also a lock, and its failures would become the user's errors. With a queue, the request stores the hash, queues the message and returns; a worker fails over, retries and records the outcome. The cost is that the response cannot say "delivered", only "sent to +44 ••••••••23", with a resend offered after 30 seconds.

#### Q26. How does the circuit breaker avoid hammering a dead gateway, and how does it notice recovery?

After three failures in a row the breaker opens, and calls are skipped at once: messages go straight to the next gateway instead of each waiting for a timeout. After 30 seconds the breaker lets exactly one trial call through. Success closes it, failure opens it for another 30 seconds. A trial that never reports back is given up after another 30 seconds, so a hung call cannot leave the breaker half-open for ever (`hungTrialIsGivenUp`). And when every gateway for a channel is open, the request is refused before any limit is used (`noGatewayNoText`).

#### Q27. A gateway accepts a text, but it never arrives. What then?

Here, the user asks again after 30 seconds, gets a second code, and the first still works if it turns up late. In production, gateways report delivery by webhook. If no delivery report arrives within a timeout, or the report says undelivered, the system can resend through a different gateway on its own, and delivery rates per gateway and country decide routing. A resend could also prefer a different gateway from the one that failed; this module always tries them in the same order.

#### Q28. What makes a good OTP message?

- The code first, so it shows in the notification preview.
- The app's name and what the code is for: "to sign in", "to reset your password", "to confirm paying 120.00 EUR to Lake Bakery".
- When it expires, and "Never share it with anyone", because many attacks are a phone call asking for the code.
- No links, which phishing texts would imitate.
- The origin-bound line (`@app.example #368391`), so the phone fills the code in only on the real site.
- One SMS segment: 160 characters in the GSM alphabet, or only 70 if any character needs Unicode. The demo's texts fit, at 118 and 142 characters.

#### Q29. Why idempotency keys, and why scope them?

A client that times out does not know whether its request arrived. Retrying without a key sends a second text, uses a second slot of the user's allowance and starts a new challenge that ends the first. With a key, the retry returns the first challenge (`idempotentRetries`). Keys are scoped to the destination, so one client's keys never collide with another's. They are fingerprinted with the purpose and payment details, so a buggy client reusing a key for a different request gets an error rather than someone else's challenge. They expire after 10 minutes, so the table stays small.

### Security beyond OTP

#### Q30. Does OTP stop phishing?

No. A real-time phishing proxy shows the real site's pages, takes the password and the code as the user types them, and replays both within seconds. Replay protection does not help, because the attacker uses the code first. Partial defences: the origin-bound line means the phone fills the code in only on the real domain, so a user who relies on autofill notices it is missing; payment codes name the payee, so the user can see what they approve. The real fix is a phishing-resistant authenticator: a passkey's signature covers the site's origin, so a proxy on another domain gets nothing it can use (Q32).

#### Q31. Is SMS OTP still acceptable? What about SIM swap?

It is far better than a password alone, and NIST SP 800-63B allows it as a "restricted" authenticator: services must assess the risk and offer an alternative. The risks: SIM swap (an attacker talks a carrier into moving the number to their SIM), number porting, interception through the SS7 signalling network, malware that reads texts, and recycled numbers that reach the next owner. Mitigations: check the carrier's SIM-swap signal before trusting a text (many carriers offer one), notify by email when a number changes, never let a text code alone recover a valuable account, and steer users to an app or passkey.

#### Q32. How do push approvals and passkeys compare?

Push approvals ("Is this you signing in?") are easier than typing a code, but suffer from MFA fatigue: an attacker with the password sends prompts until the user taps yes. Number matching (typing a number shown on the sign-in screen) and showing the location fix most of that. Passkeys (WebAuthn) are a key pair per site: the private key never leaves the device, the server stores only the public key, and each signature covers the site's origin. That makes them phishing-resistant, and a database leak reveals nothing usable. OTP stays as the fallback for devices and users passkeys do not reach yet.

#### Q33. What about voice calls as a fallback?

Voice reaches landlines and people who cannot read texts. It is also the costliest channel and the favourite of toll fraud, so it needs a tighter budget than SMS. Speak the digits slowly, twice. Never leave a code on voicemail: attackers trigger calls that go to voicemail, then break into it through a weak voicemail PIN.

### Scale and testing

#### Q34. How would you build this on Redis?

A challenge is a hash with a 15-minute TTL: the address, purpose, payment hash, code hashes with expiries, tries and status. Verifying is one Lua script, so the read, compare and update are atomic across application servers. In outline:

```
status = HGET challenge status            -- missing key: "expired"
if status ~= "pending" then return status end
for each live code hash: matched = matched or (hash == candidate)
if matched then HSET challenge status "verified" return "verified" end
tries = HINCRBY challenge tries 1
if tries >= 5 then HSET challenge status "failed" end
return "wrong", 5 - tries
```

The candidate hash is computed in the application, where the pepper is. Limiter logs are sorted sets of timestamps, pruned and counted in one script; lockouts are hashes with TTLs; idempotency keys use `SET NX EX`. Redis Cluster shards by key, and a hash tag such as `{challenge-id}` keeps one challenge's keys together.

#### Q35. How does it work across several regions?

Sent codes are short-lived, so a challenge can stay in the region that created it: its id carries the region, and a verify is routed there. Limits per address live with the challenge's region; a global budget, such as the per-country SMS budget, is a global counter or regional shares reconciled every few seconds, accepting a small overshoot. TOTP needs the sealed secret and `last_step`, which travel with the user record. The compare-and-set on `last_step` needs one writing region per user, or a store with conditional writes across regions.

#### Q36. What would you monitor?

- **Conversion rate**, codes verified ÷ codes sent, per country, prefix, network and purpose: the first sign of SMS pumping or a broken gateway.
- **Delivery** latency and failures per gateway and country, breaker states, and spend per country.
- **Outcomes**: wrong codes, lockouts, bars, decoys and network refusals, with alerts on spikes, which mean an attack.
- **Users**: setup completion, recovery code use and support resets, which show where honest users struggle.
- Logs and metrics never contain codes, secrets or unmasked addresses.

#### Q37. How do you test time, randomness and races deterministically?

Everything that varies is injected. The clock is a test clock the test moves, so expiry, cool-offs and lockouts are exact. Randomness is a seeded `Random` passed as a `RandomGenerator`, so codes, secrets and ids are the same on every run. The executor is a manual one, so a test sees a message queued before it is delivered. Gateways are recording fakes that can be made to fail. The algorithms are checked against every RFC test vector. Races start sixteen threads together from a latch and check exact counts. The 25 tests of whole flows end with `check()`, which recomputes every invariant. Each guard in the code was removed once to confirm a test fails without it.

## 28. Complexity

| Operation | Time |
|---|---|
| One HOTP or TOTP code | One HMAC: O(1) |
| Send or resend | O(1) hashes, plus pruning each limiter log, O(L) for a limit of L |
| Verify a sent code | One HMAC and k constant-time comparisons, for k ≤ 3 live codes |
| Verify an app code | One AES-GCM decryption and up to 2(2w + 1) = 6 HMACs for a window of w = 1 |
| Use a recovery code | One HMAC and r ≤ 10 comparisons |
| Verify a token code | Up to 10 HMACs; resynchronising, up to 2 × 100 |
| Rewrap secrets | One decryption and one encryption per secret |
| Sweep | O(challenges + keys + limiter keys + lockout keys + setups) |
| Memory | O(live challenges × 3 codes + active limiter keys × L + lockout keys + accounts × (2 secrets + 10 recovery hashes)) |

## 29. Interview Plan (60-90 min)

| Minutes | Focus |
|---|---|
| 0-8 | Clarify: channels, purposes, code length and life, tries, resends, limits, second factors, payments, scale. |
| 8-15 | Entities and APIs: challenges, codes, accounts; send, resend and verify; set up, confirm and verify an app. |
| 15-28 | Codes: HOTP and TOTP, truncation and bias, drawing sent codes uniformly, peppered hashes, binding the purpose and the payment. |
| 28-40 | Verification: tries, resends, replacing older challenges, the window and drift, replay, constant time, lockouts and the bar. |
| 40-55 | Abuse: send limits, all-or-nothing reservations, address locks, SMS pumping, decoys against enumeration, IPv6, the odds. |
| 55-65 | Delivery: the queue, failover, circuit breakers, message wording, WebOTP, idempotency keys. |
| 65-75 | Secrets at rest and recovery: AES-GCM with associated data, key rotation, recovery codes, hardware tokens. |
| 75-90 | Scale and beyond: Redis scripts, compare-and-set on `last_step`, a KMS, regions, monitoring; phishing, SIM swap, passkeys. |

## 30. Project Structure and How to Run

```
otp-generation-and-verification-system/
├── src/main/java/com/lld/otp/
│   ├── OtpDemo.java, OtpSystem.java, Verification.java, Waits.java, OtpException.java
│   ├── crypto/    Hotp, Totp, HmacAlgorithm, Base32, CodeFormat, CodeHasher, SecretVault, Sealed
│   ├── code/      CodeService, CodeSettings, SendRequest, ChallengeView, Destination, CallingCodes, Networks,
│   │              Purpose, Directory, Templates
│   ├── auth/      AuthenticatorService, AuthenticatorSettings, Enrollment
│   ├── delivery/  Courier, CircuitBreaker, Provider, Message, Receipt, Channel, DeliveryStatus, DeliveryException
│   └── limit/     SlidingWindowLimiter, Lockout
└── src/test/java/com/lld/otp/
    ├── support/                MutableClock, ManualExecutor, RecordingProvider, TestSystem
    ├── crypto/HotpTest.java    (RFC 4226 vectors, truncation, leading zeros, lengths)
    ├── crypto/TotpTest.java    (RFC 6238 vectors for SHA-1, SHA-256 and SHA-512, 64-bit time)
    ├── crypto/Base32Test.java  (RFC 4648 vectors, forgiving decoding, look-alikes, round trips)
    ├── crypto/VaultTest.java   (associated data, nonces, tampering, rotation, keyed hashes)
    ├── FormatTest.java         (typed codes, malformed codes, waits)
    ├── code/DestinationTest.java (phone numbers, emails, calling codes, networks)
    ├── code/SendTest.java      (wording, payments, idempotency keys, malformed requests)
    ├── code/VerifyTest.java    (single use, tries, expiry, binding, resends, replaced and capped challenges)
    ├── code/AbuseTest.java     (address, network and country limits, refunds, locks, decoys)
    ├── delivery/CourierTest.java (failover, circuit breakers, hung trials, queued delivery)
    ├── auth/AuthenticatorTest.java (setup, window, replay, drift, pauses, the bar, recovery codes, disabling)
    ├── auth/HotpTokenTest.java (look-ahead, resynchronisation, seeds)
    ├── limit/LimiterTest.java  (sliding windows, reservations, sweeps, lockouts, the hard limit)
    ├── ConcurrencyTest.java    (one success per code, five tries, five sends, one app code)
    └── LifecycleTest.java      (sweeps, key rotation, the invariant check)
```

```bash
mvn -pl otp-generation-and-verification-system test
mvn -q -pl otp-generation-and-verification-system compile exec:java
```

An excerpt of the demo's output:

```
== 3. Checking codes: a window of one step, replay refused, drift learned, lockout doubling ==
ana types 005539: Code accepted.
Someone replays it: This code was already used. Wait for the next one.
ana's phone is 30 s slow (previous step's code): Code accepted.
Later it is 60 s slow: Code accepted.
Then 90 s slow, outside a plain one-step window: Code accepted. (the window followed the learned drift)
ben's phone, 90 s slow with no history: That code is wrong. 4 tries left.
ben's fifth wrong code in a row: That code is wrong. Too many wrong codes: try again in 1 min.
The right code during the pause is not even checked: Too many wrong codes. Try again in 1 min.

== 6. A code by text: stored only as a peppered hash, bound to its challenge and purpose ==
ana asks to sign in by text: sent to +44 ••••••••23, code expires 09:17:30, resend from 09:13:00, 1 code sent
Delivered by sms-primary:
  | 368391 is your Example App code to sign in. It expires in 5 minutes. Never share it with anyone.
  |
  | @app.example #368391
Typed "12a456": A code is 6 digits (refused before a try is counted)
Typed 368392: That code is wrong. 4 tries left.
Typed "368 391": Code accepted.
Typed again: This code was already used.

== 8. Confirming a payment: the code is bound to the amount and payee it names ==
  | 663299 is your Example App code to confirm paying 120.00 EUR to Lake Bakery. Only use it if you are making this payment.
  |
  | @app.example #663299
Malware swaps in 1200.00 EUR to account 9911: That code is wrong. 4 tries left.
The payment ana saw: Code accepted.

== 9. No account, no clue: an unknown address gets a decoy that looks the same and sends nothing ==
Reset for ana@mail.example: sent to a••@mail.example, code expires 09:19:00, resend from 09:14:30, 1 code sent
Reset for nobody@mail.example: sent to n•••••@mail.example, code expires 09:19:00, resend from 09:14:30, 1 code sent
Emails actually sent: 1, to ana@mail.example

== 10. Abuse limits: per number, per network, per country, and a lock after ten wrong codes ==
A sixth code to +1 202 555 0101 within the hour: We've sent several codes to +1 ••••••••01. Try again in 60 min.
Written as 001 (202) 555-0101 it is the same number: We've sent several codes to +1 ••••••••01. Try again in 60 min.
A 21st request from 2001:db8:1:1::ff, same /64 as the other 20: Too many code requests from this network. Try again in 60 min.
SMS pumping: the 11th text to +882 numbers this hour: We can't send texts to +882 numbers right now. Use email or your authenticator app.
Tenth wrong code in a row for +1 202 555 0143: That code is wrong, and that was the last try. Ask for a new code.
Asking for another: Too many wrong codes for +1 ••••••••43. Try again in 15 min.

== 11. Delivery: failover to the next gateway, and a circuit breaker that stops calling a dead one ==
sms-primary is down: SENT by sms-backup after sms-primary: gateway timeout
After three failures sms-primary's circuit is OPEN
The next text: SENT by sms-backup after sms-primary: skipped while its circuit is open
30 s later one trial text: SENT by sms-primary; the circuit is CLOSED
Both gateways down, both circuits open: We can't send texts right now. Use email or your authenticator app.

== 12. Secrets at rest: AES-GCM bound to the account, key rotation without downtime ==
Rotated to k2, resealed 3 secrets, retired k1. ana's next code: Code accepted.
ana's sealed secret copied onto ben's account: The sealed secret was changed, or belongs to another account
```
