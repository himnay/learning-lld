# <span style="color:hsl(339,80%,58%)">Chat Application: follow-up questions</span>

What an interviewer tends to ask after the explanation in [README.md](README.md). The last column of the first table names the test that shows the answer.

---

<a id="table-of-contents"></a>
## <a name="h-00-table-of-contents"><img src="images/icons/heading/FOLLOW-UPS/00-table-of-contents.svg" height="36" align="middle" alt="Table of contents"></a>

1. [Edge cases](#1-edge-cases)
2. [Design choices and their price](#2-design-choices-and-their-price)
3. [Questions and answers](#3-questions-and-answers)
4. [API and tables](#4-api-and-tables)

---

<a id="1-edge-cases"></a>
## 1. <a name="h-01-edge-cases"><img src="images/icons/heading/FOLLOW-UPS/01-edge-cases.svg" height="36" align="middle" alt="Edge cases"></a>

**Delivery**

<img src="images/tables/FOLLOW-UPS/edge-cases.webp" width="860" alt="Table: Edge cases (pushes arrive in the wrong order?, twenty retries of one send race each other?, a connection dies during a push?, the old connection closes after the new one opened?, someone logs in on a new …)">

<details><summary>Table as text (to search, copy and use the links)</summary>

<!-- title: Edge cases -->
| What if... | Then | Test |
|---|---|---|
| pushes arrive in the wrong order? | The client waits, fetches what is missing and applies each event once | `clientReordersLateEventsFillsGapsAndDropsDuplicates` |
| twenty retries of one send race each other? | One message; every retry gets it back | `concurrentRetriesOfOneSendCreateOneMessage` |
| a connection dies during a push? | It is dropped, a phone notification goes out, and the device catches up later | `brokenConnectionIsDroppedAndTheDeviceCatchesUpOnReconnect` |
| the old connection closes after the new one opened? | The new one stays | `lateCloseOfAnOldConnectionKeepsTheNewOne` |
| someone logs in on a new laptop? | It starts at the latest event and loads older messages with `history` when the user scrolls | `newDeviceStartsAtNowAndPagesBackThroughHistory` |
| new messages arrive while someone scrolls back? | Pages are cut by `seq`, not by offset, so they don't shift | the same test |

</details>

**Messages**

<img src="images/tables/FOLLOW-UPS/what-if-then-test.webp" width="860" alt="Table: What if..., Then, Test (a message was edited and then deleted?, an admin deletes spam days later?, a client reports an old or impossible read position?, a message is empty, or full of emoji?, a blocked person …)">

<details><summary>Table as text (to search, copy and use the links)</summary>

| What if... | Then | Test |
|---|---|---|
| a message was edited and then deleted? | The text of all its versions is gone from the log | `deletingAnEditedMessageAlsoScrubsItsEdits` |
| an admin deletes spam days later? | Allowed. The 48 hours apply to the sender | `groupAdminsCanDeleteAnyMessageWhileSendersHaveATimeLimit` |
| a client reports an old or impossible read position? | The old one is ignored; one that is too high is cut to the last `seq` | `readWatermarkOnlyMovesForwardAndClearsUnreadOnEveryDevice` |
| a message is empty, or full of emoji? | Empty is refused. The limit of 4,096 counts code points, so a simple emoji counts once | `rejectsInvalidMessagesAndOutsiders` |
| a blocked person writes? | They get a general error that doesn't mention the block | `blockingStopsDirectMessagesWithoutRevealingTheBlock` |
| someone types without a pause? | One typing signal every 3 seconds, sent only to connected devices and never stored | `typingIndicatorsAreThrottledAndNeverStored` |

</details>

**Groups**

<img src="images/tables/FOLLOW-UPS/what-if-then-test-2.webp" width="860" alt="Table: What if..., Then, Test (a new member wants to read old messages?, a member is removed?, that member is added again?, the last admin leaves?)">

<details><summary>Table as text (to search, copy and use the links)</summary>

| What if... | Then | Test |
|---|---|---|
| a new member wants to read old messages? | Each group decides. Unread counts start at the join either way | `newMembersSeeOldHistoryOnlyWhenTheGroupAllowsIt` |
| a member is removed? | They keep what they could read until then and get nothing new | `removedMembersStopReceivingButKeepHistoryUpToTheirRemoval` |
| that member is added again? | They start at the new join. If the group hides history, the time in between stays hidden | `rejoiningMemberSkipsWhatHappenedWhileAway` |
| the last admin leaves? | The member who joined first becomes admin | `whenTheLastAdminLeavesTheLongestStandingMemberIsPromoted` |

</details>

**What the model leaves out:** after a rejoin in a group that hides history, the server also hides what the member could read before they were removed, because a membership has only one visible range. Their old devices still have those messages.

<a id="2-design-choices-and-their-price"></a>
## 2. <a name="h-02-design-choices-and-their-price"><img src="images/icons/heading/FOLLOW-UPS/02-design-choices-and-their-price.svg" height="36" align="middle" alt="Design choices and their price"></a>

<img src="images/tables/FOLLOW-UPS/design-choices-and-their-price.webp" width="860" alt="Table: Design choices and their price (One log per conversation, with cursors, Push after unlocking, Rewrite log entries on edit and delete, Refuse a blocked sender with a general error, Group receipts on demand, …)">

<details><summary>Table as text (to search, copy and use the links)</summary>

<!-- title: Design choices and their price -->
| Choice | Instead of | Why | The price |
|---|---|---|---|
| One log per conversation, with cursors | an inbox per device with copies of each message | Each message is stored once, however many devices there are | `sync` looks at every conversation of the user |
| Push after unlocking | push in order under the lock | A slow connection stops nobody | The client needs a buffer and gap filling |
| Rewrite log entries on edit and delete | a log that never changes | Deleted text can't leak to a late device | No edit history. If moderators need one, keep it in a separate, restricted store |
| Refuse a blocked sender with a general error | accept the message and never deliver it | Simple | A determined sender can guess the reason |
| Group receipts on demand | send every receipt to every member | 200 members reading one message would cause 200 × 200 pushes | "Read by" takes one extra request |
| Online means "has a connection" | regular heartbeats | Exact inside one process | A crashed gateway needs heartbeats with a time limit |

</details>

`send` and `delete` cost one log entry plus a push per device, but an edit or a delete also walks from the message to the end of the log to rewrite older versions. `sync` costs the number of the user's conversations plus the events returned, and an unread count the number of events since the last read.

<a id="3-questions-and-answers"></a>
## 3. <a name="h-03-questions-and-answers"><img src="images/icons/heading/FOLLOW-UPS/03-questions-and-answers.svg" height="36" align="middle" alt="Questions and answers"></a>

**Which design patterns are in here?**

- **Facade:** apps talk only to `ChatService`; logs, cursors and connections stay behind it.
- **Observer:** each connected device registers an `EventSink` and is told about new events.
- **Event log:** a conversation is the list of what happened to it, which gives order, gap detection and sync.
- **Tombstone:** a deleted message keeps its place and loses its text.

**One lock per conversation: isn't that a bottleneck for a busy group?**
The lock covers a few checks and one append in memory, never a network call. With several servers, the single owner of a conversation is the limit. It can hand out a range of numbers for a whole batch, and a huge channel can be split into parts, each with its own numbers.

**Walk me through a phone that was offline for a week.**
It connects, then calls `sync`. For each conversation it gets up to 100 events after its cursor, applies them by `seq` and acknowledges them. It repeats that while `hasMore` is true. Messages pushed in the meantime may arrive twice, and the second copy is dropped.

**How does the server know that a message was delivered?**
The device acknowledges the highest number up to which it has everything. That moves the device's cursor and the member's delivered watermark, and in a direct chat the sender gets a `DeliveryReceipt`.

**What can watermarks not express?**
"Read 7 but not 6". Chats are read from top to bottom, so nobody needs it.

**Why did the global id need care with the clock?**
A server's clock can be set back. `SnowflakeIdGenerator` never follows it: it keeps counting from its last timestamp. The same rule helps when more than 4,096 ids are needed in one millisecond: it borrows the next one.

**How would you add replies and reactions?**
A reply is a field on the message that holds the `seq` it answers. A reaction is a new kind of `ConversationEvent`. Order, sync and cursors work without a change, and because the interface is sealed, the compiler lists every place that must handle the new event.

**How does end-to-end encryption change the design?**
The server stores text it can't read, encrypted for each device. Order, cursors and receipts stay the same, because they never look at the text. Search moves to the device, and deleting means dropping the encrypted text.

**How would you test ordering?**
Let 200 threads send at once and check that the numbers have no gap and that all devices show the same list. Then hand a client its events in the wrong order and check that it repairs them. Then break a connection in the middle of a push.

<a id="4-api-and-tables"></a>
## 4. <a name="h-04-api-and-tables"><img src="images/icons/heading/FOLLOW-UPS/04-api-and-tables.svg" height="36" align="middle" alt="API and tables"></a>

```text
WS     /connect                              the server pushes events
POST   /conversations                        {type, members, name, historyVisible}
POST   /conversations/{id}/messages          {clientMessageId, text}
PATCH  /conversations/{id}/messages/{seq}    {text}
DELETE /conversations/{id}/messages/{seq}
GET    /conversations/{id}/messages?before=123&limit=50
POST   /conversations/{id}/read              {upToSeq}
GET    /devices/{deviceId}/sync?limit=100
POST   /devices/{deviceId}/ack               {conversationId, upToSeq}
```

The log is one partition per conversation, sorted by `seq`. Very long conversations are split into buckets.

```sql
CREATE TABLE conversation_log (
    conversation_id text, bucket int, seq bigint,
    kind text, message_id bigint, sender_id text, client_message_id text,
    body blob, edited_at timestamp, deleted boolean,
    PRIMARY KEY ((conversation_id, bucket), seq)
) WITH CLUSTERING ORDER BY (seq DESC);

CREATE TABLE member_state (
    conversation_id text, user_id text, role text, joined_seq bigint,
    visible_from_seq bigint, left_seq bigint, read_up_to bigint, delivered_up_to bigint,
    PRIMARY KEY (conversation_id, user_id));

CREATE TABLE device_cursor (
    device_id text, conversation_id text, acked_seq bigint,
    PRIMARY KEY (device_id, conversation_id));

CREATE TABLE user_inbox (
    user_id text, last_activity timestamp, conversation_id text,
    PRIMARY KEY (user_id, last_activity, conversation_id)
) WITH CLUSTERING ORDER BY (last_activity DESC);
```

The index on `clientMessageId` can expire after a few days, since no phone retries for longer. Media goes straight from the device to object storage, and the message carries only a reference.
