# Chat Application

> Design the backend of a chat app like a messenger: direct and group conversations, multiple devices per user, offline delivery, read receipts, typing indicators, edits and deletes.

The interesting part of this problem is not the class diagram but **ordering and delivery**: how every device agrees on the same message order, how a retried send does not create a duplicate, how a phone that was offline for a week catches up, and how receipts work without flooding large groups. The design centres on one idea: **every conversation is an append-only log with gap-free sequence numbers**.

---

## Table of Contents

1. [Problem Statement](#1-problem-statement)
2. [Clarifying Questions](#2-clarifying-questions)
3. [Requirements](#3-requirements)
4. [Use Case Diagram](#4-use-case-diagram)
5. [Core Entities](#5-core-entities)
6. [Class Diagram](#6-class-diagram)
7. [Sequence Diagram: Send and Fan-out](#7-sequence-diagram-send-and-fan-out)
8. [Sequence Diagram: Reconnect and Sync](#8-sequence-diagram-reconnect-and-sync)
9. [State Machine Diagrams](#9-state-machine-diagrams)
10. [Activity Diagram: Client Receive Algorithm](#10-activity-diagram-client-receive-algorithm)
11. [Data Flow Diagram: Messages, Receipts and Sync](#11-data-flow-diagram-messages-receipts-and-sync)
12. [Ordering, Delivery and Sync in Detail](#12-ordering-delivery-and-sync-in-detail)
13. [Design Patterns, Principles and Best Practices](#13-design-patterns-principles-and-best-practices)
14. [Concurrency and Thread Safety](#14-concurrency-and-thread-safety)
15. [Edge Cases and Cross-Questions](#15-edge-cases-and-cross-questions)
16. [Scaling to Production](#16-scaling-to-production)
17. [Design Decisions and Trade-offs](#17-design-decisions-and-trade-offs)
18. [Interview Q&A](#18-interview-qa)
    - [Q1. Why not order messages by timestamp?](#q1-why-not-order-messages-by-timestamp)
    - [Q2. Then what is the Snowflake id for?](#q2-then-what-is-the-snowflake-id-for)
    - [Q3. Two people send at the same moment. Who goes first?](#q3-two-people-send-at-the-same-moment-who-goes-first)
    - [Q4. A group gets 10,000 messages per second. Is one lock per conversation a bottleneck?](#q4-a-group-gets-10000-messages-per-second-is-one-lock-per-conversation-a-bottleneck)
    - [Q5. Why push outside the lock if it allows out-of-order delivery?](#q5-why-push-outside-the-lock-if-it-allows-out-of-order-delivery)
    - [Q6. Walk me through a phone that was offline for a week.](#q6-walk-me-through-a-phone-that-was-offline-for-a-week)
    - [Q7. Why connect before syncing?](#q7-why-connect-before-syncing)
    - [Q8. How does a retried send avoid a duplicate?](#q8-how-does-a-retried-send-avoid-a-duplicate)
    - [Q9. How do you know a message was delivered?](#q9-how-do-you-know-a-message-was-delivered)
    - [Q10. Why watermarks instead of a status per message?](#q10-why-watermarks-instead-of-a-status-per-message)
    - [Q11. How do you avoid receipt storms in a 500-person group?](#q11-how-do-you-avoid-receipt-storms-in-a-500-person-group)
    - [Q12. How is the unread count computed, and how would you make it cheap at scale?](#q12-how-is-the-unread-count-computed-and-how-would-you-make-it-cheap-at-scale)
    - [Q13. Delete for everyone: how do you make sure offline devices never see the text?](#q13-delete-for-everyone-how-do-you-make-sure-offline-devices-never-see-the-text)
    - [Q14. Why rewrite the log entry instead of keeping it immutable?](#q14-why-rewrite-the-log-entry-instead-of-keeping-it-immutable)
    - [Q15. A member is removed. What can they still see?](#q15-a-member-is-removed-what-can-they-still-see)
    - [Q16. What happens when the last admin leaves?](#q16-what-happens-when-the-last-admin-leaves)
    - [Q17. How would you scale to 500 million users?](#q17-how-would-you-scale-to-500-million-users)
    - [Q18. How does end-to-end encryption change the design?](#q18-how-does-end-to-end-encryption-change-the-design)
    - [Q19. How would you add reactions or replies?](#q19-how-would-you-add-reactions-or-replies)
    - [Q20. How did you test ordering and recovery?](#q20-how-did-you-test-ordering-and-recovery)
19. [Complexity](#19-complexity)
20. [Interview Plan (60-90 min)](#20-interview-plan-60-90-min)
21. [Project Structure and How to Run](#21-project-structure-and-how-to-run)

---

## 1. Problem Statement

Users chat one-to-one or in groups from several devices (phone, laptop, tablet). Messages must appear in the **same order on every device**, survive flaky networks without duplicates, reach users who were offline, and support receipts (sent, delivered, read), typing indicators, presence, edits, deletes, muting and blocking.

## 2. Clarifying Questions

| Question | Assumption |
|---|---|
| Direct and group chats? | Both. Groups have admins and a size cap (256 by default). |
| Multiple devices per user? | Yes; every device receives every message and keeps its own sync position. |
| Ordering guarantee? | Total order per conversation; no ordering across conversations. |
| Offline users? | Messages are stored; devices catch up on reconnect; offline users get a push notification. |
| Receipts? | Delivered and read, per member. Pushed in direct chats, computed on demand in groups. |
| Edit and delete? | Sender edits within 15 minutes; delete for everyone within 48 hours (group admins any time). |
| New member history? | Configurable per group: see old history or only messages after joining. |
| End-to-end encryption, media, search? | Out of scope for the code; discussed in the Q&A. |

## 3. Requirements

**Functional**
- Create direct conversations (one per pair) and groups; add, remove and leave; admin rules.
- Send text messages with a client-generated id; retries never duplicate.
- Push to every connected device; sync missed events after reconnecting; paginate history.
- Read and delivery receipts with watermarks; unread counts; inbox sorted by activity.
- Typing indicators (ephemeral, throttled), presence and last seen.
- Edit and delete for everyone with time windows; tombstones.
- Mute (no push notifications) and block (direct chats).

**Non-functional**
- Every device converges to the same history, even with concurrent senders and out-of-order delivery.
- No message lost when a device or connection fails; no duplicate shown to the user.
- Deleted text is never served again, including to devices that were offline.
- Large groups must not cause N × N receipt traffic.

## 4. Use Case Diagram

```mermaid
flowchart LR
    user(["User"])
    admin(["Group admin"])
    device(["User's device"])
    notifier(["Push notification service"])
    subgraph system ["Chat Application"]
        send(["Send / edit / delete message"])
        group(["Create group, add / remove members"])
        read(["Read, mark as read"])
        sync(["Sync after reconnect"])
        history(["Scroll history"])
        typing(["Typing indicator"])
        mute(["Mute / block"])
        inbox(["View inbox"])
    end
    user --> send
    user --> read
    user --> history
    user --> typing
    user --> mute
    user --> inbox
    admin --> group
    device --> sync
    send --> notifier
```

## 5. Core Entities

| Entity | Responsibility |
|---|---|
| `ChatService` | Facade: conversations, membership, messages, receipts, sync, presence. |
| `Conversation` (internal) | Append-only event log (index = seq − 1), members, watermarks, client-id index, its own lock. |
| `Membership` (internal) | Role, join seq, visibility window, left seq. |
| `Device` (internal) | Per-conversation sync cursor and the current connection (`EventSink`). |
| `Message` (record) | Current snapshot: Snowflake id, seq, sender, client id, text or tombstone, edit time. |
| `ConversationEvent` (sealed) | Log entries: `MessagePosted`, `MessageEdited`, `MessageDeleted`, `MemberJoined`, `MemberLeft`. |
| `ServerEvent` (sealed) | Everything pushed: log entries plus ephemeral `ReadReceipt`, `DeliveryReceipt`, `TypingIndicator`. |
| `SnowflakeIdGenerator` | Unique, time-ordered 64-bit ids without coordination. |
| `ChatClient` | Reference device: applies events in seq order, drops duplicates, fills gaps, acknowledges. |
| `OfflineNotifier`, `EventSink` | Integration points: push notifications and connections. |

## 6. Class Diagram

```mermaid
classDiagram
    direction LR
    class ChatService {
        +createDirectConversation(a, b) String
        +createGroup(creator, name, members, historyVisible) String
        +send(sender, conversation, clientMessageId, text) Message
        +edit(user, conversation, seq, text) Message
        +delete(user, conversation, seq) boolean
        +markRead(user, conversation, upToSeq)
        +ack(user, device, conversation, upToSeq)
        +sync(user, device, limit) SyncResult
        +eventsAfter(user, conversation, afterSeq, limit) List
        +history(user, conversation, beforeSeq, limit) MessagePage
        +receipts(user, conversation, seq) Map
        +conversations(user) List
    }
    class Conversation {
        -List log
        -Map members
        -Map readUpTo
        -Map deliveredUpTo
        +ReentrantLock lock
        +append(event)
        +replaceMessage(message)
    }
    class Membership {
        Role role
        long joinedSeq
        long visibleFromSeq
        long leftSeq
    }
    class Device {
        Map cursors
        AtomicReference sink
    }
    class Message {
        <<record>>
        long id
        long seq
        String senderId
        String text
        boolean deleted
    }
    class ServerEvent {
        <<sealed>>
    }
    class ConversationEvent {
        <<sealed>>
        long seq
    }
    class EventSink {
        <<interface>>
        +push(ServerEvent)
    }
    class ChatClient {
        -Map applied
        -Map pending
        +connect()
        +push(ServerEvent)
    }
    class SnowflakeIdGenerator {
        +nextId() long
    }
    class OfflineNotifier {
        <<interface>>
    }
    ChatService "1" *-- "*" Conversation
    ChatService "1" *-- "*" Device
    ChatService --> SnowflakeIdGenerator
    ChatService --> OfflineNotifier
    Conversation "1" *-- "*" Membership
    Conversation "1" *-- "*" ConversationEvent
    ConversationEvent ..|> ServerEvent
    ConversationEvent ..> Message
    Device --> EventSink
    EventSink <|.. ChatClient
    ChatClient --> ChatService
```

## 7. Sequence Diagram: Send and Fan-out

```mermaid
sequenceDiagram
    participant A as Alice's phone
    participant S as ChatService
    participant C as Conversation (lock)
    participant B1 as Bob's phone
    participant B2 as Bob's laptop
    participant N as Push notifications
    A->>S: send(conv, clientMessageId="a-17", "Hi")
    S->>C: lock
    C->>C: member? blocked? clientMessageId seen?
    C->>C: seq = last + 1, append MessagePosted
    S->>C: unlock
    S-->>A: Message(seq 42)
    par push outside the lock
        S->>B1: MessagePosted(42)
        S->>B2: MessagePosted(42)
    end
    B1->>S: ack(conv, 42)
    S->>A: DeliveryReceipt(bob, 42)
    Note over S,N: if none of Bob's devices is connected and the chat is not muted
    S->>N: notifyOffline(bob, message)
    B1->>S: markRead(conv, 42)
    S->>A: ReadReceipt(bob, 42)
    S->>B2: ReadReceipt(bob, 42) (clears the badge on the laptop)
```

## 8. Sequence Diagram: Reconnect and Sync

```mermaid
sequenceDiagram
    participant T as Bob's tablet (was offline)
    participant S as ChatService
    T->>S: connect(sink)
    Note over T,S: connect first, then sync: an event sent in between arrives twice at worst
    loop while hasMore
        T->>S: sync(device, limit 100)
        S-->>T: events after the device cursor, per conversation
        T->>T: apply in seq order, drop duplicates
        T->>S: ack(conversation, lastApplied)
        S->>S: cursor = max(cursor, lastApplied)
    end
    S->>T: live MessagePosted(57)
    T->>T: expected 55, got 57: buffer and fill the gap
    T->>S: eventsAfter(conversation, 54)
    S-->>T: 55, 56, 57
```

## 9. State Machine Diagrams

**One message as seen by one recipient** (watermarks only move forward):

```mermaid
stateDiagram-v2
    [*] --> SENT : stored with a seq
    SENT --> DELIVERED : any device acks seq or later
    SENT --> READ : user marks seq or later as read
    DELIVERED --> READ : user marks seq or later as read
```

**Message content:**

```mermaid
stateDiagram-v2
    [*] --> ACTIVE : posted
    ACTIVE --> ACTIVE : edited by sender within 15 min (log keeps latest text)
    ACTIVE --> DELETED : sender within 48 h, or group admin
    DELETED --> [*] : tombstone keeps seq and metadata, text scrubbed
```

**Group membership:**

```mermaid
stateDiagram-v2
    [*] --> ACTIVE : founder or added by an admin
    ACTIVE --> LEFT : leaves or removed by an admin
    LEFT --> ACTIVE : added again (new join seq)
    note right of LEFT : can still read history up to the removal
```

## 10. Activity Diagram: Client Receive Algorithm

```mermaid
flowchart TD
    start(["Event with seq s for conversation c"]) --> base{"Known position for c?"}
    base -- no --> fetch["position = syncPosition(device, c)"]
    fetch --> dup
    base -- yes --> dup{"s <= last applied?"}
    dup -- yes --> drop(["Duplicate: ignore"])
    dup -- no --> buffer["Put in buffer"]
    buffer --> drain["Apply buffered events while next seq = last + 1"]
    drain --> gap{"Buffer still not empty?"}
    gap -- no --> ack(["ack(c, last applied)"])
    gap -- yes --> fill["eventsAfter(c, last applied), add to buffer"]
    fill --> drain
```

## 11. Data Flow Diagram: Messages, Receipts and Sync

How a message travels from the sender's device to every member's devices, and how receipts and missed messages flow back.

```mermaid
flowchart LR
    sender([Sender device]) -- "text, client message id" --> send["ChatService.send"]
    rules[("Members, blocks")] -- "allowed?" --> send
    send -- "sender + client id" --> seen[("Client ids already stored")]
    send -- "next seq, Snowflake id" --> log[("Conversation log: events by seq")]
    log -- "MessagePosted" --> fanout["Push to every connected device of each member"]
    fanout -- "online" --> devices([Member devices])
    fanout -- "no device reached, not muted" --> push["OfflineNotifier: phone notification"]
    devices -- "ack up to seq, read up to seq" --> marks[("Delivered and read watermarks per member")]
    marks -- "delivery and read receipts" --> sender
    devices -- "reconnect: cursor per conversation" --> sync["ChatService.sync"]
    cursors[("Sync position per device and conversation")] --> sync
    log -- "events after the cursor" --> sync
    sync -- "missed events, in order" --> devices
```

- The client message id makes a retried send return the stored message instead of posting it twice.
- Every event gets the conversation's next sequence number, so devices can apply events in order, spot gaps and catch up from their cursor after a reconnect.
- In groups, delivery status is worked out on demand from the watermarks instead of being pushed for every member.

## 12. Ordering, Delivery and Sync in Detail

**One log per conversation.** Every change (message, edit, delete, join, leave) is appended to the conversation's log under the conversation lock, which assigns the next sequence number. Sequence numbers are gap-free, so a device that has seq 54 and receives 57 knows exactly what is missing. Timestamps are never used for ordering: server clocks drift and two messages can share a millisecond.

**At-least-once push, idempotent apply.** Events are pushed after the lock is released, so two concurrent sends can reach a device in the wrong order, and reconnects can deliver an event twice. The client applies strictly in seq order: duplicates are dropped, early events wait in a buffer, gaps are fetched with `eventsAfter`. The demo and the 200-sender test show devices repairing out-of-order pushes and ending identical.

**Idempotent send.** The device generates `clientMessageId` before the first attempt. The server indexes `(sender, clientMessageId)` per conversation under the same lock that assigns seqs, so 20 concurrent retries produce one message and every retry gets the original back.

**Cursors and sync.** Each device has a cursor per conversation: the highest seq it acknowledged. `sync` returns everything after the cursor (paged); `ack` moves the cursor forward. A new device starts at the current end of each conversation and pages back through `history` on demand, so logging in on a new laptop does not replay years of messages.

**Watermarks for receipts.** Instead of a status per message per member (O(messages × members)), each member has two numbers per conversation: delivered-up-to and read-up-to. A message's status for a member is derived: READ if read ≥ seq, DELIVERED if delivered ≥ seq, else SENT. Unread count is the number of other people's live messages after the read watermark.

**Edits and deletes rewrite the log entry.** The `MessagePosted` entry always holds the current snapshot, so a device that syncs after an edit sees only the new text, and after a delete it sees a tombstone: the deleted text is never served again. A `MessageEdited` or `MessageDeleted` event tells devices that already have the old version.

**Visibility windows.** A membership records `visibleFromSeq` (1 if the group shows history to new members, else the join seq) and `leftSeq`. History, sync, receipts and unread counts all clip to this window, so a removed member keeps what they saw but gets nothing new.

**Snowflake ids.** `Message.id` is 41 bits of milliseconds, 10 bits of node, 12 bits of sequence: globally unique without coordination and roughly time-ordered for storage. The generator never goes backwards: on a clock rollback or more than 4,096 ids in a millisecond it keeps counting on its last timestamp.

## 13. Design Patterns, Principles and Best Practices

### Design patterns

| Pattern | Where | Why it fits here |
|---|---|---|
| **Facade** | `ChatService` | One API for apps; logs, cursors and connections stay internal. |
| **Event sourcing (log per aggregate)** | `Conversation` log of `ConversationEvent`s | Gives total order, gap detection, sync by cursor and an audit trail for free. |
| **Observer / push** | `EventSink` per connected device | Devices are notified of new events; the service does not know what a device does with them. |
| **Algebraic data types (sealed interfaces)** | `ServerEvent`, `ConversationEvent` | Clients must handle every event kind; the compiler checks the `switch`. |
| **Idempotent receiver** | `clientMessageId` index on the server, seq de-duplication on the client | Retries and redeliveries are harmless on both sides. |
| **Tombstone** | Deleted `Message` keeps seq and metadata, loses text | Order and references stay valid while the content is gone. |
| **Value object** | `Message`, `User`, events, `MessagePage`, `ChatSettings` records | Immutable snapshots are safe to push to many devices and threads. |
| **Adapter (integration point)** | `OfflineNotifier` | Plugs into a notification system without coupling to it. |

### Principles

| Principle | How it shows up | Why |
|---|---|---|
| **Single responsibility** | `Conversation` keeps state, `ChatService` enforces rules, `ChatClient` is the device algorithm, `SnowflakeIdGenerator` only makes ids. | Each part can be reasoned about and tested alone. |
| **Open/closed** | A new event kind (reactions, pins) is a new record in the sealed hierarchy; existing log, sync and cursor code is unchanged. | Features extend the log instead of adding new pipelines. |
| **Liskov substitution** | Any `EventSink` (WebSocket, test client, demo printer) can receive pushes. | The service never special-cases connections. |
| **Interface segregation** | `EventSink` and `OfflineNotifier` each have one method. | Trivial to fake in tests and to implement in production. |
| **Dependency inversion** | Clock, id generator, notifier and settings are injected. | Deterministic tests for edit windows, throttling and presence. |
| **Aggregate as consistency boundary (DDD)** | One lock per conversation guards its log, members and watermarks. | The invariant "seqs are gap-free and members are consistent with them" is protected where it lives. |
| **Single source of truth** | The log is the truth; message views, sync pages, unread counts and receipts are derived from it. | No second copy to drift. |
| **Privacy by design** | Deleted text is scrubbed from the log; blocked senders get a generic error. | Correct privacy behaviour does not depend on clients behaving. |
| **Fail fast** | Blank or too-long text, non-members and expired edit windows are rejected before any state changes. | No half-applied operations. |

### Best practices

| Practice | Where | Why |
|---|---|---|
| Server-assigned order, never client timestamps | `Conversation.append` | Client clocks are wrong and two messages can share a millisecond. |
| Push outside the lock | `ChatService.send` and friends | A slow or broken connection cannot block a conversation. |
| Compare-and-set to drop a broken connection | `Device.sink` | A failing old socket cannot disconnect a fresh reconnection. |
| Connect before sync | `ChatClient.connect` | Closes the window where an event could be missed between sync and subscribe. |
| Cursor pagination | `history`, `sync` | Pages stay stable while new messages arrive (offsets would shift). |
| Watermarks, not per-message flags | read and delivery receipts | O(members) state instead of O(messages × members). |
| Count code points for limits | `validateText` | An emoji counts as one character, not two UTF-16 units. |
| Throttle ephemeral signals | `typing` | Typing every keystroke would flood the network. |
| Deterministic, adversarial tests | `MutableClock`, out-of-order pushes, 200 concurrent senders | The tricky guarantees are proven, not assumed. |

## 14. Concurrency and Thread Safety

| Shared state | Protection | Guarantee |
|---|---|---|
| Conversation log, members, watermarks, client-id index | `ReentrantLock` per conversation | Gap-free seqs; dedupe check and append are atomic; membership and seq never disagree. |
| Direct-conversation index | `ConcurrentHashMap.computeIfAbsent` on the sorted pair key | One direct conversation per pair even when both users start it at once. |
| Device connection | `AtomicReference<EventSink>` with compare-and-set on failure | A broken socket only clears itself, never a newer connection. |
| Device cursors | `ConcurrentHashMap.merge(max)` | Cursors only move forward. |
| Typing throttle | `ConcurrentHashMap.compute` | One indicator per window, even with concurrent calls. |
| Id generator | `synchronized nextId` | Unique, monotonic ids. |
| Client state | `synchronized` apply path; receipts recorded in a `CopyOnWriteArrayList` without the lock | Two clients acknowledging at the same time cannot deadlock through each other's receipts. |

**No callbacks under locks.** The service collects recipients under the conversation lock and pushes after releasing it. A device that reacts to a push by calling back into the service (ack, gap fill) can therefore never deadlock with a sender.

Tests: 200 concurrent senders across 3 users and 4 devices (gap-free seqs, identical order everywhere), 20 concurrent retries of one send (one message), 20 concurrent direct-conversation creations (one conversation), 40,000 ids across 8 threads (unique).

## 15. Edge Cases and Cross-Questions

| # | Interviewer asks | Answer | Test |
|---|---|---|---|
| 1 | Two users start a direct chat with each other at the same moment. | `computeIfAbsent` on the sorted pair key: one conversation. | `directConversationIsCreatedOncePerPairEvenUnderConcurrency` |
| 2 | Same order on every device? | Per-conversation seq assigned under one lock; devices apply by seq. | `messagesGetConsecutiveSeqs...`, `concurrentSendersGetOneTotalOrder...` |
| 3 | Pushes arrive out of order. | Client buffers and fetches the gap with `eventsAfter`. | `clientReordersLateEventsFillsGapsAndDropsDuplicates` |
| 4 | The phone retries a send after a timeout. | `clientMessageId` index returns the original message. | `retriedSendWithTheSameClientIdIsStoredAndDeliveredOnce` |
| 5 | Twenty retries race each other. | Dedupe check and append under the same lock. | `concurrentRetriesOfOneSendCreateOneMessage` |
| 6 | Recipient is offline. | Stored; push notification unless muted; sync on reconnect. | `offlineRecipientsGetAPushNotificationUnlessTheyMutedTheChat` |
| 7 | Tablet was offline for a week. | Paged `sync` from its cursor; `ack` advances the cursor. | `reconnectingDeviceSyncsWhatItMissedPageByPage` |
| 8 | Logging in on a brand-new laptop. | New device starts at "now"; older messages come from `history` pages. | `newDeviceStartsAtNowAndPagesBackThroughHistory` |
| 9 | History pages while new messages arrive. | Seq cursors, not offsets: pages do not shift. | same |
| 10 | Connection dies mid-push. | Sink dropped by CAS, push notification instead, catch-up on reconnect. | `brokenConnectionIsDroppedAndTheDeviceCatchesUpOnReconnect` |
| 11 | Read on the phone, badge still on the laptop? | Read receipt goes to the reader's own devices too. | `readWatermarkOnlyMovesForwardAndClearsUnreadOnEveryDevice` |
| 12 | Client sends an old or too-high read position. | Watermark only moves forward and is clamped to the last seq. | same |
| 13 | "Read by" in a 200-person group. | Computed on demand from watermarks; no N × N receipt pushes. | `groupReceiptsShowDeliveredAndReadPerMemberOnDemand` |
| 14 | Online / last seen with several devices. | Online if any device is connected; last seen when the last one disconnects. | `presenceFollowsDevicesAndRecordsLastSeen` |
| 15 | Typing indicator on every keystroke. | Throttled per user and conversation; never stored or synced. | `typingIndicatorsAreThrottledAndNeverStored` |
| 16 | Edit after an hour, or someone else's message. | Rejected: sender only, 15-minute window. | `senderCanEditWithinTheWindowAndEveryoneSeesTheLatestText` |
| 17 | Delete for everyone: offline devices still get the text? | No: the log entry is rewritten as a tombstone before anyone syncs. | `deleteForEveryoneLeavesATombstoneAndScrubsTheTextFromTheLog` |
| 18 | Admin removes spam days later. | Admins can delete any group message any time; senders within 48 h. | `groupAdminsCanDeleteAnyMessageWhileSendersHaveATimeLimit` |
| 19 | New member: can they read old messages? | Per-group setting; unread starts at the join. | `newMembersSeeOldHistoryOnlyWhenTheGroupAllowsIt` |
| 20 | Removed member. | Stops receiving, cannot send, keeps history up to removal; new devices do not replay it. | `removedMembersStopReceivingButKeepHistoryUpToTheirRemoval` |
| 21 | Last admin leaves. | Longest-standing member becomes admin. | `whenTheLastAdminLeavesTheLongestStandingMemberIsPromoted` |
| 22 | Group size limit. | Enforced on create and add. | `groupSizeIsCapped` |
| 23 | Blocked user keeps messaging. | Rejected with a generic error that does not reveal the block. | `blockingStopsDirectMessagesWithoutRevealingTheBlock` |
| 24 | Empty message, 1 MB message, emoji counting, outsiders. | Validated; limit in code points; non-members rejected. | `rejectsInvalidMessagesAndOutsiders` |
| 25 | Inbox order and unread badges. | Sorted by last activity; unread from the read watermark. | `inboxIsOrderedByLatestActivityWithUnreadCounts` |
| 26 | Server clock jumps back. | Snowflake generator never issues a smaller id. | `snowflakeIdsKeepIncreasingWhenTheClockStandsStillOrJumpsBack` |
| 27 | Ids across servers. | Node bits in the id; unique without coordination. | `snowflakeIdsAreUniqueAcrossThreads` |

## 16. Scaling to Production

**API**

```
WS   /connect                                  device token -> server pushes ServerEvents
POST /conversations                            {type, members, name, historyVisible}
POST /conversations/{id}/messages              {clientMessageId, text}            -> Message
PATCH /conversations/{id}/messages/{seq}       {text}
DELETE /conversations/{id}/messages/{seq}
POST /conversations/{id}/read                  {upToSeq}
POST /devices/{deviceId}/ack                   {conversationId, upToSeq}
GET  /devices/{deviceId}/sync?limit=100        -> events after cursors
GET  /conversations/{id}/messages?before=123&limit=50
```

**Storage (Cassandra / ScyllaDB style)**

```sql
-- one partition per conversation (and time bucket for huge groups), clustered by seq
CREATE TABLE conversation_log (
    conversation_id text, bucket int, seq bigint,
    kind text, message_id bigint, sender_id text, client_message_id text,
    body blob, edited_at timestamp, deleted boolean,
    PRIMARY KEY ((conversation_id, bucket), seq)
) WITH CLUSTERING ORDER BY (seq DESC);

CREATE TABLE member_state (conversation_id text, user_id text, role text, joined_seq bigint,
                           visible_from_seq bigint, left_seq bigint, read_up_to bigint, delivered_up_to bigint,
                           PRIMARY KEY (conversation_id, user_id));
CREATE TABLE device_cursor (device_id text, conversation_id text, acked_seq bigint, PRIMARY KEY (device_id, conversation_id));
CREATE TABLE user_inbox (user_id text, last_activity timestamp, conversation_id text,
                         PRIMARY KEY (user_id, last_activity, conversation_id)) WITH CLUSTERING ORDER BY (last_activity DESC);
```

**Shape**
- **Gateways** hold WebSocket connections (hundreds of thousands each). A presence/connection registry in Redis maps `user -> [gateway, device]` with heartbeat TTLs.
- **Message service** partitions conversations across nodes (consistent hashing on conversation id). The owner of a partition is the single writer that assigns seqs, the distributed version of the conversation lock. Alternatives: a per-conversation counter with compare-and-set, or a log partition (Kafka) per conversation range.
- **Fan-out**: after the write, publish to Kafka; fan-out workers look up recipients' gateways and push. For very large groups and channels, switch to fan-out on read: devices pull the log instead of receiving every push.
- **Offline**: no live connection means a push-notification job (APNs/FCM) through the notification system, with mute and quiet-hour rules.
- **Media**: clients upload to object storage with pre-signed URLs; messages carry a reference, a thumbnail and the content hash.
- **Encryption**: with end-to-end encryption the server stores ciphertext per device (Signal protocol, sender keys for groups); ordering, cursors and receipts work unchanged because they never read the body.

## 17. Design Decisions and Trade-offs

No design is best in every setting. Each row records what this solution chose, what else was considered, why the choice fits these requirements, and what it costs or when the alternative wins.

### Ordering and identity

| Decision | Chosen | Alternatives | Why | Cost / when the alternative wins |
|---|---|---|---|---|
| Message order | Gap-free seq per conversation assigned by a single writer (lock) | Server timestamps; Snowflake id order; vector clocks / CRDTs | Total order that every device agrees on; gaps are detectable | One writer per conversation is a throughput ceiling for a very hot group; CRDTs suit collaborative editing, not chat |
| Global id | Snowflake (time + node + sequence) | UUIDv4; database sequence | Unique without coordination, roughly time-sortable, 64-bit | Needs node-id assignment and clock care; UUIDs are simpler when sortability does not matter |
| Ordering scope | Per conversation only | Global order across conversations | No global bottleneck; users never need cross-chat order | "Which chat got the message first" is only approximate (by timestamp) |

### Delivery and sync

| Decision | Chosen | Alternatives | Why | Cost / when the alternative wins |
|---|---|---|---|---|
| Push semantics | At-least-once, possibly out of order; client de-duplicates and reorders | Push in order under the lock; exactly-once | No lock held during I/O; works across reconnects | Clients must implement the buffer and gap logic |
| Retries | Client-generated `clientMessageId`, indexed per sender | Server dedupe by content and time | Exact; identical texts sent on purpose are not merged | Index must be kept (TTL in production) |
| Catch-up | Device cursors + paged `sync` from the log | Per-device inbox queues (copy each message per device) | One copy of each message; any number of devices | A sync touches every conversation with activity; inbox queues make sync O(new messages) but multiply storage |
| New device | Start at "now", page back through history | Replay the full log | Fast login; bounded work | Old messages load on scroll, not offline |
| Large groups | Push to members; receipts on demand | Fan-out on read for everything | Low latency for normal groups | Very large groups/channels need fan-out on read |

### Receipts, edits and deletes

| Decision | Chosen | Alternatives | Why | Cost / when the alternative wins |
|---|---|---|---|---|
| Receipt storage | Two watermarks per member | Status per message per member | O(members) state; monotonic and easy to merge | Cannot express "read message 7 but not 6" (chat UIs never need it) |
| Group receipts | Computed on demand; reader's own devices notified | Push every member's receipt to everyone | Avoids N × N traffic in big groups | "Read by" is fetched when the user opens message info |
| Edits | Rewrite the log entry + `MessageEdited` event; 15-minute window | Keep full edit history | Late readers see only the latest text; simple | No edit history for moderation (add an audit store if required) |
| Deletes | Tombstone + scrub text from the log | Hide on clients only | Deleted content is never served again, even to offline devices | Not reversible |
| Delete window | Sender 48 h, admins any time | Unlimited | Limits rewriting of old conversations; admins can moderate | Senders cannot clean very old messages |

### Membership, safety and presence

| Decision | Chosen | Alternatives | Why | Cost / when the alternative wins |
|---|---|---|---|---|
| New member history | Per-group flag; unread starts at join | Always visible; never visible | Communities want history, private groups do not | A flag per group to explain in the UI |
| Removed members | Keep history up to removal | Lose all access | Matches user expectations and legal "you saw it" | Must clip every read path to the window |
| Last admin leaves | Promote the longest-standing member | Leave adminless; pick randomly | Group stays manageable; deterministic | That member may not want the role |
| Blocking | Reject with a generic message | Accept silently and never deliver (single tick) | Simple and does not reveal the block directly | A determined user can still infer it; silent drop hides it better but needs per-viewer filtering |
| Typing | Ephemeral, throttled, online devices only | Store and sync | Worthless after seconds; cheap | Lost if the device reconnects mid-typing (fine) |
| Presence | Online if any device connected; last seen on last disconnect | Heartbeat-only presence | Exact in-process | In production use heartbeats with TTL to survive gateway crashes |

## 18. Interview Q&A

Follow-up questions an interviewer typically asks once the design is on the board. Try answering before reading the answer.

### Ordering

#### Q1. Why not order messages by timestamp?

Clocks on servers and phones disagree, two messages can share a millisecond, and a device clock can be set to anything. A per-conversation sequence number assigned by one writer gives an order every device agrees on, and gap-free numbers let a device detect missing events. Timestamps are kept for display only.

#### Q2. Then what is the Snowflake id for?

A globally unique, compact, roughly time-sortable key for storage, references and de-duplication across systems (search index, media, moderation). It never decides display order.

#### Q3. Two people send at the same moment. Who goes first?

Whoever takes the conversation lock first gets the lower seq. "Simultaneous" has no meaning across a network; what matters is that everyone sees the same order, and they do.

#### Q4. A group gets 10,000 messages per second. Is one lock per conversation a bottleneck?

In-process the lock holds for microseconds, so it is not. Distributed, the conversation's single writer is the ceiling. Batch appends (assign a range of seqs per batch), shard huge channels into sub-streams with their own seqs, or move to fan-out on read where clients pull the log.

### Delivery

#### Q5. Why push outside the lock if it allows out-of-order delivery?

Holding the lock during network I/O lets one slow socket stall the whole conversation. Out-of-order delivery happens anyway (reconnects, multiple gateways), so the client must reorder regardless. Making the client robust is cheaper than making the network perfect.

#### Q6. Walk me through a phone that was offline for a week.

It connects first, then syncs. `sync` returns, per conversation, up to 100 events after the device's cursor. The phone applies them in seq order and acknowledges, which moves the cursor, and repeats while `hasMore`. Events pushed during the sync are duplicates of synced ones and are dropped by seq.

#### Q7. Why connect before syncing?

If you sync first and connect afterwards, a message sent between the two steps is neither in the sync result nor pushed: it is lost until the next sync. Connecting first means the worst case is receiving it twice, which seq de-duplication handles.

#### Q8. How does a retried send avoid a duplicate?

The device creates `clientMessageId` once and reuses it on every retry. The server keeps `(sender, clientMessageId) -> seq` per conversation, checked under the same lock that assigns seqs, so even concurrent retries create one message and all get the original back.

#### Q9. How do you know a message was delivered?

Devices acknowledge the highest contiguous seq they stored. That updates the device cursor and the user's delivered watermark; in a direct chat the sender gets a `DeliveryReceipt`. Any message at or below the watermark is delivered.

### Receipts and state

#### Q10. Why watermarks instead of a status per message?

Chat reads are sequential: reading message 50 means you saw 1-49. Two numbers per member capture that in O(1) space, merge with `max`, and are idempotent to apply. A status per message per member costs O(messages × members) writes, which is prohibitive in groups.

#### Q11. How do you avoid receipt storms in a 500-person group?

Do not push receipts to everyone. The reader's own devices are told (to clear badges); the "read by" list is computed from watermarks when someone opens message info. Direct chats still push receipts because there is one recipient.

#### Q12. How is the unread count computed, and how would you make it cheap at scale?

Here: count other people's non-deleted messages after the read watermark. At scale, keep a counter per (user, conversation) incremented on new messages and reset on read, or derive it approximately from `lastSeq − readUpTo` and correct it when the chat is opened.

### Edits, deletes, membership

#### Q13. Delete for everyone: how do you make sure offline devices never see the text?

The log entry is rewritten as a tombstone in the same critical section that appends the `MessageDeleted` event. A device that syncs later receives the tombstone, never the original. Online devices that already have it get the delete event and remove it.

#### Q14. Why rewrite the log entry instead of keeping it immutable?

Strict immutability would serve deleted text to every device that syncs later, which defeats the feature (and privacy law). The log stays append-only for order; only the payload of one entry is replaced. If you need edit history for moderation, write it to a separate audit store.

#### Q15. A member is removed. What can they still see?

Everything up to and including their removal event, read-only. Every read path (history, sync, receipts, unread) clips to the membership window, and new devices start at the end of the window so nothing old is replayed.

#### Q16. What happens when the last admin leaves?

The longest-standing active member is promoted, so the group can always be managed. The alternative, an adminless group, is common in practice but leaves no one to remove spammers.

### Production

#### Q17. How would you scale to 500 million users?

WebSocket gateways hold connections; a Redis registry maps users to gateways. Conversations are partitioned by id across message-service nodes, each partition with a single writer assigning seqs. The log lives in Cassandra partitioned by conversation (and time bucket), and Kafka feeds fan-out workers and push notifications. Large channels use fan-out on read.

#### Q18. How does end-to-end encryption change the design?

The server can no longer read bodies: it stores and forwards ciphertext encrypted per recipient device (Signal protocol; sender keys for groups). Ordering, cursors, receipts and sync are unchanged because they only use metadata. Search moves to the client, and the server cannot scrub text it cannot read, so delete becomes "drop the ciphertext and tell devices".

#### Q19. How would you add reactions or replies?

Replies: a `replyToSeq` field on the message. Reactions: a new `ConversationEvent` (`ReactionChanged(targetSeq, user, emoji, added)`) appended to the log, so ordering, sync and cursors work unchanged. Clients fold reactions into the target message, as they do with edits.

#### Q20. How did you test ordering and recovery?

200 virtual threads send concurrently from three users while four devices are connected; the test asserts gap-free seqs and identical history on every device. A unit test feeds a client events out of order and checks it fills the gap, applies once and acknowledges. Other tests break a connection mid-push and verify catch-up on reconnect.

## 19. Complexity

| Operation | Time |
|---|---|
| `send`, `edit`, `delete` | O(1) append under the lock + O(devices of members) pushes |
| `sync` | O(conversations of the user + events returned) |
| `eventsAfter` | O(events returned) |
| `history` | O(page size + skipped non-message events) |
| `markRead`, `ack` | O(1) |
| `receipts` | O(members) |
| `unreadCount` | O(events after the read watermark); O(1) with a stored counter |
| Memory | O(events) for logs + O(members) watermarks + O(devices × conversations) cursors |

## 20. Interview Plan (60-90 min)

| Minutes | Focus |
|---|---|
| 0-8 | Clarify: direct and group, devices, offline, receipts, edit and delete, scale. |
| 8-18 | Entities and class diagram; the log-per-conversation idea. |
| 18-35 | Send path: lock, seq, idempotency, fan-out, offline notification. |
| 35-50 | Devices: push vs sync, cursors, connect-then-sync, client reordering and gap fill. |
| 50-62 | Receipts with watermarks, unread counts, group receipt strategy, typing, presence. |
| 62-75 | Edit/delete (tombstones), membership windows, blocking, edge cases. |
| 75-90 | Scaling: gateways, partitioned single writers, Cassandra, Kafka fan-out, E2E encryption. |

## 21. Project Structure and How to Run

```
chat-application/
├── src/main/java/com/lld/chat/
│   ├── ChatApplicationDemo.java
│   ├── client/   ChatClient (reference device: reorder, de-duplicate, gap fill, ack)
│   ├── event/    ServerEvent, ConversationEvent, MessagePosted, MessageEdited, MessageDeleted,
│   │             MemberJoined, MemberLeft, ReadReceipt, DeliveryReceipt, TypingIndicator
│   ├── id/       SnowflakeIdGenerator
│   ├── model/    User, Message, MessagePage, ConversationSummary, ConversationType, Role, ReceiptStatus, ChatSettings
│   └── service/  ChatService, Conversation, Membership, Device, EventSink, OfflineNotifier, SyncResult, ChatException
└── src/test/java/com/lld/chat/
    ├── support/MutableClock.java
    ├── ComponentsTest.java
    └── ChatServiceTest.java
```

```bash
mvn -pl chat-application test
mvn -q -pl chat-application compile exec:java
```
