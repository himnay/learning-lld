# <span style="color:hsl(201,80%,58%)">Chat Application</span>

Design the backend of a messenger: direct and group chats, several devices per user, and people who are offline half of the time.

**The design in one breath:** every conversation is a numbered list of events: 1, 2, 3, with no gaps. A lock per conversation hands out the numbers, so everyone agrees on the order. Each device remembers the last number it has seen. A repeated number is a duplicate, a skipped number means something is missing, and a device that was offline asks for everything after its number.

This page is the explanation you can give aloud. The questions that usually come next are in [FOLLOW-UPS.md](FOLLOW-UPS.md).

---

<a id="table-of-contents"></a>
## <a name="h-00-table-of-contents"><img src="images/icons/heading/README/00-table-of-contents.svg" height="36" align="middle" alt="Table of contents"></a>

1. [Requirements](#1-requirements)
2. [The main objects](#2-the-main-objects)
3. [The decisions that matter](#3-the-decisions-that-matter)
4. [How a message flows](#4-how-a-message-flows)
5. [When two users act at once](#5-when-two-users-act-at-once)
6. [What changes at scale](#6-what-changes-at-scale)
7. [Run it](#7-run-it)

---

<a id="1-requirements"></a>
## 1. <a name="h-01-requirements"><img src="images/icons/heading/README/01-requirements.svg" height="36" align="middle" alt="Requirements"></a>

The hard part of a chat is delivery, not the list of features. The system must guarantee:

- all devices show a conversation in the **same order**;
- no message is lost when a connection drops, and none appears twice when a phone retries;
- a phone that was offline for a week catches up;
- deleted text is never handed out again.

Around that, users can:

- open one direct chat per pair of people, and groups with admins (up to 256 members);
- edit a message for 15 minutes and delete it for everyone for 48 hours. A group admin can delete any message at any time;
- see ticks for delivered and read, unread counts, typing signals and who is online;
- mute a chat (no phone notifications) or block a person (no direct messages).

Order matters only inside one conversation. Nobody compares the order of messages in two different chats. Media, search and end-to-end encryption are out of scope here; [FOLLOW-UPS.md](FOLLOW-UPS.md#3-questions-and-answers) says how encryption would fit.

<a id="2-the-main-objects"></a>
## 2. <a name="h-02-the-main-objects"><img src="images/icons/heading/README/02-the-main-objects.svg" height="36" align="middle" alt="The main objects"></a>

```mermaid
classDiagram
    class ChatService {
        +send(senderId, conversationId, clientMessageId, text) Message
        +edit(userId, conversationId, seq, newText) Message
        +delete(userId, conversationId, seq) boolean
        +sync(userId, deviceId, limit) SyncResult
        +ack(userId, deviceId, conversationId, upToSeq)
        +markRead(userId, conversationId, upToSeq)
    }
    class Conversation {
        ReentrantLock lock
        -List~ConversationEvent~ log
        -Map readUpTo
        -Map deliveredUpTo
    }
    class Membership {
        Role role
        long visibleFromSeq
        long leftSeq
    }
    class Device {
        Map cursors
        AtomicReference~EventSink~ sink
    }
    class ConversationEvent {
        <<sealed>>
        seq() long
    }
    class EventSink {
        <<interface>>
        +push(event)
    }
    ChatService *-- Conversation
    ChatService *-- Device
    Conversation *-- Membership
    Conversation *-- ConversationEvent
    Device --> EventSink
    EventSink <|.. ChatClient
```

- `Conversation` holds the **log**, its members and its lock. A log entry is a `ConversationEvent`: `MessagePosted`, `MessageEdited`, `MessageDeleted`, `MemberJoined` or `MemberLeft`. Its place in the log is its sequence number, `seq`.
- `Membership` says which part of the log a person may read: from `visibleFromSeq` to the moment they left.
- `Device` is one phone or laptop. Its **cursor** is the highest `seq` it has confirmed in each conversation, and its `EventSink` is the open connection (a WebSocket in real life).
- `ChatService` checks the rules and connects all of this.
- `ChatClient` plays the phone. It is part of the design, because half of the delivery logic lives there.

<a id="3-the-decisions-that-matter"></a>
## 3. <a name="h-03-the-decisions-that-matter"><img src="images/icons/heading/README/03-the-decisions-that-matter.svg" height="36" align="middle" alt="The decisions that matter"></a>

### Order by a number, not by time

Clocks disagree, and two messages can share a millisecond. So the server gives each event the next number of its conversation, and devices sort by that number only.

Because the numbers have no gaps, they do more than sort. A device that has 54 and receives 57 knows that exactly 55 and 56 are missing. With timestamps it would never notice.

A message also has a global `id` from `SnowflakeIdGenerator`, made of time, server number and a counter. It is useful as a key in other systems, such as a search index, but it doesn't decide the order.

### Deliver at least once, and let the device tidy up

The server doesn't try to deliver exactly once and in order, because no network can promise that. It pushes, and both ends make repeats harmless:

- **Sending.** The phone invents a `clientMessageId` before its first try and uses it again for every retry. If the server has seen that id from this sender, it returns the stored message instead of posting another one.
- **Receiving.** `ChatClient` applies events strictly by `seq`. It drops a number it has already applied, keeps an early one in a buffer, and fetches a missing range with `eventsAfter`.
- **Catching up.** After a reconnect, `sync` returns everything after the device's cursor, page by page. `ack` moves the cursor forward.

A device connects first and syncs second. The other way round, a message sent between the two steps would be missed.

### Two numbers instead of a tick per message

Each member has two watermarks per conversation: delivered up to, and read up to. Whether Bob has read message 42 is then a comparison: is his read watermark at least 42? A watermark only moves forward, so repeats and late updates do no harm. A status per message and member would cost a write for each pair.

<a id="4-how-a-message-flows"></a>
## 4. <a name="h-04-how-a-message-flows"><img src="images/icons/heading/README/04-how-a-message-flows.svg" height="36" align="middle" alt="How a message flows"></a>

Alice writes to Bob, who has a phone and a laptop.

```mermaid
sequenceDiagram
    participant A as Alice's phone
    participant S as ChatService
    participant C as Conversation
    participant P as Bob's phone
    participant L as Bob's laptop
    A->>S: send(clientMessageId "a-17", "Hi")
    rect rgb(238, 242, 255)
        Note over S,C: under the conversation lock
        S->>C: member? id seen? blocked?
        S->>C: append MessagePosted as seq 42
    end
    S->>P: push MessagePosted 42
    P->>S: ack 42
    S->>A: DeliveryReceipt up to 42
    S->>L: push MessagePosted 42
    S-->>A: Message with seq 42
    P->>S: markRead 42
    S->>A: ReadReceipt up to 42
    S->>L: ReadReceipt up to 42
```

- Alice's own devices get the pushed message as well; the diagram leaves that out.
- The laptop gets the read receipt too, so its unread badge disappears.
- If no device of Bob's can be reached, `OfflineNotifier` sends a phone notification, unless he muted the chat. The message waits in the log.
- In a group, receipts go only to the reader's own devices. The list "read by" is worked out from the watermarks when someone opens it.

Editing and deleting add an event of their own, so connected devices update what they show. They also rewrite the old entries: every copy of the text in the log is replaced by the new text, or removed. A device that syncs later never receives what was deleted.

<a id="5-when-two-users-act-at-once"></a>
## 5. <a name="h-05-when-two-users-act-at-once"><img src="images/icons/heading/README/05-when-two-users-act-at-once.svg" height="36" align="middle" alt="When two users act at once"></a>

- **Two people send at the same moment.** Whoever gets the conversation's lock first gets the lower number. Which one is "really" first doesn't matter; that everyone sees the same order does.
- **A phone retries while its first try is still running.** Checking the `clientMessageId` and adding to the log happen under the same lock, so only one message is stored.
- **Two pushes overtake each other.** Pushing happens after the lock is released, because one slow connection must not stop the whole chat. The device puts the events back in order.
- **Two people open a chat with each other at once.** `computeIfAbsent` on the sorted pair of user ids creates one conversation.
- **A phone moves from wifi to mobile data.** The server may notice the dead wifi connection only after the new one is open. `disconnect` ends only the connection it is given (compare-and-set), so the new one stays.
- **Deadlock.** No conversation lock is held during a push. A device may answer a push by calling the service straight away.

`concurrentSendersGetOneTotalOrderThatEveryDeviceAppliesIdentically` proves the main point: 200 virtual threads send as three people, and four devices end with the same list, without a gap.

<a id="6-what-changes-at-scale"></a>
## 6. <a name="h-06-what-changes-at-scale"><img src="images/icons/heading/README/06-what-changes-at-scale.svg" height="36" align="middle" alt="What changes at scale"></a>

- **Connections** live in gateway servers. A shared registry, for example Redis, knows which gateway holds which device.
- **The conversation lock** becomes one owner per conversation: conversations are spread over servers by id, and only the owner hands out numbers. A compare-and-set on "last number" in the database also works.
- **The log** goes into a store partitioned by conversation and sorted by `seq`, such as Cassandra. [FOLLOW-UPS.md](FOLLOW-UPS.md#4-api-and-tables) has the tables.
- **Pushing** moves to workers behind a queue, so that `send` only waits until the message is stored.
- **Very large channels** stop pushing each message. Devices fetch the log when someone opens the channel.
- **Unread counts** are stored per member instead of being counted from the log each time.

<a id="7-run-it"></a>
## 7. <a name="h-07-run-it"><img src="images/icons/heading/README/07-run-it.svg" height="36" align="middle" alt="Run it"></a>

From the repository root:

```bash
mvn -pl chat-application verify                      # build and test
mvn -q -pl chat-application compile exec:java        # demo: retry, offline sync, edit, delete, 300 messages at once
```

Start reading at `ChatService.send()`, then `ChatClient.receive()`. In an interview, those two methods are the ones to write.
