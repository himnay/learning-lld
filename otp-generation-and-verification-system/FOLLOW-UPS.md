# <span style="color:hsl(339,80%,58%)">OTP Generation and Verification System: follow-up questions</span>

What an interviewer tends to ask after the explanation in [README.md](README.md). The last column of the first tables names the test that shows the answer.

---

<a id="table-of-contents"></a>
## <a name="h-00-table-of-contents"><img src="images/icons/heading/FOLLOW-UPS/00-table-of-contents.svg" height="36" align="middle" alt="Table of contents"></a>

1. [Edge cases](#1-edge-cases)
2. [Design choices and their price](#2-design-choices-and-their-price)
3. [How a code is computed](#3-how-a-code-is-computed)
4. [Questions and answers](#4-questions-and-answers)

---

<a id="1-edge-cases"></a>
## 1. <a name="h-01-edge-cases"><img src="images/icons/heading/FOLLOW-UPS/01-edge-cases.svg" height="36" align="middle" alt="Edge cases"></a>

**Codes that are sent**

<img src="images/tables/FOLLOW-UPS/edge-cases.webp" width="860" alt="Table: Edge cases (the user types &quot;12a456&quot; or five digits?, a sign-in code is used for a password reset?, malware changes the amount or the payee?, the texts arrive in the wrong order?, the user types a code that has …)">

<details><summary>Table as text (to search, copy and use the links)</summary>

<!-- title: Edge cases -->
| What if... | Then | Test |
|---|---|---|
| the user types "12a456" or five digits? | Refused, but not counted: a typo is not a guess | `malformedInputIsNotATry` |
| a sign-in code is used for a password reset? | It is a wrong code there | `codesAreBoundToTheirPurpose` |
| malware changes the amount or the payee? | A wrong code, without saying what differs | `paymentCodesAreBoundToThePayment` |
| the texts arrive in the wrong order? | Both codes work until they expire. Wrong tries still add up | `resendKeepsEarlierCodesWorking` |
| the user types a code that has just expired? | "Ask for a new one", and the same challenge can send it | `anExpiredCodeCanStillBeResent` |
| the user keeps asking for new codes? | Every code ends with its challenge, 15 minutes after the start | `challengeLifetimeCapsCodes` |
| the user starts again in a second tab? | The new challenge replaces the old one for that purpose | `newChallengeSupersedesTheOld` |
| the app sends the same request twice after a timeout? | The same key returns the same challenge, without a second text | `idempotentRetries` |

</details>

**Attacks**

<img src="images/tables/FOLLOW-UPS/what-if-then-test.webp" width="700" alt="Table: What if..., Then, Test (someone writes the number in another way to get more texts?, an attacker's requests are refused by the network limit?, an attacker has millions of IPv6 addresses?, fraudsters pump texts …)">

<details><summary>Table as text (to search, copy and use the links)</summary>

| What if... | Then | Test |
|---|---|---|
| someone writes the number in another way to get more texts? | Numbers are normalised first, so it is the same number | `perNumberLimits` |
| an attacker's requests are refused by the network limit? | The victim's allowance is untouched | `refusalsGiveBackEarlierSlots` |
| an attacker has millions of IPv6 addresses? | A whole /64 block counts as one network | `perNetworkLimit` |
| fraudsters pump texts to one country? | That country stops at its budget. Others, and email, still work | `countryBudget` |
| someone guesses across many challenges? | After ten wrong codes in a row the address is locked | `numberLockEscalates` |
| someone guesses challenge ids? | An unknown id reads like an expired one and counts as a wrong try of that network | `networkFailureLimit` |
| someone looks for customers with the reset page? | Unknown addresses get a decoy | `decoysForUnknownAddresses` |

</details>

**Delivery**

<img src="images/tables/FOLLOW-UPS/what-if-then-test-2.webp" width="700" alt="Table: What if..., Then, Test (the first gateway fails?, a gateway stays down?, every gateway for texts is down?)">

<details><summary>Table as text (to search, copy and use the links)</summary>

| What if... | Then | Test |
|---|---|---|
| the first gateway fails? | The next one sends the text | `failsOverToTheNextGateway` |
| a gateway stays down? | After three failures it is skipped. After 30 seconds one text tries it again | `circuitOpensAfterThreeFailures`, `halfOpenTrial` |
| every gateway for texts is down? | Refused at once, before any limit is used, with a hint to use email | `noGatewayNoText` |

</details>

**Authenticator apps**

<img src="images/tables/FOLLOW-UPS/what-if-then-test-3.webp" width="700" alt="Table: What if..., Then, Test (the phone's clock is wrong?, someone reads the code over the user's shoulder?, an attacker with the password guesses codes?, a database admin copies their own secret into a victim's …)">

<details><summary>Table as text (to search, copy and use the links)</summary>

| What if... | Then | Test |
|---|---|---|
| the phone's clock is wrong? | One step either side is accepted. A clock that drifts slowly is followed, up to 11 steps | `windowOfOneStep`, `driftIsLearned` |
| someone reads the code over the user's shoulder? | Once the user has used it, it is refused | `replayIsRefused` |
| an attacker with the password guesses codes? | The app pauses, but the owner's recovery codes still work and end the pause | `recoveryCodesWorkDuringAPause` |
| a database admin copies their own secret into a victim's row? | It doesn't decrypt there | `sealedSecretsAreBoundToTheirAccount` |
| the encryption key must be changed? | Add the new key, encrypt every secret again, then remove the old key | `rotationKeepsEveryFactorWorking` |

</details>

**What the model leaves out:** `verify` says that a code is right, not whose it is. The application must keep the challenge id in its own session, next to the account that is signing in. If it takes the id from the browser together with a user name, an attacker can prove their own phone and sign in as someone else.

<a id="2-design-choices-and-their-price"></a>
## 2. <a name="h-02-design-choices-and-their-price"><img src="images/icons/heading/FOLLOW-UPS/02-design-choices-and-their-price.svg" height="36" align="middle" alt="Design choices and their price"></a>

<img src="images/tables/FOLLOW-UPS/design-choices-and-their-price.webp" width="860" alt="Table: Design choices and their price (Six digits, Earlier codes keep working, Tries per challenge, Exact list of times per key, Locks on addresses end by themselves, The limits per network and the address lock are …)">

<details><summary>Table as text (to search, copy and use the links)</summary>

<!-- title: Design choices and their price -->
| Choice | Instead of | Why | The price |
|---|---|---|---|
| Six digits | eight | Easy to read and type. The limits keep the odds small | For large payments, eight digits are a hundred times harder to guess |
| Earlier codes keep working | only the newest | Late texts don't fail an honest user | Up to three live codes, so a guess is up to three times as likely to hit |
| Tries per challenge | tries per code | Asking again doesn't buy more guesses | After five mistakes the user must start again |
| Exact list of times per key | a counter per clock hour | A counter allows five at 9:59 and five more at 10:00 | One stored time per event; fine for small limits |
| Locks on addresses end by themselves | a permanent lock | Phone numbers are public. A permanent lock would let anyone lock anyone out | Patient guessing goes on, at 50 chances in a million a day |
| The limits per network and the address lock are checked before the try and counted after it | one lock for everything | Checks of different challenges don't wait for each other | Requests in the same instant can overshoot these two limits by a few. The five tries per challenge are exact |
| SHA-1 inside the authenticator's HMAC | SHA-256 | Every app supports it, and SHA-1's known weakness (collisions) doesn't affect HMAC | None in practice. `HmacAlgorithm` also has SHA-256 and SHA-512 |

</details>

<a id="3-how-a-code-is-computed"></a>
## 3. <a name="h-03-how-a-code-is-computed"><img src="images/icons/heading/FOLLOW-UPS/03-how-a-code-is-computed.svg" height="36" align="middle" alt="How a code is computed"></a>

If the interviewer asks for the formula: HOTP (RFC 4226) turns a secret and a counter into a code. TOTP is the same with "number of 30-second steps since 1970" as the counter.

1. Compute `HMAC-SHA-1(secret, counter)`, with the counter as 8 bytes. The result has 20 bytes.
2. Take the last 4 bits as an offset from 0 to 15.
3. Read 4 bytes from there and clear the top bit, so the number is never negative.
4. Take the remainder of the division by 1,000,000 and pad with zeros.

The RFC's first example: the secret `12345678901234567890` and counter 0 give an HMAC of `cc93cf18...b0`. The last 4 bits are 0, so the bytes are `cc93cf18`. With the top bit cleared that is 1,284,755,224, and the code is **755224**. `HotpTest` and `TotpTest` check all examples of both RFCs.

A **hardware token** has no clock and counts button presses instead. The server accepts the next 10 counter values, because people press the button without using the code. If the token is further ahead, two codes in a row bring the server back in step (`resyncWithTwoCodes`).

<a id="4-questions-and-answers"></a>
## 4. <a name="h-04-questions-and-answers"><img src="images/icons/heading/FOLLOW-UPS/04-questions-and-answers.svg" height="36" align="middle" alt="Questions and answers"></a>

**Which design patterns are in here?**

- **Strategy:** `Provider` for the gateways, and `HmacAlgorithm`. The clock, the random generator and the executor are passed in too, so tests control time and chance.
- **Circuit breaker:** `CircuitBreaker` around each gateway, with three states: closed, open, and half-open for one trial.
- **Chain of responsibility:** `Courier` offers a message to one gateway after the other until one takes it.
- **Facade:** `OtpSystem` builds the parts and hands out the two services.

**Why not `abs(nextInt()) % 1_000_000`?**
Some codes would come up slightly more often than others, and `abs` of the smallest `int` is still negative. `nextInt(bound)` has neither problem.

**Why compare in constant time?**
A comparison that stops at the first difference takes longer the more digits are right. `MessageDigest.isEqual` always takes the same time. For apps, all accepted steps are computed before anything is decided, so the time doesn't show which one matched.

**Why isn't a repeated app code counted as a wrong one?**
It is usually the owner, who clicked twice. It is refused, but it doesn't bring them closer to a pause.

**Can an attacker lock a user out?**
For a while. They can use up a number's ten codes a day, or lock it for up to four hours. The victim sees the texts, and email and the app keep working. Real systems also remember browsers that signed in before and count those separately.

**Thousands of phones share one network address. Is a network limit fair?**
Not quite, which is why it is generous and always ends within an hour. The limits per challenge and per address carry the real protection.

**How do recovery codes work?**
Ten random codes of ten characters, shown once, stored as keyed hashes, each usable once (`recoveryCodes`). They have their own count of wrong tries. They are the weak point of every second factor: people photograph them, and support staff can be talked into a reset. So tell the user by email whenever one is used.

**How would you change the pepper?**
Store a key id with each hash. Sent codes die within 15 minutes, so their old pepper can go soon. Recovery codes live for years: keep the old pepper until the user has made new ones.

**What makes a good text message?**
The code first, then the app's name, the purpose, the expiry and "never share it". No links. The last line, `@app.example #368391`, lets the phone fill in the code, but only on the real site.

**The gateway accepts a text, but it never arrives. What then?**
Here the user asks again after 30 seconds. In production the gateways report each delivery. If no report comes, the next text goes through another gateway.

**Is a code by text still good enough?**
It is far better than a password alone. But a criminal can talk the phone company into moving the number to their own SIM card. NIST therefore calls text codes "restricted": allowed, if there is an alternative. Offer an app or a passkey, and never let a text alone recover a valuable account.

**What are the alternatives to a code?**
- **A push message**, "Is this you?", is easier. But an attacker who has the password can send one after the other until the user taps yes. Typing a number shown on the sign-in page prevents most of that.
- **A passkey** is a pair of keys for one site. The private key stays on the device, and the signature is valid only for the real site. So neither a fake site nor a stolen database helps the attacker.
