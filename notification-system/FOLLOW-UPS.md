# <span style="color:hsl(339,80%,58%)">Notification System: follow-up questions</span>

What an interviewer tends to ask after the explanation in [README.md](README.md). The last column of the first tables names the test that shows the answer.

---

<a id="table-of-contents"></a>
## <a name="h-00-table-of-contents"><img src="images/icons/heading/FOLLOW-UPS/00-table-of-contents.svg" height="36" align="middle" alt="Table of contents"></a>

1. [Edge cases](#1-edge-cases)
2. [Design choices and their price](#2-design-choices-and-their-price)
3. [Questions and answers](#3-questions-and-answers)

---

<a id="1-edge-cases"></a>
## 1. <a name="h-01-edge-cases"><img src="images/icons/heading/FOLLOW-UPS/01-edge-cases.svg" height="36" align="middle" alt="Edge cases"></a>

**Taking a request**

<img src="images/tables/FOLLOW-UPS/edge-cases.webp" width="860" alt="Table: Edge cases (the caller repeats the request after a timeout?, a user is on the list twice?, one of many users doesn't exist or has no email?, a variable is missing in the template?, there is no text in the …)">

<details><summary>Table as text (to search, copy and use the links)</summary>

<!-- title: Edge cases -->
| What if... | Then | Test |
|---|---|---|
| the caller repeats the request after a timeout? | They get the same notification. The same key with other content is refused | `retriedRequestIsSentOnlyOnce`, `concurrentRetriesOfOneRequestCreateOneNotification` |
| a user is on the list twice? | One message | `aRecipientListedTwiceGetsOneMessage` |
| one of many users doesn't exist or has no email? | That one is skipped, the others get theirs | `bulkSendSuppressesUnknownUsersAndMissingAddressesButSendsTheRest` |
| a variable is missing in the template? | The request is refused, and the key can be used again | `badTemplatesAreRejectedUpFrontAndTheKeyStaysUsable` |
| there is no text in the user's language? | Canadian French falls back to French, then to English | `templatesFallBackByLocaleEscapeEmailAndRequireEveryVariable` |

</details>

**The user's wishes**

<img src="images/tables/FOLLOW-UPS/what-if-then-test.webp" width="860" alt="Table: What if..., Then, Test (a user switches off SMS?, they unsubscribe after a campaign was planned?, they sign out of a phone, or an address bounces, while a message waits?, it is night where the user lives?, …)">

<details><summary>Table as text (to search, copy and use the links)</summary>

| What if... | Then | Test |
|---|---|---|
| a user switches off SMS? | No SMS, except for security | `preferencesAreRespectedButSecurityMessagesCannotBeTurnedOff` |
| they unsubscribe after a campaign was planned? | They don't get it | `optingOutAfterACampaignWasScheduledIsHonoured` |
| they sign out of a phone, or an address bounces, while a message waits? | Nothing is sent there | `addressesAreCheckedAgainBeforeSending` |
| it is night where the user lives? | SMS and push wait until morning. Email doesn't buzz, so it goes out | `quietHoursHoldInterruptiveMessagesUntilMorningButNotCodes` |
| they have reached the limit? | Normal messages wait, low ones are dropped, critical ones go out | `rateLimitDefersNormalMessagesSuppressesLowOnesAndNeverDelaysCritical` |
| a message needs three tries? | It counts once against the limit | `retriesCountOnceAgainstTheUsersLimit` |

</details>

**When something fails**

<img src="images/tables/FOLLOW-UPS/what-if-then-test-2.webp" width="860" alt="Table: What if..., Then, Test (a provider fails for a moment?, the provider needs 30 seconds to fail?, the main provider is down?, all of them are cut off?, the last try fails?, a push token is no longer valid?, a …)">

<details><summary>Table as text (to search, copy and use the links)</summary>

| What if... | Then | Test |
|---|---|---|
| a provider fails for a moment? | Try again after 1, 2, 4 seconds | `transientFailuresAreRetriedWithExponentialBackoff` |
| the provider needs 30 seconds to fail? | The pause starts after that | `thePauseBeforeARetryStartsAfterTheSlowCall` |
| the main provider is down? | The backup takes over | `failsOverToTheBackupProviderAndStopsCallingTheBrokenOne` |
| all of them are cut off? | The message waits, without using up its tries | `waitingForAnOpenCircuitCostsNoAttempts` |
| the last try fails? | Dead letter. After `redrive` it starts again | `exhaustedRetriesGoToTheDeadLetterQueueAndCanBeRedriven` |
| a push token is no longer valid? | No second try, and the token is deleted | `permanentFailuresAreNotRetriedAndDeadDeviceTokensAreRemoved` |
| a worker dies after the provider accepted? | Another one repeats it, and the provider recognises the id | `workerCrashAfterTheProviderAcceptedIsRecoveredWithoutASecondMessage` |
| a slow worker reports after its claim was taken back? | Its result is ignored | `fencingTokenIgnoresAStaleWorkersLateResult` |

</details>

**What the model leaves out:**

- Everything is in memory, and old notifications are never deleted.
- A message has no expiry. A login code that waits for an hour is still sent, although it is useless by then.
- A receipt that comes before we have saved the provider's message id isn't recognised. The web endpoint should answer with an error in this case, so that the provider reports it again.
- If the main provider sends the message but its answer is lost, the backup sends it again. Two providers don't know each other's ids.

<a id="2-design-choices-and-their-price"></a>
## 2. <a name="h-02-design-choices-and-their-price"><img src="images/icons/heading/FOLLOW-UPS/02-design-choices-and-their-price.svg" height="36" align="middle" alt="Design choices and their price"></a>

<img src="images/tables/FOLLOW-UPS/design-choices-and-their-price.webp" width="860" alt="Table: Design choices and their price (Queue first, send later, Rather twice than never, One delivery per address, Fill in the texts at the start, Weights for the priorities, Drop low messages over the limit, Random …)">

<details><summary>Table as text (to search, copy and use the links)</summary>

<!-- title: Design choices and their price -->
| Choice | Instead of | Why | The price |
|---|---|---|---|
| Queue first, send later | Send while the caller waits | A slow provider doesn't slow down the shop | The caller learns the result later |
| Rather twice than never | Rather never than twice | A missing code is worse than a second one | Needs ids, so that repeats are recognised |
| One delivery per address | One per notification | A failed SMS doesn't repeat the email | More rows |
| Fill in the texts at the start | Just before sending | Mistakes reach the caller at once | A planned message has yesterday's text |
| Weights for the priorities | Strict order | Low priority still moves | A critical message may wait for a few others |
| Drop low messages over the limit | Let them wait | Nobody wants yesterday's advertisement | Some are never sent |
| Random part in the pauses | Fixed pauses | Thousands of messages don't all come back in the same second | A retry can come very early |

</details>

**What it costs to run.** Adding to the queue and taking from it get slower only very slowly, with the logarithm of its length. The search for stuck deliveries looks at all of them; a database would use an index on the status.

<a id="3-questions-and-answers"></a>
## 3. <a name="h-03-questions-and-answers"><img src="images/icons/heading/FOLLOW-UPS/03-questions-and-answers.svg" height="36" align="middle" alt="Questions and answers"></a>

### Which design patterns are in here?

- **Facade:** callers only see `NotificationService`.
- **Adapter:** each provider has its own API. `NotificationProvider` makes them look the same, so a new one is one class.
- **Strategy:** `BackoffPolicy` decides how long to wait.
- **Circuit breaker:** `CircuitBreaker`, one per provider.
- **Builder:** `NotificationRequest` has eight fields, some of them optional. `NotificationService` has three settings with sensible defaults.
- **Observer:** `DeliveryListener` passes each result on, for example to the monitoring.
- **Producer and consumer:** `send` fills the queue, the workers empty it.

Left out on purpose: a class for each kind of message, such as `EmailNotification`. The channels differ in the address and the provider, not in how they are sent. There is also no chain of filter objects for the checks. Five `if` statements in `Dispatcher.process` can be read from top to bottom.

### Can you guarantee that a message is sent exactly once?

No. If the answer of the provider is lost, we can't know whether it was sent. We have to choose, and we repeat it. An id with each delivery lets the provider recognise the repeat. The user sees one message, except in the rare case where a backup provider was involved.

### Why the random pause?

When a provider comes back after an outage, thousands of messages are waiting. With fixed pauses they would all arrive in the same second and could bring it down again. A random pause between zero and the maximum spreads them out.

### How does the limit work?

Each user has a *token bucket* for each channel. It holds three tokens, and a message takes one. A new token appears every 20 minutes. This allows a small burst, but not a flood. If no token is there, the bucket also says how long it will take, and the delivery waits exactly that long.

A simple counter per hour is weaker: three messages at 9:59 and three more at 10:00 would both be allowed.

### What if the SMS provider itself has a limit, say 100 messages per second?

That is a second bucket, one per provider and shared by all workers. It belongs in `ChannelRouter`. If it is empty, the delivery waits. It hasn't failed, so this doesn't count as a try.

### How do quiet hours work across time zones?

`QuietHours` turns the current moment into the user's local time and compares that with the quiet window, which may go past midnight. The end of the window is also built as a local time and only then turned back into a moment. So the days when the clocks change come out right.

### Why is a wrong address not the provider's fault?

It answered correctly. If wrong addresses counted as failures, a campaign with a bad list would cut off a healthy provider.

### Why remember addresses that bounced?

Email providers watch who keeps writing to addresses that don't exist, and treat them as a sender of spam. Then our good mails end up in the spam folder as well.

### How would you add WhatsApp?

A new value in `Channel`, a class that implements `NotificationProvider`, the user's number in `UserProfile.addresses`, and the templates. The queue, the retries and the limits stay as they are.

### How would you turn "30 people liked your photo" into one message?

Collect such events per user for some minutes instead of sending them. When the time is over, send one message with the number. That is a step before `send`, so nothing changes here.

### How would you keep messages to one user in order?

Give all messages of a user to the same worker, for example with the user id as the Kafka key. The price is that a failing message holds up the ones after it. Most systems don't need it.
