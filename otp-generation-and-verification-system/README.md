# <span style="color:hsl(201,80%,58%)">OTP Generation and Verification System</span>

Design a service for one-time passwords: short codes by text or email that confirm a sign-in, a password reset or a payment, and codes from an authenticator app as a second factor.

**The design in one breath:** every request for a code opens a *challenge*. It belongs to one address and one purpose, lives 15 minutes and allows five wrong tries, however often the code is sent again. The code is random and never stored, only a keyed hash of it. All tries at one challenge go through its lock, so a code works once. A code from an authenticator app isn't sent at all: phone and server compute it from a shared secret and the time.

This page is the explanation you can give aloud. The questions that usually come next are in [FOLLOW-UPS.md](FOLLOW-UPS.md).

---

<a id="table-of-contents"></a>
## <a name="h-00-table-of-contents"><img src="images/icons/heading/README/00-table-of-contents.svg" height="36" align="middle" alt="Table of contents"></a>

1. [Requirements](#1-requirements)
2. [The main objects](#2-the-main-objects)
3. [The decisions that matter](#3-the-decisions-that-matter)
4. [How a code flows](#4-how-a-code-flows)
5. [When two requests arrive at once](#5-when-two-requests-arrive-at-once)
6. [What changes at scale](#6-what-changes-at-scale)
7. [Run it](#7-run-it)

---

<a id="1-requirements"></a>
## 1. <a name="h-01-requirements"><img src="images/icons/heading/README/01-requirements.svg" height="36" align="middle" alt="Requirements"></a>

A six-digit code has only a million values. Anyone who may try them all gets in, so most of the design is about limits. The system must guarantee:

- a code can't be predicted, works once, and works only for what it was sent for;
- the number of guesses is limited, per code and per address;
- someone who steals the database learns no code;
- nobody can use the service to flood a phone with texts, run up the bill, or find out who has an account.

A user can ask for a code by text or email, ask again if it doesn't arrive, and type it in. A user can also set up an authenticator app, with recovery codes for the day the phone is lost.

Assumptions to agree on first:

- Six digits. Each code lives 5 minutes, its challenge 15 minutes.
- Five wrong tries per challenge. Up to three codes per challenge: the second after 30 seconds, the third after 60 more.
- At most 5 codes per address and hour, and 10 per day.
- Accounts, passwords and the session after the check belong to other services.

<a id="2-the-main-objects"></a>
## 2. <a name="h-02-the-main-objects"><img src="images/icons/heading/README/02-the-main-objects.svg" height="36" align="middle" alt="The main objects"></a>

```mermaid
classDiagram
    class CodeService {
        +send(request) ChallengeView
        +resend(challengeId, clientIp) ChallengeView
        +verify(challengeId, purpose, context, code, clientIp) Verification
    }
    class Challenge {
        id
        to
        purpose
        context
        codes : hash and expiry each
        attempts
        status
    }
    class AuthenticatorService {
        +begin(user, label) Enrollment
        +confirm(user, code) List~String~
        +verify(user, code) Verification
        +useRecoveryCode(user, typed) Verification
    }
    class SlidingWindowLimiter {
        +reserve(key) Reservation
    }
    class Lockout {
        +fail(key) int
        +succeed(key)
    }
    class Courier {
        +dispatch(message)
    }
    class Provider {
        <<interface>>
        +deliver(to, text)
    }
    class CodeHasher {
        +hash(parts) byte[]
    }
    class SecretVault {
        +seal(secret, context) Sealed
        +open(sealed, context) byte[]
    }
    CodeService *-- Challenge
    CodeService --> SlidingWindowLimiter : sends allowed
    CodeService --> Lockout : wrong codes in a row
    CodeService --> CodeHasher
    CodeService --> Courier
    Courier --> Provider : in order of preference
    AuthenticatorService --> Lockout
    AuthenticatorService --> CodeHasher
    AuthenticatorService --> SecretVault
```

- `CodeService` handles codes that are sent. A `Challenge` is one request for a code. Its id is 128 random bits, so nobody can guess someone else's.
- `AuthenticatorService` handles codes that are computed on a device. It keeps each user's secret encrypted in the `SecretVault`.
- `SlidingWindowLimiter` answers "how many in the last hour?". `Lockout` answers "how many wrong ones in a row?".
- `Courier` hands messages to a gateway (`Provider`) in the background and tries the next one if the first fails.

<a id="3-the-decisions-that-matter"></a>
## 3. <a name="h-03-the-decisions-that-matter"><img src="images/icons/heading/README/03-the-decisions-that-matter.svg" height="36" align="middle" alt="The decisions that matter"></a>

### Never store the code, and don't trust a plain hash

A code is drawn with `nextInt(1_000_000)` from a `SecureRandom`. Java's ordinary `Random` won't do, because a few of its outputs reveal all the later ones.

Storing `SHA-256(code)` doesn't help. A thief hashes all million codes in a moment and compares. A slow hash such as bcrypt only makes that take minutes. So the service stores an HMAC, a hash that needs a key. The key, called the *pepper*, lives outside the database. Without it the stolen table says nothing.

### A code belongs to one action

The hash covers more than the code: the challenge id, the purpose and, for a payment, the amount and the payee. When the user types the code, `verify` computes the hash again from what is *about to happen*. So these are simply wrong codes:

- a sign-in code typed into a password reset;
- a code sent for "120.00 EUR to Lake Bakery" when malware has changed the payment to 1,200.00 EUR.

The caller has to say the purpose. If the service just took it from the challenge, it would answer "correct" without anyone asking "correct for what?".

### Limits in layers

Each limit stops something the others miss:

| Limit | Default | What it stops |
|---|---|---|
| Wrong tries per challenge | 5, and a resend doesn't reset them | Guessing one code |
| Codes per address | 5 an hour, 10 a day | Flooding a phone, and guessing across many challenges |
| Wrong codes in a row per address | 10, then a lock of 15 minutes that doubles up to 4 hours | Patient guessing |
| Requests per network | 20 codes and 50 wrong tries an hour | One attacker trying many addresses |
| Texts per country code | 1,000 an hour | *SMS pumping*: fraudsters who make the service text expensive numbers and get a share of the fee |

Together they cap the odds. Ten codes a day with five tries each is at most 50 chances in a million per address and day.

A send must pass every limit or use up none. So each limiter hands out a *reservation*. If a later limit refuses, the earlier ones are cancelled. Otherwise an attacker whose own network is blocked could still use up a victim's five codes.

### Unknown addresses look like known ones

"No account uses this number" tells an attacker who is a customer. So a sign-in or reset for an unknown address gets a *decoy*: the same answer, the same limits, the same "wrong code, 4 tries left". But nothing is sent, and no code can ever match.

### An authenticator app shares a secret and a clock

At setup the server creates a random secret, and the phone scans it as a QR code. From then on both compute `HMAC(secret, time / 30 s)` and shorten it to six digits. This is the TOTP standard, RFC 6238.

- **Clocks differ.** The server also accepts the step before and the step after. If a phone runs a little slower every week, the server remembers its last offset and follows it.
- **A code works once.** The server remembers the last step it accepted and refuses that one and all earlier ones.
- **The secret can't be hashed**, because the server must compute with it. It is encrypted, and tied to the user, so copying it to another account's row doesn't work.
- **Guessing is slowed down.** After five wrong codes the account pauses for a minute, then for two, four, up to an hour. After 100 in a row only a recovery code helps.

<a id="4-how-a-code-flows"></a>
## 4. <a name="h-04-how-a-code-flows"><img src="images/icons/heading/README/04-how-a-code-flows.svg" height="36" align="middle" alt="How a code flows"></a>

```mermaid
sequenceDiagram
    actor U as User
    participant S as CodeService
    participant L as SlidingWindowLimiter
    participant C as Courier
    participant P as Provider
    U->>S: send(SMS, +44 7700 900123, LOGIN)
    S->>L: reserve a slot per address, network, country
    L-->>S: granted
    Note over S: draw the code, keep only its hash
    S->>C: dispatch(message)
    S-->>U: challenge id, "sent to +44 ••••••••23"
    C->>P: deliver(text)
    P-->>U: 368391
    U->>S: verify(challenge id, LOGIN, 368392)
    S-->>U: WRONG_CODE, 4 tries left
    U->>S: verify(challenge id, LOGIN, 368391)
    Note over S: hash again, compare, mark as used
    S-->>U: VERIFIED
```

The message goes out after all locks are released and on another thread, so a slow gateway never makes a user wait. If a gateway fails three times in a row, the `CircuitBreaker` skips it for 30 seconds and the next one takes over.

A challenge can only move forward. Resends and the first four wrong codes leave it `PENDING`:

```mermaid
stateDiagram-v2
    [*] --> PENDING : send
    PENDING --> VERIFIED : right code
    PENDING --> FAILED : fifth wrong code
    PENDING --> EXPIRED : 15 min over, or replaced
```

After a resend the first code still works until its five minutes are over. Texts overtake each other, and people type whichever arrives first.

<a id="5-when-two-requests-arrive-at-once"></a>
## 5. <a name="h-05-when-two-requests-arrive-at-once"><img src="images/icons/heading/README/05-when-two-requests-arrive-at-once.svg" height="36" align="middle" alt="When two requests arrive at once"></a>

- **The same right code, twice.** Checking the code and marking it used happen under the challenge's lock. Of sixteen threads, one gets `VERIFIED` and fifteen get `USED`.
- **Many guesses at the same moment.** Counting happens under the same lock, so sixteen parallel guesses still get five tries.
- **Many sends to one address.** They queue on a lock chosen by the address (one of 64), so exactly five texts go out, not six.
- **The same app code, twice.** The account's lock covers the check and the update of the last step.

`ConcurrencyTest` runs all four with threads that start together.

<a id="6-what-changes-at-scale"></a>
## 6. <a name="h-06-what-changes-at-scale"><img src="images/icons/heading/README/06-what-changes-at-scale.svg" height="36" align="middle" alt="What changes at scale"></a>

- **Several servers.** Challenges and limits move to Redis. One Lua script does the check and the count, so it stays a single step. Redis also forgets old entries by itself, which replaces `sweep()`.
- **Authenticator accounts** live in the user database. "Works once" becomes `UPDATE ... SET last_step = ? WHERE user_id = ? AND last_step < ?`. Only one server sees a changed row.
- **Keys.** The pepper and the encryption key come from a key management service.
- **Sending.** A real queue sits between the service and the gateways, and delivery reports come back by webhook.
- **Fraud.** Watch how many of the sent codes are ever typed in, per country. Real users type most of them, pumped numbers none.
- **Phishing.** No one-time code stops a fake site that passes the code on within seconds. Only passkeys do.

<a id="7-run-it"></a>
## 7. <a name="h-07-run-it"><img src="images/icons/heading/README/07-run-it.svg" height="36" align="middle" alt="Run it"></a>

From the repository root:

```bash
mvn -pl otp-generation-and-verification-system verify                     # build and test
mvn -q -pl otp-generation-and-verification-system compile exec:java       # demo: every flow, with the texts it sends
```

Start reading at `CodeService.send()` and `verify()`, then `AuthenticatorService.verifyLocked()`. In an interview, write the challenge with its hash, tries and status first. Then add the limits. The authenticator app is a second topic; take it only if there is time.
