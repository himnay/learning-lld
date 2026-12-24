# <span style="color:hsl(201,80%,58%)">Notification System</span>

Design the service that tells users things: "your order has shipped", "your login code is 481516", "20% off today". Other services hand it a request, and it gets the message out by email, SMS, push or in-app inbox.

**The design in one breath:** a request is checked, turned into finished texts and split into *deliveries*, one per person, channel and address. The deliveries go into a queue, and the caller gets an answer at once. Workers take them out, look at the user's wishes, and call an email or SMS provider. If a provider fails, they try the backup, then try again later with growing pauses, and in the end put the delivery aside for a person to look at. So nothing is lost quietly, and an id on every step keeps it from being sent twice.

This page is the explanation you can give aloud. The questions that usually come next are in [FOLLOW-UPS.md](FOLLOW-UPS.md).

---

<a id="table-of-contents"></a>
## <a name="h-00-table-of-contents"><img src="images/icons/heading/README/00-table-of-contents.svg" height="36" align="middle" alt="Table of contents"></a>

1. [Requirements](#1-requirements)
2. [The main objects](#2-the-main-objects)
3. [The decisions that matter](#3-the-decisions-that-matter)
4. [How a message flows](#4-how-a-message-flows)
5. [When two workers act at once](#5-when-two-workers-act-at-once)
6. [What changes at scale](#6-what-changes-at-scale)
7. [Run it](#7-run-it)

---

<a id="1-requirements"></a>
## 1. <a name="h-01-requirements"><img src="images/icons/heading/README/01-requirements.svg" height="36" align="middle" alt="Requirements"></a>

- **Send** to one or many users, over one or several channels, now or later.
- **Templates** in the user's language.
- **Wishes of the user:** switch off what they don't want, and no buzzing at night.
- **Priorities:** a login code goes before an advertisement.
- **Cancel** what hasn't been sent yet, and **see** what happened to each message.

The system must guarantee:

- a message isn't lost because a provider or one of our workers fails;
- a caller who asks twice doesn't cause two messages;
- an outage of one provider doesn't hold up everything else;
- nobody gets advertising they didn't agree to.

Assumptions to agree on first:

- Security messages, such as login codes, can't be switched off, and they come at night too. Advertising needs the user's consent.
- There is a limit per user and channel, for example three SMS per hour. The most urgent messages are exempt.
- The providers accept an id with each message, and don't send the same id twice.
- The order of two messages to the same user isn't guaranteed.

<a id="2-the-main-objects"></a>
## 2. <a name="h-02-the-main-objects"><img src="images/icons/heading/README/02-the-main-objects.svg" height="36" align="middle" alt="The main objects"></a>

```mermaid
classDiagram
    direction LR
    class NotificationService {
        +send(request) Notification
        +cancel(notificationId) int
        +dispatchDue() int
        +requeueStuck(timeout) int
        +recordReceipt(providerMessageId, receipt, reason) boolean
        +redrive(deliveryId)
    }
    class NotificationRequest {
        <<record>>
        idempotencyKey
        userIds
        category
        priority
        templateId
        channels
        sendAt
    }
    class Notification {
        deliveries
    }
    class Delivery {
        channel
        address
        message
        status
        attempts
        readyAt
    }
    class DeliveryQueue {
        +offer(delivery)
        +poll(now) Optional~Delivery~
    }
    class Dispatcher {
        ~processNext() boolean
    }
    class ChannelRouter {
        +send(delivery) Optional~Routed~
    }
    class NotificationProvider {
        <<interface>>
        +send(delivery) SendResult
    }
    NotificationService ..> NotificationRequest
    NotificationService "1" o-- "*" Notification
    Notification "1" *-- "*" Delivery
    NotificationService --> DeliveryQueue
    NotificationService --> Dispatcher
    Dispatcher --> DeliveryQueue
    Dispatcher --> ChannelRouter
    ChannelRouter "1" o-- "*" NotificationProvider
```

- `NotificationService` takes requests and answers questions about them.
- `Delivery` is one text to one address. A user with two phones gets two push deliveries. Each one is sent, repeated and tracked on its own.
- `DeliveryQueue` keeps the deliveries until their time comes, and then hands them out by priority.
- `Dispatcher` is the work of one worker: take a delivery, check, send, write down the result.
- `ChannelRouter` knows the providers of each channel, the main one and its backups.

Smaller helpers do one thing each: `TemplateEngine` fills in the texts, `UserProfile` knows addresses and wishes, `RateLimiter` counts messages per user, and `ExponentialBackoff` says how long to wait.

<a id="3-the-decisions-that-matter"></a>
## 3. <a name="h-03-the-decisions-that-matter"><img src="images/icons/heading/README/03-the-decisions-that-matter.svg" height="36" align="middle" alt="The decisions that matter"></a>

### Take the request now, send it later

Providers are slow and sometimes down. An order service shouldn't wait for them. So `send` only does what it can do at once: check the request, fill in the texts, and put the deliveries into the queue. A mistake such as a missing variable comes back to the caller, who can still correct it.

The user's wishes are checked twice. Once when the request comes in, and again just before sending. Between the two there may be days. Someone may have unsubscribed, or signed out of the phone we were about to buzz.

### Not every failure is the same

`SendResult` has three answers, and each leads to something else:

- **Sent.** Done. Later the provider may report that it was delivered, or that it bounced.
- **Failed for good,** for instance because the address doesn't exist. Trying again is useless, and we remember not to use this address again.
- **Failed for now,** for instance a timeout. Try the backup provider. If that fails too, wait one second, then two, then four, and so on.

After the last try the delivery becomes `DEAD_LETTERED`. Someone looks at the reason, and `redrive` sends it off again.

```mermaid
stateDiagram-v2
    [*] --> QUEUED : send
    [*] --> SUPPRESSED : not wanted, no address
    QUEUED --> SENDING : a worker claims it
    QUEUED --> CANCELLED : cancel
    SENDING --> SENT : sent
    SENDING --> QUEUED : try again later, night, limit reached
    SENDING --> SUPPRESSED : unwanted
    SENDING --> FAILED : failed for good
    SENDING --> DEAD_LETTERED : last try failed
    DEAD_LETTERED --> QUEUED : redrive
    SENT --> DELIVERED : receipt
    SENT --> FAILED : bounced
```

### Stop calling a provider that is down

If a provider fails three times in a row, a `CircuitBreaker` cuts it off for a minute. During this time every message goes straight to the backup. Then one message may try the provider. If it gets through, everything is back to normal.

What if there is no backup, or it is cut off too? Then nobody is called at all, and the delivery simply waits. This doesn't count as a try. If it did, a short outage would use up all the tries without a single real call.

### Urgent first, but everyone moves

If urgent messages always went first, a busy day would hold back the others for hours. So the queue uses weights. While all four priorities have work, 15 picks are 8 critical, 4 high, 2 normal and 1 low.

<a id="4-how-a-message-flows"></a>
## 4. <a name="h-04-how-a-message-flows"><img src="images/icons/heading/README/04-how-a-message-flows.svg" height="36" align="middle" alt="How a message flows"></a>

The main SMS provider is down here, and the backup steps in:

```mermaid
sequenceDiagram
    participant C as Order service
    participant S as NotificationService
    participant Q as DeliveryQueue
    participant W as Dispatcher
    participant R as ChannelRouter
    participant P as Providers
    C->>S: send(request, key "order-42")
    S->>S: check, fill in the text
    S->>Q: offer(delivery)
    S-->>C: notification, QUEUED
    W->>Q: poll(now)
    Q-->>W: delivery
    Note over W: claim it, check wishes,<br/>address, night and limit
    W->>R: send(delivery)
    R->>P: main provider: send
    P-->>R: timeout
    R->>P: backup provider: send
    P-->>R: accepted
    R-->>W: Sent
    Note over W: status is SENT
```

If the backup had failed too, the delivery would go back to the queue with a later time.

<a id="5-when-two-workers-act-at-once"></a>
## 5. <a name="h-05-when-two-workers-act-at-once"><img src="images/icons/heading/README/05-when-two-workers-act-at-once.svg" height="36" align="middle" alt="When two workers act at once"></a>

- **The caller asks twice at the same moment.** The request has a key, and `putIfAbsent` lets one of the two in. Both callers get the same notification.
- **Two workers want the same delivery.** The queue gives it to one of them. And only a delivery in `QUEUED` can be claimed.
- **A user cancels while a worker picks it up.** Both change the status in one atomic step, and one comes first. Either it is cancelled, or it goes out.
- **A worker dies in the middle.** Its delivery stays in `SENDING`. After some minutes `requeueStuck` puts it back.
- **The worker wasn't dead, only slow.** Now two of them have the same delivery. Each claim has a number, and only the newest number may write a result. The late answer of the slow worker is ignored. The provider sees the same id twice and sends once.

`NotificationServiceTest` has 8 workers drain 500 deliveries. Each one is sent exactly once.

<a id="6-what-changes-at-scale"></a>
## 6. <a name="h-06-what-changes-at-scale"><img src="images/icons/heading/README/06-what-changes-at-scale.svg" height="36" align="middle" alt="What changes at scale"></a>

- **The queue moves to Kafka or a similar broker,** with one topic per priority and separate workers per channel. A slow SMS provider then can't hold up email.
- **Requests are saved first.** The notification and its deliveries go into the database in one transaction, and an outbox passes them on to the queue.
- **Limits and circuit breakers** need shared counters, for example in Redis, because there are many workers.
- **A campaign to ten million users** is split into batches and spread over hours, with low priority.
- **Watch** the length of the queue, the errors of each provider, and the number of dead letters.

<a id="7-run-it"></a>
## 7. <a name="h-07-run-it"><img src="images/icons/heading/README/07-run-it.svg" height="36" align="middle" alt="Run it"></a>

From the repository root:

```bash
mvn -pl notification-system verify                      # build and test
mvn -q -pl notification-system compile exec:java        # demo: night hours, an outage, limits and a bounce
```

To read the code, start with `NotificationService.send`, then `Dispatcher.process`, which tells the whole story of a delivery. `Delivery` and `ChannelRouter` come next.

In an interview, write `Delivery` with its states, `Dispatcher.process` and `ChannelRouter.send`. Name the rate limiter and the circuit breaker, and write one of them if there is time.
