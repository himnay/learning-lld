# Social Media Platform

> Design a social media platform. Users follow each other, post short text, reply, repost and like, and read a home feed of what the accounts they follow posted, newest first or ranked. Accounts can be private, posts can be limited to followers or to close friends, and users can block or mute each other. The platform shows trending hashtags and notifies users of follows, likes, reposts, replies and mentions.

A social network looks like a list of posts. The hard parts are elsewhere:
- **Fan-out.** A post must reach every follower's feed. Writing it into each follower's timeline makes reads cheap, but an account with 50 million followers would cost 50 million writes per post. Reading every followee's posts when the feed is opened makes writes cheap, but a user who follows 2,000 accounts would merge 2,000 lists on every refresh. Real systems do both.
- **Derived data goes stale.** A timeline is a copy of who followed whom when the post was written. Unfollows, blocks, a switch to private, a deleted post and an author crossing the celebrity threshold all change the truth after the copies were made.
- **Freshness.** An author expects to see their own post at once, even when delivering it to followers takes seconds.
- **Paging.** New posts arrive at the top while a user scrolls, and a ranked feed reorders as likes come in. Pages must never repeat or skip.
- **Privacy.** Private accounts, followers-only and close-friends audiences, blocks that work both ways, a public reply under a followers-only post, a repost that would carry a private post to strangers, and error messages that must not reveal whether a hidden post exists.
- **Trending.** What is rising, not what is always big; counted in bounded memory over a sliding window; one user posting a tag a hundred times is one vote; private posts must not leak into public trends.
- **Notifications.** "@ann, @bob and 12 others liked your post" instead of 14 lines; like, unlike, like again must not notify three times; blocked and muted accounts stay silent.
- **Ids.** Unique across servers without a central counter, sortable by time so that "newer than X" is a range scan, and safe when a server's clock steps back.

This module models all of it in memory:
- Snowflake ids: 41 bits of time, 10 of worker and 12 of sequence, borrowing the next millisecond on overflow and riding out small clock steps back.
- A follow graph with requests, approvals, blocks, mutes, close friends, follower removal, privacy switches, paging by handle and celebrity status with hysteresis, changed under per-pair locks taken in a fixed order.
- Posts, replies and reposts: idempotency keys, a GCRA rate limit, Unicode-aware length, hashtag and mention parsing, who-can-reply set by the conversation's root, edits for 30 minutes (at most five, every version kept), tombstone deletes, and conversations that keep their shape.
- Hybrid fan-out: ordinary posts pushed by a planner and delivery batches, celebrity posts pulled at read time, each post recording how it was distributed so nothing is lost when an author crosses the threshold, inactive followers skipped and rebuilt by a k-way merge when they return, backfill on follow and purge on unfollow.
- Feeds: "latest" with id cursors, the author's own posts merged in (read-your-writes), the "follows both" rule for replies, one line per reposted post, a scan budget and a new-posts count; "top" with engagement, affinity and freshness, a diversity pass and frozen sessions that expire; profiles.
- One visibility policy, evaluated when content is read, behind every reader.
- Trending by velocity against a baseline: a ring of time buckets, each with a Bloom filter (one vote per user), a Count-Min sketch (counts) and candidate tags; public posts only.
- Notifications grouped while unread, deduplicated, taken back on unlike or unfollow before they are read, and filtered by blocks, mutes and deletions when read.
- Listeners isolated from each other, with dead letters, and a `check()` that recomputes every invariant: follows both ways, counts, blocks, requests, close friends, celebrity flags, reply counts, the repost index, timelines and notification groups.

---

## Table of Contents

1. [Problem Statement](#1-problem-statement)
2. [Clarifying Questions](#2-clarifying-questions)
3. [Requirements](#3-requirements)
4. [Use Case Diagram](#4-use-case-diagram)
5. [Core Entities](#5-core-entities)
6. [Class Diagram](#6-class-diagram)
7. [Sequence Diagram: Publishing a Post](#7-sequence-diagram-publishing-a-post)
8. [Sequence Diagram: Reading the Home Feed](#8-sequence-diagram-reading-the-home-feed)
9. [Sequence Diagram: An Unfollow Racing a Fan-out](#9-sequence-diagram-an-unfollow-racing-a-fan-out)
10. [Sequence Diagram: A Like Becomes a Grouped Notification](#10-sequence-diagram-a-like-becomes-a-grouped-notification)
11. [State Machine Diagrams](#11-state-machine-diagrams)
12. [Activity Diagram: The Read-Time Checks](#12-activity-diagram-the-read-time-checks)
13. [Ids in Detail](#13-ids-in-detail)
14. [The Follow Graph in Detail](#14-the-follow-graph-in-detail)
15. [Posts in Detail](#15-posts-in-detail)
16. [Fan-out and Timelines in Detail](#16-fan-out-and-timelines-in-detail)
17. [Feeds and Ranking in Detail](#17-feeds-and-ranking-in-detail)
18. [Privacy in Detail](#18-privacy-in-detail)
19. [Trending in Detail](#19-trending-in-detail)
20. [Notifications in Detail](#20-notifications-in-detail)
21. [Data Flow Diagram](#21-data-flow-diagram)
22. [Design Patterns, Principles and Best Practices](#22-design-patterns-principles-and-best-practices)
23. [Concurrency and Thread Safety](#23-concurrency-and-thread-safety)
24. [Edge Cases and Cross-Questions](#24-edge-cases-and-cross-questions)
25. [Scaling to Production](#25-scaling-to-production)
26. [Design Decisions and Trade-offs](#26-design-decisions-and-trade-offs)
27. [Interview Q&A](#27-interview-qa)
    - [Q1. Push or pull: how do you choose?](#q1-push-or-pull-how-do-you-choose)
    - [Q2. Why record `pulled` on each post instead of asking whether the author is a celebrity?](#q2-why-record-pulled-on-each-post-instead-of-asking-whether-the-author-is-a-celebrity)
    - [Q3. How does an author see their own post before the fan-out finishes?](#q3-how-does-an-author-see-their-own-post-before-the-fan-out-finishes)
    - [Q4. Someone unfollows while a fan-out is in flight. Can they see the post?](#q4-someone-unfollows-while-a-fan-out-is-in-flight-can-they-see-the-post)
    - [Q5. What happens to users who have not opened the app for months?](#q5-what-happens-to-users-who-have-not-opened-the-app-for-months)
    - [Q6. A worker crashes in the middle of a fan-out. What happens?](#q6-a-worker-crashes-in-the-middle-of-a-fan-out-what-happens)
    - [Q7. How do you page a feed that changes while the user scrolls?](#q7-how-do-you-page-a-feed-that-changes-while-the-user-scrolls)
    - [Q8. Why do timelines hold ids instead of posts?](#q8-why-do-timelines-hold-ids-instead-of-posts)
    - [Q9. A user follows 3,000 celebrities. What happens on each read?](#q9-a-user-follows-3000-celebrities-what-happens-on-each-read)
    - [Q10. A celebrity with 50 million followers posts. Walk through the load.](#q10-a-celebrity-with-50-million-followers-posts-walk-through-the-load)
    - [Q11. Why are replies hidden unless you follow both accounts?](#q11-why-are-replies-hidden-unless-you-follow-both-accounts)
    - [Q12. How is the top feed ranked?](#q12-how-is-the-top-feed-ranked)
    - [Q13. Why freeze a ranked session instead of re-ranking each page?](#q13-why-freeze-a-ranked-session-instead-of-re-ranking-each-page)
    - [Q14. How would you move to a learned ranking model?](#q14-how-would-you-move-to-a-learned-ranking-model)
    - [Q15. Where is privacy enforced, and why when reading?](#q15-where-is-privacy-enforced-and-why-when-reading)
    - [Q16. How do you avoid leaking that a hidden post exists?](#q16-how-do-you-avoid-leaking-that-a-hidden-post-exists)
    - [Q17. Why can't private or followers-only posts be reposted?](#q17-why-cant-private-or-followers-only-posts-be-reposted)
    - [Q18. A public reply under a followers-only post: who sees it?](#q18-a-public-reply-under-a-followers-only-post-who-sees-it)
    - [Q19. How do blocks interact with follows, timelines and notifications?](#q19-how-do-blocks-interact-with-follows-timelines-and-notifications)
    - [Q20. How do you avoid deadlocks when two users act on each other at once?](#q20-how-do-you-avoid-deadlocks-when-two-users-act-on-each-other-at-once)
    - [Q21. Why hysteresis on the celebrity threshold?](#q21-why-hysteresis-on-the-celebrity-threshold)
    - [Q22. Why Snowflake ids, and what if the clock goes backwards?](#q22-why-snowflake-ids-and-what-if-the-clock-goes-backwards)
    - [Q23. How do you make posting idempotent?](#q23-how-do-you-make-posting-idempotent)
    - [Q24. How does the rate limiter work, and why GCRA?](#q24-how-does-the-rate-limiter-work-and-why-gcra)
    - [Q25. How do edits and deletes reach every feed?](#q25-how-do-edits-and-deletes-reach-every-feed)
    - [Q26. How do you count 280 characters?](#q26-how-do-you-count-280-characters)
    - [Q27. How do you find trending tags without counting every tag exactly?](#q27-how-do-you-find-trending-tags-without-counting-every-tag-exactly)
    - [Q28. Why velocity instead of raw counts?](#q28-why-velocity-instead-of-raw-counts)
    - [Q29. How do you stop one user, or a bot army, from pushing a tag?](#q29-how-do-you-stop-one-user-or-a-bot-army-from-pushing-a-tag)
    - [Q30. How would you shard trending, and what about regions?](#q30-how-would-you-shard-trending-and-what-about-regions)
    - [Q31. How does notification grouping work, and what about like spam?](#q31-how-does-notification-grouping-work-and-what-about-like-spam)
    - [Q32. A listener fails. What happens to the post?](#q32-a-listener-fails-what-happens-to-the-post)
    - [Q33. How would you delete an account?](#q33-how-would-you-delete-an-account)
    - [Q34. How would you add search?](#q34-how-would-you-add-search)
    - [Q35. How would you run this in several regions?](#q35-how-would-you-run-this-in-several-regions)
    - [Q36. How do you know the system is correct?](#q36-how-do-you-know-the-system-is-correct)
    - [Q37. How would you add direct messages, media, stories, ads and moderation?](#q37-how-would-you-add-direct-messages-media-stories-ads-and-moderation)
28. [Complexity](#28-complexity)
29. [Interview Plan (60-90 min)](#29-interview-plan-60-90-min)
30. [Project Structure and How to Run](#30-project-structure-and-how-to-run)

---

## 1. Problem Statement

Design the core of a social network such as a microblogging service:

1. Users register with a unique handle, follow and unfollow each other, and may make their account private, in which case a follow is a request the owner approves.
2. Users post short text (up to 280 characters) with hashtags and mentions, reply to posts (forming conversations), repost and like others' posts, edit their posts for a short while, and delete them.
3. Each user has a home feed of posts by the accounts they follow, newest first or ranked, that pages without repeats, and a profile listing their own posts.
4. Posts can be public, for followers only or for a close-friends list. Users can block (no contact either way) or mute (hide silently) other accounts.
5. The platform shows trending hashtags.
6. Users are notified of new followers, follow requests, likes, reposts, replies and mentions.
7. The design must scale to accounts with tens of millions of followers and to users who follow thousands of accounts, and must be safe under concurrent use.

## 2. Clarifying Questions

| Question | Assumption |
|---|---|
| Directed or mutual follows? | Directed, as on a microblog: following someone does not make them follow you. Close friends are a list chosen from one's followers. |
| Handles? | 3 to 15 letters, digits or underscores, case-insensitive (`@Ann` is `ann`), unique and never changed. |
| Post length? | 280 code points after Unicode NFC normalisation: an emoji counts once, and an accented letter typed as two code points counts once. |
| Hashtags and mentions? | A `#` or `@` at the start of the text or after a character that cannot belong to a word, so URLs, HTML entities and email addresses do not count. A hashtag needs a letter (`#2026` is not one) and is case-folded. Mentions count only for registered handles. |
| Feed order? | Two feeds: "latest" (newest first) and "top" (ranked by engagement, affinity and freshness, with a diversity rule). |
| Celebrity threshold? | 10,000 followers in production settings (4 in tests). An account stays a celebrity until it drops below half the threshold. |
| How fresh must feeds be? | Authors see their own posts at once. Followers see a post once its fan-out has run, seconds in production. |
| Timeline size? | The newest 800 entries per user. The home feed ends there; profiles go back further. |
| Inactive users? | After 30 days without activity a user gets no pushed posts; their timeline is rebuilt on their next read. |
| Replies in the home feed? | Only when the reader also follows the account replied to; half a conversation makes no sense. |
| Reposts? | One per user per post; reposting a repost reposts the original. Only public posts of public accounts can be reposted. |
| Who can reply? | Set by a conversation's root post: everyone, the accounts its author follows, or the accounts it mentions. |
| Edits? | For 30 minutes after posting, at most 5 times. Every version is kept; the newest is shown everywhere. |
| Deletes? | The post becomes a tombstone: it leaves every feed, its reposts go with it, and its conversation keeps a placeholder where it was. |
| Privacy changes? | Apply to old posts at once, because visibility is checked when content is read. |
| Trending? | Hashtags whose use in the last hour is well above what the six hours before predict, counted once per user per hour, from public posts of public accounts only. |
| Notifications? | Likes, reposts and follows are grouped while unread. Nobody is notified of their own actions, or by an account they block, are blocked by or mute. |
| Rate limits? | 10 posts at once, then one more every 30 seconds; replies and reposts count as posts. A retry with the same idempotency key costs nothing. |
| Out of scope | Direct messages, media, search, stories, ads, moderation queues, account deletion and multiple regions. Discussed in the Q&A. |

## 3. Requirements

**Functional**
- Accounts: register; switch between private and public; track activity.
- Graph: follow (or request), approve, deny, cancel, unfollow, remove a follower, block, unblock, mute, unmute, close friends; follower pages; counts; celebrity status.
- Posts: publish with an audience, a reply policy and an optional idempotency key; reply; repost and undo; like and unlike; edit; delete; view a post; view a conversation.
- Feeds: latest (cursor pages), top (ranked sessions), profiles, a count of new posts.
- Trending: record hashtag use; list the top rising tags.
- Notifications: inbox, unread count, mark all read.
- A `check()` on every service, and dead letters for events a listener failed on.

**Non-functional**
- **Never show readers what they may not see**, whatever races between posts, fan-outs and privacy changes.
- **Cheap writes for celebrities**: a post by an account with millions of followers is one write.
- **Cheap reads for heavy followers**: a read merges one timeline, one outbox and the outboxes of the celebrities followed, never every followee's.
- **Read-your-writes** for authors; **eventual consistency** (seconds) for followers.
- **Stable pages**: no repeats or skips while posts arrive or scores change.
- **Idempotent writes**: retried posts, reposts, likes and fan-out deliveries never duplicate anything.
- **Bounded memory** for timelines, notifications and trending.
- **No deadlocks**: one lock order, and listeners are called with no lock held.

## 4. Use Case Diagram

```mermaid
flowchart LR
    user(("User"))
    owner(("Private account owner"))
    workers(("Fan-out workers"))
    clock(("Clock"))

    subgraph platform["Social media platform"]
        uc1["Register, go private or public"]
        uc2["Follow, unfollow, block, mute"]
        uc3["Approve or deny follow requests"]
        uc4["Post, reply, repost, like"]
        uc5["Edit or delete a post"]
        uc6["Read the latest and top feeds"]
        uc7["Read a profile or a conversation"]
        uc8["See trending hashtags"]
        uc9["Read notifications"]
        uc10["Deliver posts to timelines"]
        uc11["Rebuild a returning user's timeline"]
        uc12["Expire sessions and trend buckets"]
    end

    user --> uc1 & uc2 & uc4 & uc5 & uc6 & uc7 & uc8 & uc9
    owner --> uc3
    workers --> uc10 & uc11
    clock --> uc12
    uc4 -. "queues" .-> uc10
    uc6 -. "may trigger" .-> uc11
```

## 5. Core Entities

| Entity | What it is |
|---|---|
| `User` | Handle (the id), display name and join time; the service also keeps when the user was last active. |
| Graph node | One user's followers, follows, incoming and outgoing requests, blocks both ways, mutes, close friends, counts, private flag and celebrity flag. |
| `Post` | Id, author, kind (original, reply, repost), parent and root for a reply, the original for a repost, audience, reply policy, creation time, whether it was pulled, its versions, a deleted flag, likers, reposters and replies. |
| `Post.Version` | The text, hashtags, mentions and time of one version. |
| `Draft` | What a user asks to publish: author, text, audience, reply policy, idempotency key and parent. |
| Outbox | Every post of one author, newest first. The pulled outbox holds only the posts that were not pushed. |
| `Timeline` | One user's home timeline: up to 800 post ids, newest first, and a stale flag. |
| `FeedItem`, `FeedPage` | One entry as shown (the post, who reposted it, its sort key) and one page with its cursor. |
| Session | A frozen ranked order of entry ids for one reader, with an expiry. |
| `PostView`, `ThreadLine` | A post as a reader sees it now, and one line of a conversation (or a placeholder). |
| Trend bucket | One time bucket's Bloom filter of (user, tag) pairs, Count-Min sketch of tags, and candidate tags. |
| `Trend` | A hashtag with its mentions, expected mentions and velocity. |
| `Notification` | Type, post, actors (newest first), text, read flag and time. |

## 6. Class Diagram

```mermaid
classDiagram
    class SocialPlatform {
        +users UserService
        +graph SocialGraph
        +store PostStore
        +visibility Visibility
        +posts PostService
        +feed FeedService
        +trends TrendingService
        +notifications NotificationService
        +check() List
    }
    class UserService {
        +register(handle, name) User
        +touch(handle)
        +inactive(handle, after) boolean
    }
    class SocialGraph {
        -nodes Map
        +follow(a, b) FollowResult
        +approve(owner, requester)
        +unfollow(a, b) boolean
        +block(a, b)
        +mute(a, b) boolean
        +addCloseFriend(owner, friend)
        +setPrivate(owner, flag)
        +isCelebrity(handle) boolean
        +check() List
    }
    class GraphListener {
        <<interface>>
        +followed(follower, followee)
        +accepted(requester, owner)
        +unfollowed(follower, followee)
        +requested(requester, owner)
        +blocked(blocker, blocked)
    }
    class PostService {
        -keys Map
        -limiter RateLimiter
        +publish(draft) Post
        +repost(user, id) Post
        +like(user, id) boolean
        +edit(author, id, text) Post
        +delete(author, id) boolean
        +thread(viewer, id) List
        +check() List
    }
    class PostListener {
        <<interface>>
        +published(post)
        +edited(post, newlyMentioned)
        +deleted(post)
        +liked(user, post)
        +unliked(user, post)
    }
    class Post {
        +id long
        +author String
        +kind Kind
        +audience Audience
        +pulled boolean
        +versions List
        +deleted boolean
    }
    class PostStore {
        +outbox(author) NavigableMap
        +pulledOutbox(author) NavigableMap
        +pulledAuthors() Set
        +repostId(user, original) Long
    }
    class Visibility {
        +canSee(viewer, post) boolean
        +canSeeAccount(viewer, author) boolean
        +canRepost(user, post) boolean
        +canReply(user, parent) boolean
    }
    class FeedService {
        -timelines Map
        -sessions Map
        +latest(reader, cursor, limit) FeedPage
        +top(reader, cursor, limit) FeedPage
        +profile(viewer, author, cursor, limit) FeedPage
        +newSince(reader, id) int
    }
    class Timeline {
        -ids TreeSet
        -stale boolean
        +add(id)
        +newestBelow(bound) Iterator
    }
    class KWayMerge
    class Ranker
    class TrendListener
    class TrendingService {
        -ring List
        +record(user, tags, at) int
        +trending(k) List
    }
    class BloomFilter
    class CountMinSketch
    class NotificationService {
        -inboxes Map
        +inbox(user, limit) List
        +unreadCount(user) int
        +markAllRead(user)
    }
    class Snowflake {
        +next() long
        +timeOf(id) Instant
    }

    SocialPlatform --> UserService
    SocialPlatform --> SocialGraph
    SocialPlatform --> PostService
    SocialPlatform --> FeedService
    SocialPlatform --> TrendingService
    SocialPlatform --> NotificationService
    PostService --> PostStore
    PostService --> Visibility
    PostService --> Snowflake
    PostService ..> PostListener : notifies
    SocialGraph ..> GraphListener : notifies
    FeedService ..|> PostListener
    FeedService ..|> GraphListener
    NotificationService ..|> PostListener
    NotificationService ..|> GraphListener
    TrendListener ..|> PostListener
    TrendListener --> TrendingService
    FeedService --> Timeline
    FeedService --> KWayMerge
    FeedService --> Ranker
    FeedService --> Visibility
    TrendingService --> BloomFilter
    TrendingService --> CountMinSketch
    PostStore --> Post
    Visibility --> SocialGraph
```

## 7. Sequence Diagram: Publishing a Post

Ann is an ordinary account; her client retries with idempotency key `k1`.

```mermaid
sequenceDiagram
    actor Ann
    participant PS as PostService
    participant RL as RateLimiter
    participant ID as Snowflake
    participant ST as PostStore
    participant FS as FeedService
    participant Q as Fan-out executor
    participant TR as TrendListener
    participant NS as NotificationService

    Ann->>PS: publish(draft, key k1)
    PS->>PS: clean the text, check the reply policy
    Note over PS: Ann's write lock from here
    PS->>PS: k1 used in the last 24 h? Same content returns that post
    PS->>RL: acquire(ann)
    RL-->>PS: no wait
    PS->>ID: next()
    ID-->>PS: id = time, worker, sequence
    PS->>ST: add(post, pulled = Ann is a celebrity now)
    Note over PS: lock released, listeners run
    PS->>FS: published(post)
    FS->>Q: plan(post)
    PS->>TR: published(post)
    TR->>TR: public post of a public account? Count its tags
    PS->>NS: published(post)
    NS->>NS: tell mentioned users who may see it
    PS-->>Ann: the post, already in Ann's feed through her outbox
    Q->>Q: page through Ann's followers, one delivery task per 1,000
    loop each delivery task
        Q->>FS: deliver(post, batch)
        FS->>FS: inactive follower? Mark the timeline stale. Otherwise add the id
    end
```

A celebrity's post stops after `PostStore.add`: it lands in the author's pulled outbox and the fan-out executor is never called.

## 8. Sequence Diagram: Reading the Home Feed

```mermaid
sequenceDiagram
    actor Bob
    participant FS as FeedService
    participant TL as Bob's timeline
    participant ST as PostStore
    participant GR as SocialGraph
    participant VI as Visibility

    Bob->>FS: latest(bob, cursor, 20)
    FS->>FS: mark Bob active
    opt Bob's timeline is stale (pushes skipped him while he was away)
        FS->>ST: pushed outboxes of everyone Bob follows
        FS->>TL: add their k-way merge, up to capacity
    end
    FS->>GR: which accounts Bob follows have pulled posts?
    FS->>FS: k-way merge of timeline, Bob's outbox and those pulled outboxes, below the cursor
    loop until 20 items, or 400 entries scanned
        FS->>ST: get(next entry)
        FS->>GR: Bob still follows its source and has not muted it?
        FS->>VI: canSee(bob, entry)
        FS->>GR: a reply? Bob also follows the account replied to?
        FS->>FS: skip a post already shown on this page through another repost
    end
    FS-->>Bob: items and cursor L + last id scanned
```

## 9. Sequence Diagram: An Unfollow Racing a Fan-out

Timelines are hints; the read-time checks are the truth.

```mermaid
sequenceDiagram
    participant W as Fan-out worker
    participant GR as SocialGraph
    participant FS as FeedService
    participant TL as Cy's timeline
    actor Cy

    W->>GR: plan Ann's post: followers include Cy
    W->>W: queue a delivery for bob and cy
    Cy->>GR: unfollow(cy, ann)
    GR->>FS: unfollowed(cy, ann)
    FS->>TL: purge Ann's entries, none yet
    W->>TL: deliver: add Ann's post
    Note over TL: a stale entry is back
    Cy->>FS: latest(cy)
    FS->>GR: follows(cy, ann)?
    GR-->>FS: no
    FS-->>Cy: page without Ann's post
```

## 10. Sequence Diagram: A Like Becomes a Grouped Notification

```mermaid
sequenceDiagram
    actor Dee
    participant PS as PostService
    participant NS as NotificationService
    participant IN as Ann's inbox
    actor Ann

    Dee->>PS: like(dee, post)
    PS->>PS: likers.add(dee) is new
    PS->>NS: liked(dee, post)
    NS->>NS: not Ann herself, no block either way, not muted
    alt Dee's like is still recorded (liked, Ann read it, unliked, liked again)
        NS-->>NS: nothing new
    else an unread LIKE group for this post exists
        NS->>IN: put Dee first and move the group to the top
    else
        NS->>IN: a new notification
    end
    Dee->>PS: unlike(dee, post)
    PS->>NS: unliked(dee, post)
    NS->>IN: if the group is unread, take Dee out and forget the like
    Ann->>NS: inbox(ann)
    NS->>IN: copy the notes
    NS->>NS: drop actors Ann blocks, is blocked by or mutes, and deleted posts
    NS-->>Ann: @gil, @fern and @eli liked your post
```

## 11. State Machine Diagrams

### A relationship, seen from A towards B

```mermaid
stateDiagram-v2
    [*] --> None
    None --> Following: A follows, B is public
    None --> Requested: A follows, B is private
    Requested --> Following: B approves, or B goes public
    Requested --> None: B denies, A cancels or unfollows
    Following --> None: A unfollows, or B removes A
    None --> Blocked: either blocks the other
    Requested --> Blocked: either blocks the other
    Following --> Blocked: either blocks the other
    Blocked --> None: unblocked, nothing restored
```

A mute is not a state of the relationship: it is one-way, silent, and changes nothing on B's side.

### How an account's posts are distributed

```mermaid
stateDiagram-v2
    [*] --> Ordinary
    Ordinary --> Celebrity: followers reach celebrityAt
    Celebrity --> Ordinary: followers fall below half of celebrityAt
    note right of Celebrity: new posts are pulled, posts pushed before stay pushed
```

### A post

```mermaid
stateDiagram-v2
    [*] --> Live: published
    Live --> Live: edited, within 30 minutes and at most 5 times
    Live --> Deleted: the author deletes it
    note right of Deleted: a tombstone, kept so conversations keep their shape
```

### A notification

```mermaid
stateDiagram-v2
    [*] --> Unread: first actor
    Unread --> Unread: another actor joins the group
    Unread --> Retracted: its last actor unlikes, undoes the repost or unfollows
    Unread --> Read: the owner marks all read
    Unread --> Dropped: more than 200 newer notifications
    Read --> Dropped: more than 200 newer notifications
    Retracted --> [*]
    Dropped --> [*]
```

Hiding is not a state: blocks, mutes and deletions filter notifications each time the inbox is read, so an unblock or unmute brings them back.

### A home timeline

```mermaid
stateDiagram-v2
    [*] --> Fresh
    Fresh --> Stale: a push skipped its inactive owner
    Stale --> Fresh: the owner reads, and a k-way merge rebuilds it
```

## 12. Activity Diagram: The Read-Time Checks

Every entry of every feed page passes through these checks, whichever way it reached the reader.

```mermaid
flowchart TD
    next(["Next entry from the k-way merge"]) --> exists{"Exists and not deleted?"}
    exists -- no --> skip["Skip it"]
    exists -- yes --> own{"Written by the reader?"}
    own -- no --> follows{"Reader still follows its source and has not muted it?"}
    follows -- no --> skip
    follows -- yes --> visible{"Visibility.canSee: blocks, private account, audience, the root's audience"}
    own -- yes --> visible
    visible -- no --> skip
    visible -- yes --> mutedOriginal{"A repost of an author the reader muted?"}
    mutedOriginal -- yes --> skip
    mutedOriginal -- no --> reply{"Someone else's reply to an account the reader does not follow?"}
    reply -- yes --> skip
    reply -- no --> dup{"Its original already on this page?"}
    dup -- yes --> skip
    dup -- no --> show["Show it, credited to the reposter if it is a repost"]
    skip --> budget{"Page full, or 20 entries per item scanned?"}
    show --> budget
    budget -- no --> next
    budget -- yes --> page(["Return the page and a cursor"])
```

## 13. Ids in Detail

Every post id is a 64-bit Snowflake id:

| Bits | Field | Range |
|---|---|---|
| 1 | Sign, always 0 | Ids are positive `long`s |
| 41 | Milliseconds since 2026-01-01T00:00Z | About 69 years, to late 2095 |
| 10 | Worker id | 1,024 servers |
| 12 | Sequence within the millisecond | 4,096 ids per millisecond per worker |

- **Why this shape.** Each server makes ids alone, with no database sequence to contend on or fail. Ids sort by creation time, so the id is both the key and the clock: timelines are sorted sets of ids, cursors are ids, and "everything since 09:00" is a range scan from `Snowflake.firstIdAt(09:00)`. A UUID v4 is not sortable; a UUID v7 is, but takes twice the space in every timeline.
- **Ordering.** Ids from one worker are strictly increasing. Ids from two workers in the same millisecond are ordered by worker id, not by which came first. A feed does not need more than that.
- **Sequence overflow.** When a millisecond's 4,096 ids run out, the generator borrows the next millisecond instead of spinning until the clock moves. Under a long burst the ids run slightly ahead of the clock and fall back in step when the burst ends.
- **The clock steps back** (an NTP correction). A step of up to 5 seconds is ridden out: ids carry on from the last millisecond used, so they never repeat or go backwards. A bigger step is refused ("The clock moved back 12000 ms: no ids until it catches up"), because riding it out would stamp minutes of posts with the wrong time. A load balancer moves traffic to other servers until the clock catches up. A clock before the epoch is refused too.
- **Worker ids** must be unique among live servers. Two servers with one worker id can make the same id in the same millisecond. In production a server leases its worker id from a coordination service (ZooKeeper, etcd) or takes its pod ordinal, and stops issuing ids if the lease is lost. Ids outside 0 to 1023 are refused, because they would spill into the time or sequence bits.
- **Ids are not secrets.** An id reveals when a post was made and by which worker. Nothing is authorised by knowing an id: an unknown id and a hidden post give the same answer, "This post is unavailable".

## 14. The Follow Graph in Detail

### What each user's node holds

| Field | Purpose |
|---|---|
| `followers`, `following` | Both directions of every edge, as sorted sets: fan-out reads followers, feeds read following, and paging needs order. |
| `requestsIn`, `requestsOut` | Pending follow requests, from both sides, so a block or a privacy switch can drop them. |
| `blocked`, `blockedBy` | Both directions of every block, so "blocked either way" is two set lookups on one node. |
| `muted` | One-way and silent. |
| `closeFriends` | A subset of `followers`. |
| `followerCount`, `followingCount` | Kept with the sets, because a skip-list set's `size()` walks the whole set. |
| `isPrivate`, `celebrity` | Flags read on every post and every read. |

### Operations and their rules

| Operation | Rule |
|---|---|
| `follow(a, b)` | Public account: FOLLOWING at once. Private account: REQUESTED. Repeating gives ALREADY_FOLLOWING or ALREADY_REQUESTED and changes nothing. Following yourself is refused. If `a` blocked `b`: "You blocked @b: unblock them to follow them". If `b` blocked `a`: "You can't follow @b", which does not say why. |
| `approve(owner, requester)` | Turns the request into a follow and tells the requester. Approving a request that does not exist is refused. |
| `deny`, `cancelRequest` | Drop the request silently. `unfollow` also withdraws a pending request. |
| `removeFollower(owner, follower)` | The followee ends the follow: a soft block. The former follower is not told and may ask again. |
| `block(a, b)` | Ends follows both ways, drops requests both ways and stops new follows both ways. Listeners hear an unfollow for each cut edge, then the block, so feeds purge and notifications retract as for an unfollow. `unblock` restores none of it. |
| `mute(a, b)` | `b` drops out of `a`'s feed and notifications. Nothing changes for `b`, who is not told and can still follow. |
| `addCloseFriend(owner, friend)` | The friend must follow the owner. An unfollow, a removal or a block also takes them off the list, and following again does not put them back. |
| `setPrivate(owner, true)` | Existing followers stay. New follows become requests. |
| `setPrivate(owner, false)` | Every pending request is approved, and each requester is told. |

### Celebrities and hysteresis

An account becomes a celebrity at `celebrityAt` followers (10,000 by default, 4 in tests) and stops being one only below half of that. Without the gap, an account at 9,999 followers would flip between push and pull with every follow and unfollow. Flipping is safe but costly, because each post records how it was distributed (section 16). The flag changes inside the same locks as the follower count, so the scrubber can check that every account with at least `celebrityAt` followers is a celebrity and none below half is.

### Paging followers

`followersPage(handle, after, limit)` pages in handle order, and the cursor is the last handle shown. A follower who arrives or leaves between pages shifts nothing: no one is skipped or shown twice. An offset cursor would skip someone every time a follower before it left.

### Atomicity

A change that involves two users holds both users' locks, taken in handle order, so `follow(a, b)` and `block(b, a)` running together cannot deadlock. Inside the locks the pair is consistent: a follow cannot slip in between a block's check and its removal of the edges, so a block never leaves an edge behind. `setPrivate` switches the flag and copies the pending requests under the owner's lock, and `follow` reads the flag under the same lock, so a request is either in the copy (and approved) or never created. Listeners hear about changes after the locks are released. `check()` verifies the rest: edges and requests recorded on both sides, counts equal to set sizes, no edge or request across a block, no pending request on a public account, close friends who all follow, and celebrity flags that match the counts.

## 15. Posts in Detail

### Text, hashtags and mentions

- **Normalisation.** Text is NFC-normalised and stripped. "é" typed as one code point, or as "e" plus a combining accent, becomes the same text with the same length.
- **Length.** At most 280 code points. An emoji outside the Basic Multilingual Plane is two Java `char`s but counts once.
- **Blank text.** Text that is missing, blank, or made only of invisible characters (such as a zero-width space) is refused: "A post needs some text".
- **Hashtags.** A `#` at the start of the text or after a character that cannot belong to a word, a URL path or an HTML entity, followed by 1 to 100 letters, digits, marks or underscores, at least one of them a letter. So `site.example/#top`, `&#39;`, `##double` and `#2026` are not hashtags, and `#Café` is. Tags are NFKC-folded and lower-cased (`#COFFEE` and `#coffee` are one tag) and listed once each, in order of first appearance.
- **Mentions.** An `@` not preceded by a letter, digit, underscore or `@`, then a whole handle (3 to 15 letters, digits or underscores) that is not followed by another handle character. So `ann@site.example` mentions no one, `@ann's` mentions ann, and `@ann_the_magnificent` mentions no one. Only registered handles count. Mentions are kept in order of first appearance, so notifications go out in a stable order.

### Idempotent publishing

A client that times out does not know whether its post was created, so it retries with the same idempotency key. The key is checked under the author's write lock, together with the rate limit and the insert, so two retries running at once cannot both create a post:
- the same key with the same content returns the first post: no second fan-out, no second notification and no charge against the rate limit;
- the same key with different content is refused ("The key req-7 was already used for a different post"), because answering with the first post would silently drop the user's new text;
- keys are scoped to the author and kept for 24 hours.

The fingerprint is the text, the audience, the reply policy and the parent. Two users may use the same key.

### The rate limit: GCRA

Each user has one number, the theoretical arrival time (TAT): when their next post would be due if they posted at exactly the sustained rate. A post at time `t` is allowed when `TAT − t ≤ (burst − 1) × interval`, and then sets `TAT = max(TAT, t) + interval`. With the defaults, 10 posts may go out at once and then one every 30 seconds. A refusal says how long to wait, in whole seconds rounded up: "You are posting too fast: try again in 10 s". GCRA is a token bucket stored as one number instead of a count and a refill time, so a store such as Redis can apply it in one atomic update. Replies and reposts count as posts; likes do not.

### Replies and who may reply

- A reply to a repost is a reply to the original. Every reply records its parent and its conversation's root.
- The root sets who may reply anywhere in the conversation: EVERYONE, FOLLOWED (accounts the root's author follows) or MENTIONED (accounts the root mentions). The root's author may always reply. Others are refused: "@fern limited who can reply to this conversation".
- To reply you must be able to see the parent. Its existence is not confirmed to anyone who cannot.
- A reply's own audience applies, and so does the root's (section 18).

### Reposts and likes

- A repost is a post with no text that points to the original. Timelines then hold one kind of entry, a post id, and undoing a repost is deleting it.
- Reposting a repost reposts the original. Reposting twice returns the first repost. An index from (user, original) to the repost makes both checks O(1).
- Only public posts of public accounts can be reposted, because a repost carries a post beyond its author's followers.
- A like is a set membership on the original: liking twice changes nothing. A like needs the post to be visible, but an unlike always works, even after the liker was blocked, so nobody is stuck with a like they cannot take back.

### Edits

- Only the author, within 30 minutes of posting, at most 5 times. Reposts have no text to edit; deleted posts and unchanged text are refused.
- Every version is kept, and the newest is shown. Timelines hold ids, so every feed shows the new text at once.
- Hashtags are re-read, but trending is not changed: an edit cannot be used to push a tag into the trends.
- Only users newly mentioned by the edit are notified. Users mentioned by any earlier version were told already.

### Deletes and tombstones

A deleted post stays as a tombstone with a `deleted` flag:
- feeds skip it when they read, so it vanishes from every timeline at once, with no fan-out of deletions;
- reposts of it vanish too, because a repost is visible only while its original is;
- its parent's reply count drops, and notifications about it disappear when the inbox is next read;
- its conversation keeps a placeholder where it was.

Deleting twice returns false. Deleting a repost undoes it. Only those who could have seen the post are told "This post was deleted"; everyone else hears "This post is unavailable", as for an id that never existed.

### Conversations

`thread(viewer, id)` walks the conversation depth first from its root, replies oldest first (ids sort by time). A post the viewer may not see, or one that was deleted, gets a placeholder line only if visible replies hang below it, so the conversation keeps its shape. Otherwise it is left out with its hidden replies. From the demo:

```
  fern: Which trail this weekend?
    [This post was deleted]
      cara: Too steep for me
    fern: Lake loop then
```

## 16. Fan-out and Timelines in Detail

### Push, pull or both

| | Push (fan-out on write) | Pull (fan-out on read) | Hybrid (chosen) |
|---|---|---|---|
| Cost of a post | One timeline write per follower | One write | One write per follower for ordinary accounts; one write for celebrities |
| Cost of a read | One list | A merge of every followee's posts | One list, the reader's own outbox and the outboxes of the celebrities they follow |
| Freshness | Once the fan-out has run | Immediate | Immediate for the reader's own posts and for celebrities; once the fan-out has run for others |
| Weak spot | An account with 50 million followers costs 50 million writes per post, most to people not reading | A user following 2,000 accounts merges 2,000 lists on every refresh | Two paths to keep correct, and accounts that move between them |

Most accounts have few followers and most readers follow few celebrities, so the hybrid keeps both costs small.

### Which posts are pulled

Each post records, once, how it was distributed: `pulled = graph.isCelebrity(author)` when it is written. A pulled post goes to the author's pulled outbox, and readers merge the pulled outboxes of the accounts they follow. Recording the choice on the post, rather than asking whether the author is a celebrity at read time, means no post is lost when an author crosses the threshold in either direction. Posts pushed before stay in timelines. Pulled posts stay in the pulled outbox, so an author who ever had a pulled post stays in the set of pulled authors. To find the pulled authors a reader follows, the feed walks whichever is smaller: the accounts the reader follows, or the authors with pulled posts.

### Two-stage fan-out

1. A **planning task** pages through the audience (the followers, or for a close-friends post only the close friends) and queues one delivery task per 1,000 recipients (2 in tests).
2. Each **delivery task** writes the post's id into each recipient's timeline.

Small tasks spread over workers and can be retried alone: a post by an account with 9,999 followers is ten independent deliveries rather than one long one. A delivery does not check that each recipient still follows the author, for two reasons. An unfollow can land just after the write anyway, and the read-time check that handles that case handles this one too (section 9). Rechecking would also cost a graph lookup per recipient on the hottest path.

Delivery is at least once. A worker that crashes before acknowledging its task gets the task run again. Timelines are sets, so a second delivery adds nothing. The author's own post never enters the author's timeline: they read it from their outbox.

### Inactive followers

A follower who has not used the app for 30 days (no feed read, post, repost or like) is skipped by deliveries, and their timeline is marked stale. On their next read, the stale mark is taken (read and cleared in one step, so two concurrent reads do not both rebuild). Then the timeline is rebuilt by a k-way merge of the pushed posts of everyone they follow, stopping at the timeline's capacity, in O(F + C log F) for F followees and capacity C, however much they posted. The result is added to the timeline, never swapped in, so a push that lands during the rebuild is kept. Writing to dormant accounts wastes fan-out work and cache memory, and a large share of accounts on any network are dormant.

### Backfill and purge

- On a follow (or an approved request), the followee's 20 newest pushed posts (3 in tests) are copied into the new follower's timeline, so the feed changes at once. Pulled posts need no copy: they are merged on read.
- On an unfollow (or a block), the followee's entries are removed from the timeline. That only frees space: a delivery in flight may add an entry back, and the read-time check hides it.

### Timelines hold ids

A timeline keeps the newest 800 entries (10 in tests) as a sorted set of ids, newest first. An entry costs 8 bytes, and an edit or a delete shows everywhere at once without touching any timeline. A deleted post's entry stays until it is trimmed, and reads skip it. Reads copy 64 ids at a time and hold no lock between copies, so a slow reader never blocks a delivery. `check()` verifies that no timeline is above capacity, holds an unknown or pulled post, or holds its owner's own post.

## 17. Feeds and Ranking in Detail

### The latest feed

A read merges, newest first:
1. the reader's timeline;
2. the reader's own outbox, so an author sees their post before its fan-out has run (read-your-writes);
3. the pulled outboxes of the celebrities they follow.

The k-way merge keeps the head of each source in a max-heap, so each entry costs O(log k) for k sources. It reads only as many entries as the page needs: a page of 20 from 2,000 sources reads about 2,020 ids, not every post the sources ever wrote. Each entry then passes the read-time checks (section 12):
- the reader still follows its source and has not muted it;
- the reader may see it (section 18);
- it is not a repost of an author the reader muted;
- a reply appears only if the reader also follows the account replied to, because half a conversation makes no sense;
- a post reposted by several accounts the reader follows appears once on a page, credited to the newest repost.

### Cursors

The cursor of the latest feed is `L` followed by the last entry scanned. The next page reads strictly older entries, so posts arriving at the top between pages never shift or repeat what comes next. In the demo, June reads `Photo 5, Photo 4`; Fern posts `Photo 6`; June's second page is `Photo 3, Photo 2`, and a fresh first page starts with `Photo 6`. A malformed cursor, or a cursor from another kind of feed, is refused: "This cursor is not valid".

### The scan budget

A page examines at most 20 entries per item asked for (400 for a page of 20). A feed whose newest thousand entries are all hidden (a muted account that posts a lot, say) then returns a short or empty page with a cursor, instead of stalling the read. The client asks again from the cursor.

### New posts

`newSince(reader, newestSeen)` counts the entries newer than the newest one the client has shown that the reader would actually see, up to 99. The app shows "99+" past that, so a reader returning after a month does not make the server count ten thousand entries.

### The top feed

The first page opens a session. Up to 500 visible entries (50 in tests) are merged as for the latest feed, each original once, and ranked:

| Factor | Formula | Why |
|---|---|---|
| Engagement | `1 + ln(1 + likes + 2 × reposts + 3 × replies)` | Replies and reposts cost the user more than a like. The logarithm keeps one viral post from drowning everything else. |
| Affinity | `1 + ln(1 + interactions)` | How often the reader liked, replied to or reposted this author. Close authors rise. |
| Freshness | `0.5 ^ (age / 6 h)` | Age counts from when the entry reached the feed (a repost's own time), so a repost brings an old post back. |

The score is their product. A diversity pass then picks, at each position, the best remaining item whose author differs from the previous item's, so one prolific author cannot fill the screen. In the demo an hour-old post with three likes ranks above a fresh post with none, and Kai's friend Omar, whose post Kai liked, ranks first. A real system learns these weights from engagement data; the shape (engagement × affinity × decay, then re-ranking for diversity) is what matters in the design.

### Sessions

The ranked order is frozen for 10 minutes, and its cursor (`T`, the session, a dot, the position) pages through it. Scores change with every like, so re-ranking on every page would repeat some posts and skip others. Later pages re-check each entry, so a post deleted or hidden since the session opened is skipped, and the page fills up from the entries after it. An expired session says "This feed has expired: refresh to see the latest posts". A session belongs to the reader who opened it; anyone else's use of its cursor is refused. Expired sessions are removed whenever a new one opens.

### Profiles

`profile(viewer, author)` lists the author's posts and reposts, newest first, without their replies, paged by id with a `P` cursor. A blocked viewer is told "@ann has blocked you", a blocker "You blocked @ann", and a non-follower of a private account "@hana's posts are protected". Each post still passes the visibility check, so a follower who is not a close friend does not see close-friends posts.

## 18. Privacy in Detail

One class, `Visibility`, decides who may see what, and every reader asks it: feeds, profiles, conversations, notifications, replies, reposts and likes.

| Rule | Detail |
|---|---|
| Deleted posts | Seen by no one. |
| Blocks | Hide everything both ways: posts, profiles, reposts by third parties, notifications. |
| Private accounts | Show their posts only to approved followers. |
| Audience | PUBLIC, FOLLOWERS or CLOSE_FRIENDS, evaluated against the graph as it is now. |
| Replies | Seen only by those who may also see the conversation's root, even after the root is deleted, because a public reply must not leak a followers-only conversation. |
| Reposts | Seen by those who may see the original and are not blocked by, or blocking, the reposter. |
| Reposting | Only public posts of public accounts. |
| Replying | The parent must be visible, and the root's reply policy applies. |
| Mentions and replies | Notify only users who may see the post. |
| Trending | Counts only public posts of public accounts, and checks the root of a reply too. |

**Checked when read, never only when written.** Timelines are copies made when the post was written; the graph changes afterwards. So every rule is evaluated against the graph as it is at read time:
- taking someone off the close-friends list hides the close-friends posts they saw before;
- going private hides old posts from non-followers at once, including reposts by other accounts;
- an unfollow hides followers-only posts already in the timeline;
- blocks and mutes made later hide old notifications.

No timeline has to be rewritten for any of this.

**Error messages do not leak.**
- An unknown id and a hidden post give the same answer, "This post is unavailable", so probing ids reveals nothing.
- Only those who could have seen a deleted post are told it was deleted.
- A blocked user who tries to follow is told "You can't follow @ann", not that they were blocked. Their profile view does say so, as major networks do, because hiding it makes the product confusing.

## 19. Trending in Detail

### Velocity, not volume

#monday is used by many people every Monday; that is not news. A tag used by 40 people this hour that is normally used by none is. So a tag is ranked by its velocity:

```
mentions  = users of the tag in the window (the last hour)
expected  = users of the tag in the baseline (the 6 hours before) × window length / baseline length
velocity  = (mentions + 5) / (expected + 5)
```

A tag trends with at least 10 users in the window (3 in tests) and a velocity of at least 1.5. The smoothing constant 5 stops a tag with 2 users and 0 expected from scoring infinity, and makes a tag that always has 1,000 users score 1. In the demo, 12 users post #coffee, exactly the 12 an hour its history predicts (velocity 1.00), while 7 post #eclipse, which had none (velocity (7 + 5) / (0 + 5) = 2.40). Only #eclipse trends.

### Buckets in a ring

Time is cut into 5-minute buckets, kept in a ring of 84 slots: 12 for the window and 72 for the baseline. Each bucket holds three things:

| Part | What it does | Size |
|---|---|---|
| Bloom filter of (user, tag) pairs | Counts each user once per tag per window, however often they post it | Sized for 10,000 pairs at 1% false positives: 95,851 bits (12 KB), 7 hashes |
| Count-Min sketch of tags | Approximate count of any tag, in a fixed table however many distinct tags appear | 2,048 × 4 counters (64 KB) |
| Candidate tags | Its 100 heaviest tags by estimate, because a sketch can estimate any tag but cannot list them | 100 entries |

That is about 6 MB in all, whatever the traffic. A slot is reset lazily, when the ring comes back round to it, so there is no timer to run.

### One vote per user

Before counting, the pair (user, tag) is looked up in the Bloom filters of every bucket that shares a window with the event's bucket. If any says "probably seen", the event is skipped. A Bloom filter has no false negatives, so nothing is ever counted twice. A false positive (about 1%) drops a genuine mention: trends undercount slightly, and never overcount. For n items at false-positive rate p, the filter needs m = −n ln p / (ln 2)² bits and k = (m / n) ln 2 hash functions, about 9.6 bits per item at 1%, whatever the items' size.

### Counting with a Count-Min sketch

Each tag maps to one counter in each of d rows, and its estimate is the smallest of its counters. Collisions only add, so an estimate is never below the true count. With width w = ⌈e / ε⌉ and depth d = ⌈ln(1 / δ)⌉, an estimate exceeds the true count by more than ε × N (N = all additions to the bucket) with probability at most δ. With 2,048 × 4 that is ε ≈ 0.13% and δ ≈ 2%. Additions use the conservative update: only the counters at the current minimum are raised. Raising the others would not change this tag's estimate, but would inflate the tags that share those counters.

Hashes are fixed functions (64-bit FNV-1a finished with MurmurHash3's fmix64, and double hashing for the k indexes), never `String.hashCode()` or a per-process seed: two servers, or two runs, must agree on every bit, or sketches could not be merged.

### Late and future events

Events are placed by when they happened, not when they arrived. An event older than the ring (7 hours) is dropped and counted in `dropped()`. A late event inside the ring lands in its own, older bucket. An event from the future (a client with a skewed clock) lands in the current bucket, so it cannot sit in a bucket nobody reads yet.

### What counts

Only public posts of public accounts count, because trends are public and counting followers-only or private posts would leak what private conversations are about. A reply is checked against its conversation's root too. A repost counts as its reposter using the original's tags: a repost is a vote. Edits do not count, so a tag cannot be pushed by editing old posts. A post that goes private after it was counted stays counted, one more reason trend counts are approximate.

## 20. Notifications in Detail

| Type | Grouped while unread | At most once per actor | Text |
|---|---|---|---|
| FOLLOW | Yes, one group | Yes | @ann and @bob followed you |
| FOLLOW_REQUEST | No | Yes | @ann asked to follow you |
| FOLLOW_ACCEPTED | No | No | @ann accepted your follow request |
| LIKE | Yes, per post | Yes | @gil, @fern and 2 others liked your post "Sunrise over the bay" |
| REPOST | Yes, per post | Yes | @ann reposted your post "…" |
| REPLY | No | No | @dee replied: "@ann I agree" |
| MENTION | No | No | @ann mentioned you: "…" |

- **Grouping.** An unread notification of a grouped type about the same post (or, for follows, about the user) absorbs new actors. The newest actor goes first, and the group moves to the top of the inbox. Names render as "@a", "@a and @b", "@a, @b and @c", or "@a, @b and N others". Reading closes a group: later likes start a new line, and the read line stays as it was.
- **At most once.** Each delivery of a once-only type records the key (type, post, actor). A like, unlike, like again notifies once.
- **Taking back.** An unlike, an undone repost or an unfollow removes the actor from an unread group and forgets the key, so the earlier notification is as if it never happened. Once read, nothing is taken back: what was seen stays seen.
- **Silence.** No one is told about their own actions, or by an account they block, are blocked by or mute.
- **Visibility.** A reply notifies its parent's author only if they may see it, and mentions notify only users who may see the post. The parent's author is not told a second time as a mention. An edit notifies only newly mentioned users.
- **Filtered when read.** Actors who are blocked or muted later are removed from old notifications, and notifications about deleted posts disappear. Because this happens on read, an unblock or an unmute brings them back.
- **Bounded.** An inbox keeps its 200 newest notifications. When one falls off the end, its dedupe keys go with it, so the key set stays as small as the inbox. `check()` verifies that it holds exactly one key per actor in a kept notification, that no notification is empty, and that no two unread groups exist for one post.

From the demo:

```
june: [@gil, @fern and 2 others liked your post "Sunrise over the bay"]
gil unlikes before june reads: [@fern, @eli and @dev liked your post "Sunrise over the bay"]
june muted ivo, who then likes the post and mentions june: [@fern, @eli and @dev liked your post "Sunrise over the bay"], unread 1
```

## 21. Data Flow Diagram

```mermaid
flowchart LR
    client(["Clients"])
    subgraph write["Write path"]
        graphSvc["SocialGraph"]
        postSvc["PostService: key, rate limit, Snowflake id"]
        store[("PostStore: posts, outboxes, pulled outboxes")]
    end
    subgraph async["Listeners, after the write commits"]
        planner["Fan-out planner"]
        workers["Delivery tasks of 1,000"]
        trendL["TrendListener"]
        notifyL["NotificationService"]
    end
    subgraph derived["Derived, rebuildable state"]
        timelines[("Timelines: ids, newest 800")]
        ring[("Trend ring: Bloom, Count-Min, candidates")]
        inboxes[("Inboxes: newest 200")]
    end
    subgraph read["Read path"]
        feed["FeedService: k-way merge, read-time checks, ranking"]
        vis["Visibility"]
    end

    client -- "follow, block, mute" --> graphSvc
    client -- "post, reply, repost, like" --> postSvc
    postSvc --> store
    postSvc -. "published" .-> planner
    postSvc -. "published" .-> trendL
    postSvc -. "published, liked" .-> notifyL
    graphSvc -. "followed, unfollowed" .-> feed
    graphSvc -. "followed, requested" .-> notifyL
    planner --> workers --> timelines
    trendL --> ring
    notifyL --> inboxes
    timelines --> feed
    store -- "own and pulled outboxes" --> feed
    graphSvc --> vis
    vis --> feed
    feed -- "pages" --> client
    ring -- "trending" --> client
    inboxes -- "inbox" --> client
```

The source of truth is the graph and the posts. Timelines, the trend ring and the inboxes are derived: each could be rebuilt from the truth, and none is trusted for privacy, because every read checks the truth again.

## 22. Design Patterns, Principles and Best Practices

### Design patterns

| Pattern | Where | Why it fits here |
|---|---|---|
| **Facade and composition root** | `SocialPlatform` | Builds the services, then registers the listeners, so no constructor lets `this` escape half-built. Offers `check()` over every service. |
| **Observer** | `PostListener` (feed, trending, notifications), `GraphListener` (feed, notifications) | Posting knows nothing of feeds, trends or notifications, so each can move to its own service behind a queue. A new consumer (search indexing, say) is one more listener. |
| **Dead letters** | `Listeners` | A listener that throws does not turn a committed write into an error or stop the other listeners; the event is kept for replay. |
| **Fan-out on write, fan-out on read** | `FeedService.plan` and `deliver`; pulled outboxes merged by `merged()` | The hybrid keeps both the cost of a post and the cost of a read small. |
| **Producer and consumer, with batching** | The planner queues delivery tasks on an injected `Executor` | Posting returns at once; small tasks spread over workers and retry alone. |
| **Idempotent receiver** | Timelines are sets; likes and reposts are sets; delivered keys | At-least-once delivery and client retries never duplicate anything. |
| **Idempotency key** | `Draft.withKey` | A retried post returns the first one. |
| **Policy object (single point of decision)** | `Visibility` | Privacy lives in one class that every reader asks; no reader has its own copy of the rules. |
| **Strategy** | `Ranker` (scoring), the `Executor` for fan-outs | Ranking changes often; fan-out can be inline, a pool or a queue. |
| **Iterator** | `KWayMerge`, `Timeline.newestBelow` | Lazy: a page reads only the entries it needs. |
| **Tombstone** | Deleted posts | Deletes need no fan-out, and conversations keep their shape. |
| **Snapshot isolation for pages** | Top sessions; id cursors | Scores and new posts change under a scrolling reader; pages never repeat or skip. |
| **Probabilistic data structures** | `BloomFilter`, `CountMinSketch` | Fixed memory for unbounded traffic, with errors in a known direction. |
| **Ring buffer** | Trend buckets | A sliding window with no timers and no deletes. |
| **Value objects** | `Draft`, `PostView`, `FeedItem`, `FeedPage`, `Trend`, `Notification`, `Settings` | Immutable and safe to share between threads. |
| **Scrubber (reconciliation)** | `check()` on every service | Recomputes every invariant from the data, as real systems reconcile derived stores. |

### Principles

| Principle | How it shows up | Why |
|---|---|---|
| **Single responsibility** | The graph knows relationships; posts know content; the feed knows timelines; `Visibility` knows privacy; trending counts; notifications tell. | Each is tested alone (75 scenario tests) and together (3 concurrency tests). |
| **Source of truth and derived views** | Timelines, sessions, trend counts and inboxes are derived and treated as hints; every read re-checks the graph and the posts. | A stale view can cost a little work; it can never show a post to someone who may not see it. |
| **Open/closed** | A new audience is an enum value and one branch in `Visibility`; a new notification type is an enum value and a text; a new consumer is a listener. | Product rules change often. |
| **Dependency inversion** | `Clock`, the fan-out `Executor`, the worker id and both settings records are injected. | Inactivity, expiry, rate limits, races between fan-out stages and trend windows are deterministic in tests. |
| **Decide once, record it** | `Post.pulled` | Whether a post was pushed is a fact about the post; asking about the author at read time would lose posts when the author crosses the threshold. |
| **No calls out under a lock** | Listeners run after every lock is released. | A slow consumer cannot freeze posting, and listener code cannot deadlock the graph. |
| **Fail fast, with reasons** | Messages such as "@fern limited who can reply to this conversation" and "You are posting too fast: try again in 10 s". | The app shows the sentence as it is. |
| **Privacy by default in errors** | Unknown and hidden posts read alike. | Errors are an information channel. |

### Best practices

| Practice | Where | Why |
|---|---|---|
| Ids that sort by time | `Snowflake` | One key serves as identity, sort order and cursor. |
| Cursors over offsets | All feeds and follower pages | Stable under inserts and deletes. |
| Bounded everything | Timelines (800), inboxes (200), pages (100), sessions (500 entries, 10 minutes), scans (20 per item), "99+", the trend ring | No user or event can make memory or a request grow without limit. |
| Unicode done properly | NFC before counting, code points not `char`s, NFKC for hashtags | "é" and an emoji count once, and `#Café` is one tag however it was typed. |
| Deterministic hashing | `Hashing` | Sketches from two servers or two runs agree, so they can be merged. |
| A scrubber after every scenario | `t.assertConsistent()` | Every test also proves the invariants and that no event was lost. |
| Deterministic concurrency tests | A manual executor that runs fan-out stages one at a time; threads released by a latch with timeouts | Races such as an unfollow between planning and delivery are reproduced exactly, and a deadlock fails instead of hanging. |
| Messages written for people | Every `SocialException` and notification | Fewer support tickets. |

## 23. Concurrency and Thread Safety

| Shared state | Protection | Guarantee (and test) |
|---|---|---|
| A pair of graph nodes | Both nodes' monitors, taken in handle order | A block never leaves an edge, a request or a close friend behind; counts always equal their sets (`theGraphStaysConsistentUnderContention`). |
| Privacy switch and pending requests | The owner's monitor | Going public approves every request made before the switch, and no request is created after it (`goingPublicApprovesPendingRequests`). |
| One author's posts, reposts and keys | A lock per author | Two retries with one key create one post; one user's reposts cannot race (`concurrentWritesAreCountedOnce`). |
| Likers, reposters and replies of a post | Concurrent sets and an atomic counter | Sixteen threads liking at once are counted once each (`concurrentWritesAreCountedOnce`). |
| A post's versions and its deleted flag | The post's monitor | An edit cannot land on a deleted post, or exceed five edits. |
| Ids | `Snowflake.next()` is synchronized | Unique and increasing per worker (`idsSortByTimeAndDecode`). |
| Rate limits | `ConcurrentHashMap.compute` per user | One atomic read-modify-write per post (`postsAreRateLimited`). |
| A timeline | Its monitor, held only to copy or change it | A delivery and a backfill racing to add one post leave one entry (`deliveryRetriesAreIdempotent`). |
| The stale mark | Read and cleared in one step | Two concurrent reads rebuild once. |
| Sessions | A concurrent map; sessions are immutable | A session is read without locks. |
| An inbox | Its monitor; reads copy it, then filter outside the lock | Grouping, dedupe and retraction are atomic per user. |
| The trend ring | `TrendingService` is synchronized | Counts and windows are consistent. One lock for all of trending is the simple choice; production shards it (section 24). |
| Listeners | `CopyOnWriteArrayList`, called with no lock held | Adding a listener never races an event. |

**Lock order.** A pair of graph nodes in handle order; an author's post lock, then the Snowflake monitor; a post's monitor alone; a timeline's monitor alone; an inbox's monitor alone; trending's monitor alone. No lock is held while calling into another service or a listener, so there is no cycle and no deadlock.

**Why weakly consistent views.** `followers(handle)` is a live, read-only view of a concurrent skip-list set. A fan-out iterating it never blocks follows. It may or may not see a follow made during the iteration, which is fine: a follower who arrives during a fan-out gets the post through the follow's backfill, and one who leaves is filtered on read.

**What the stress test checks.** Six threads each run 1,500 random steps against twenty users: posts with hashtags, replies, follows, unfollows, likes, reposts, blocks, unblocks, latest reads and top reads. Meanwhile a pool of four threads runs the fan-outs in the background. Afterwards:
- the fan-out pool drained, and more than 500 posts were made;
- `check()` finds nothing: the graph, posts, timelines and notifications all hold every invariant, and no event was lost;
- every item in every reader's latest and top feeds is visible to that reader, from an account they follow, and not muted.

## 24. Edge Cases and Cross-Questions

| # | Interviewer asks | Answer | Test |
|---|---|---|---|
| 1 | Do ids sort by time? What do they hold? | Time is the top bits, so later ids sort higher; each id decodes to its time, worker and sequence. | `idsSortByTimeAndDecode` |
| 2 | More than 4,096 posts in one millisecond on one server? | The generator borrows the next millisecond; no id repeats. | `sequenceOverflowBorrowsTheNextMillisecond` |
| 3 | NTP moves the clock back two seconds? | Ridden out: ids carry on from the last millisecond used. | `aSmallClockStepBackIsRiddenOut` |
| 4 | The clock jumps back a minute? | No ids until it catches up: better none than wrong times. | `aLargeClockStepBackIsRefused` |
| 5 | Worker id 1024? | Refused: it would spill into the time bits. | `workerIdsAreRangeChecked` |
| 6 | "Everything since 09:00" as a range scan? | `firstIdAt` gives the smallest id any worker can make at that instant. | `firstIdAtBoundsRangeScans` |
| 7 | `site.example/#top`, `&#39;`, `#2026`, `#COFFEE` and `#coffee`? | Not a hashtag, not a hashtag, not a hashtag (no letter), one tag. | `hashtagRules` |
| 8 | `ann@site.example`, `@ann's`, an unknown handle? | No mention, a mention of ann, ignored. | `mentionRules` |
| 9 | Is an emoji one character or two? | One: code points after NFC normalisation. | `lengthCountsCodePointsAfterNormalisation` |
| 10 | A post of zero-width spaces? | Refused as blank. | `blankTextIsRefused` |
| 11 | `@Ann` and `ann`? | The same user: handles are unique, ignoring case. | `handleRules` |
| 12 | Following twice? Following yourself? | ALREADY_FOLLOWING; refused. | `followingAPublicAccount` |
| 13 | Following a private account? | A request; approval makes the follow and tells the requester. | `followingAPrivateAccountNeedsApproval` |
| 14 | Denied and cancelled requests? Approving one that does not exist? | Nothing is left behind; refused. | `deniedAndCancelledRequestsLeaveNothing` |
| 15 | What does a block do, and does unblocking undo it? | Ends follows and requests both ways and stops new ones; unblocking restores nothing. | `blockingCutsEverything` |
| 16 | A private account wants to lose a follower without blocking them? | `removeFollower`: quiet, and the follower may ask again. | `removingAFollowerIsASoftBlock` |
| 17 | A close friend unfollows, then follows again? | They leave the list and do not come back to it. | `closeFriendsAreFollowers` |
| 18 | An account hovering at the celebrity threshold? | Hysteresis: a celebrity from 4 followers (in tests) until it drops below 2. | `celebrityStatusHasHysteresis` |
| 19 | A private account with pending requests goes public? | Every request is approved, and each requester told. | `goingPublicApprovesPendingRequests` |
| 20 | Followers come and go while the follower list is paged? | A handle cursor: nobody is skipped or shown twice. | `followersArePagedByHandle` |
| 21 | Mute or block? | A mute is one-way and silent: follows stay, the muter just stops hearing. | `mutingIsSilent` |
| 22 | The client times out and retries a post? | Same key and content: the same post, one fan-out. Same key, other text: refused. | `idempotencyKeysDeduplicateRetries` |
| 23 | A script posts in a loop? | GCRA refuses with the wait, refills one post per interval, and retries cost nothing. | `postsAreRateLimited` |
| 24 | Reposting a repost? Twice? Undoing twice? | The original; the first repost returned; undo works once. | `repostsPointAtTheOriginal` |
| 25 | Reposting a followers-only post, or a private account's post? | Refused: a repost carries a post past its audience. | `onlyPublicPostsCanBeReposted` |
| 26 | Who may reply deep inside a conversation? | Whoever the root allows, anywhere in it; the root's author always. | `replyPolicyComesFromTheRoot` |
| 27 | Edits? | 30 minutes, five edits, every version kept, shown everywhere at once, only new mentions notified. | `editRules` |
| 28 | Deletes, and who is told a post was deleted? | Author only, idempotent, reposts and reply count go with it; "deleted" only to those who could have seen it. | `deleteRules` |
| 29 | A post deleted in the middle of a conversation? | A placeholder keeps the shape when visible replies hang below it. | `threadsKeepTheirShape` |
| 30 | Notifications are down when a post is made? | The post stands, the other listeners run, and the event is kept for replay. | `aFailingListenerIsIsolated` |
| 31 | Liking twice? Unliking after being blocked? | Counted once; an unlike always works. | `likeRules` |
| 32 | How does an ordinary post reach followers? | Pushed in batches, never into the author's own timeline. | `ordinaryPostsArePushedInBatches` |
| 33 | The author refreshes before the fan-out has run? | Their own outbox is merged in: read-your-writes. | `authorsReadTheirOwnWrites` |
| 34 | A celebrity posts? | One write; readers merge it in. | `celebrityPostsArePulled` |
| 35 | An author becomes a celebrity and then ordinary again: are posts lost? | No: each post records how it was distributed. | `postsSurviveCelebrityTransitions` |
| 36 | A user returns after two months? | Skipped by pushes while away; rebuilt by a k-way merge on return. | `inactiveFollowersAreRebuiltOnReturn` |
| 37 | Is the feed empty after a follow until they post? Do posts linger after an unfollow? | Their newest posts are backfilled; an unfollow purges them. | `followBackfillsAndUnfollowPurges` |
| 38 | An unfollow lands between fan-out planning and delivery? | The entry may be written; the read-time check hides it. | `anUnfollowRacingAFanOutIsHiddenOnRead` |
| 39 | A worker crashes and its batch runs again? | One entry per follower: timelines are sets. | `deliveryRetriesAreIdempotent` |
| 40 | A reply to someone the reader does not follow? | Not in their home feed. | `repliesNeedBothFollows` |
| 41 | Two followed accounts repost one post? | Shown once, credited to the newest repost. | `repostsOfOnePostAppearOnce` |
| 42 | New posts arrive while the reader pages? | Id cursors: nothing shifts or repeats. | `latestPagesAreStableUnderNewPosts` |
| 43 | A feed full of hidden posts? | A scan budget of 20 entries per item, then a cursor. | `pagesHaveAScanBudget` |
| 44 | Does "12 new posts" count hidden ones? | No: only entries the reader would see, up to 99. | `newPostsCountOnlyVisibleEntries` |
| 45 | Do timelines grow forever? Deleted posts? | Bounded (10 in tests, 800 by default); deleted posts skipped. | `timelinesAreBoundedAndSkipDeletedPosts` |
| 46 | What does a profile show? | Posts and reposts, no replies, newest first, paged by id. | `profilesListPostsAndRepostsWithoutReplies` |
| 47 | A forged cursor? A page of 1,000? | Refused. | `badCursorsAreRefused` |
| 48 | A private account's posts and profile? | Approved followers only; everyone else is told it is protected. | `privateAccountsShowOnlyToApprovedFollowers` |
| 49 | After an unfollow, are old followers-only posts still visible? | No: checked when read. | `followersOnlyPostsFollowTheGraph` |
| 50 | Someone is taken off the close-friends list: can they still see the old post? | No: the list as it is when read. | `closeFriendsPostsFollowTheList` |
| 51 | A blocked user sees the blocker's post through someone else's repost? | No. | `blocksHideEverythingBothWays` |
| 52 | A public reply in a followers-only conversation, even after the root is deleted? | Seen only by those who may see the root. | `repliesInheritTheRootsAudience` |
| 53 | An account goes private: old posts, reposts by others? | Hidden from non-followers at once. | `goingPrivateHidesPostsAtOnce` |
| 54 | Engagement or freshness? | An hour-old post with three likes beats a fresh post with none. | `engagementOutweighsALittleFreshness` |
| 55 | Authors the reader interacts with? | Affinity lifts them. | `affinityLiftsCloseAuthors` |
| 56 | One author posts ten times in a row? | The diversity pass interleaves other authors. | `diversitySpreadsAuthors` |
| 57 | Likes arrive while the reader scrolls the top feed? | The session is frozen: nothing reorders or repeats. | `sessionsFreezeTheirOrder` |
| 58 | Someone else's cursor, or an old one? | A session belongs to its reader and expires after 10 minutes. | `sessionsExpireAndBelongToTheirReader` |
| 59 | A post deleted after the session opened? | Skipped; the page fills from the entries after it. | `deletedPostsAreSkippedInSessions` |
| 60 | #coffee is always big: is it trending? | No: velocity, not volume. | `velocityBeatsVolume` |
| 61 | One user posts a tag a hundred times? | One vote per window. | `eachUserCountsOncePerWindow` |
| 62 | Does the window slide? Does memory grow? | Old buckets leave the window; slots are reset as the ring wraps. | `theWindowSlidesAndTheRingWraps` |
| 63 | Late events? Events from a skewed clock in the future? | Dropped and counted beyond the ring; the future lands in the current bucket. | `lateAndFutureEvents` |
| 64 | Two users invent a tag? | Not enough: a minimum number of users (3 in tests). | `aTagNeedsEnoughUsers` |
| 65 | Private posts, reposts and edits in trends? | Only public posts of public accounts, root checked; reposts count; edits do not. | `onlyPublicActivityCounts` |
| 66 | Can the sketch undercount? | Never; it is exact when roomy. | `countMinNeverUnderestimates` |
| 67 | Can the Bloom filter count a user twice? | No: no false negatives, and false positives near 1%. | `bloomFilterHasNoFalseNegatives` |
| 68 | 500 likes on one post: 500 notifications? | One line naming the two newest likers and counting the rest. | `likesAreGrouped` |
| 69 | Liking your own post? A muted account? | Silent. | `selfActionsAndMutedAccountsAreSilent` |
| 70 | Like, unlike, like again? | Notifies once; an unlike before reading takes it back. | `likeFlappingNotifiesOnce` |
| 71 | Likes after the owner has read the group? | A new line; the read line stays. | `readingStartsANewGroup` |
| 72 | A followers-only post mentions a non-follower? | They are not told; a reply does not also notify as a mention. | `mentionsRespectVisibility` |
| 73 | The post is deleted, or the actor blocked, after the notification? | Old notifications disappear. | `laterDeletesAndBlocksApplyToOldNotifications` |
| 74 | Repeated follow requests? Unfollowing right after following? | One notification; approval tells the requester; an unread follow is taken back. | `followNotifications` |
| 75 | Notifications pile up? | The 200 newest are kept, and dedupe keys go with the rest. | `inboxesAreBounded` |
| 76 | Follows, blocks and privacy switches racing? | Pair locks in handle order: every invariant holds. | `theGraphStaysConsistentUnderContention` |
| 77 | Sixteen threads liking and retrying one post? | Each counted exactly once. | `concurrentWritesAreCountedOnce` |
| 78 | Everything at once, with fan-outs in the background? | No reader sees what they may not; every invariant holds. | `theWholePlatformStaysConsistentUnderLoad` |

## 25. Scaling to Production

- **Services.** Graph, posts, fan-out, timelines, feed (merge and rank), trending and notifications, joined by a log (Kafka). The post service writes the post and an event in one transaction (transactional outbox); consumers read the log, each from its own offset, so a slow or failed consumer neither blocks posting nor loses events. `Listeners` and its dead letters stand in for this here.
- **Ids.** Snowflake generators in every post service instance, with worker ids leased from ZooKeeper or etcd. Multi-region deployments spend a few worker bits on the region.
- **Graph.** Edges sharded by user, stored twice: `followers(followee, follower)` for fan-out and `following(follower, followee)` for feeds, as Twitter's FlockDB or Facebook's TAO do, with a write-through cache in front. Counts are denormalised; for celebrities they are sharded counters. Blocks and mutes per user are small sets, cached next to the feed service, because every read checks them.
- **Posts.** A posts table keyed by id and an outbox table partitioned by author and clustered by id descending (Cassandra or a sharded MySQL), with a post cache for hydration (a multi-get of 20 ids per page). Media go to object storage behind a CDN.
- **Timelines.** A Redis sorted set or list of the newest 800 ids per active user, replicated. 200 million active users × 800 ids × 8 bytes is about 1.3 TB before overhead, which is why inactive users get no timeline and are rebuilt on return.
- **Fan-out.** Post events go to a fan-out topic. Planners page through followers and emit delivery tasks of about 1,000 recipients to a worker pool, which writes to Redis in pipelines. Lag is the key metric. Active users can be served first when the queue backs up. The celebrity threshold is tuned by cost, and can weigh how often an author posts as well as how many follow them.
- **Reads.** The feed service merges the timeline, the reader's outbox and the outboxes of the celebrities they follow. A celebrity's recent ids are read by millions, so they are cached and replicated as one hot key per celebrity, with request coalescing so a new post does not stampede the store. Visibility checks are batched: one graph call answers "follows, blocks, mutes" for every source on a page.
- **Ranking.** Candidates come from the merge and from outside the network (accounts like the ones followed). A model scores them (logistic regression first, then gradient-boosted trees or a neural network) with features from a feature store. Sessions live in Redis with a 10-minute time to live.
- **Trending.** A stream job (Flink or Kafka Streams) keyed by a hash of the tag, one ring per region and language. Count-Min sketches add up cell by cell and Bloom filters OR together, so shards and regions merge. Bot defence weighs accounts by age and reputation, and a trust and safety team can remove trends.
- **Notifications.** Inboxes in a wide-column store, grouped on write as here, with dedupe keys in Redis with a time to live. Delivery through push providers (APNs, FCM) with batching, per-user rate limits, quiet hours and a digest for celebrities.
- **Rate limits and keys.** GCRA in Redis as one atomic operation (a Lua script), per user, per IP and per device. Idempotency keys as `SET key post NX EX 86400`.
- **Multi-region.** Users homed in a region for writes; posts and the graph replicated asynchronously; timelines built in each region from the replicated log.
- **Observability.** Fan-out lag and timeline write rate; feed latency at P99, sources per merge and scan-budget exhaustion; ranking session hit rate; trend velocity distribution and dropped late events; notification delivery latency; dead letters; scrubber findings.

## 26. Design Decisions and Trade-offs

No design is best in every setting. Each row records what this solution chose, what else was considered, why the choice fits these requirements, and what it costs or when the alternative wins.

### Ids and the graph

| Decision | Chosen | Alternatives | Why | Cost / when the alternative wins |
|---|---|---|---|---|
| Ids | Snowflake: time, worker, sequence | UUID v4; UUID v7; a database sequence | Sortable, 64 bits, made without coordination | Needs unique worker ids and sane clocks, and reveals creation time; UUID v7 needs no worker ids at twice the size |
| Clock steps back | Ride out up to 5 s, refuse beyond | Always wait; always ride out | Small NTP corrections never stop posting; big ones never stamp wrong times | A server with a big step serves no posts until its clock catches up |
| Edges | Stored both ways on each node | One direction plus an index; a graph database | Fan-out reads followers and feeds read following, both directly | Twice the writes; a graph database wins for multi-hop questions such as "people you may know" |
| Counts | Exact, changed with the sets under the pair locks | Computed from the sets; approximate counters | A skip list's size walks the whole set | Celebrities' counts are hot keys; production shards them and accepts slight lag |
| Celebrity rule | Follower count with hysteresis (10,000 and 5,000) | A fixed threshold; posts per day × followers; a cost model | Simple and stable | Ignores how often the author posts and how active the followers are |
| Mutes | Filtered at read | Purge timelines when muting | Cheap, and unmuting brings everything back | Each read pays for muted entries; the scan budget bounds it |

### Posts

| Decision | Chosen | Alternatives | Why | Cost / when the alternative wins |
|---|---|---|---|---|
| Length | 280 code points after NFC | UTF-16 chars; bytes; grapheme clusters; weighted counts | Simple, and fair to emoji outside the Basic Multilingual Plane | A family emoji (a ZWJ sequence) counts 5; grapheme clusters match what people see; some networks count CJK characters double |
| Idempotency | Per-author keys for 24 hours, checked against a fingerprint | No keys and content dedupe; global keys | Retries are safe, and changed content is not silently dropped | Memory for keys; content dedupe would also block deliberate repeats such as "Good morning!" |
| Rate limit | GCRA per user | Fixed window; sliding log; token bucket | One number per user, smooth, atomic in Redis | Per user only; production adds per-IP and per-device limits and reputation |
| Edits | 30 minutes, 5 edits, every version kept | No edits; unlimited edits | Fixes typos without rewriting history | Likes and reposts carry over to text their givers never saw, hence the window and the history |
| Deletes | Tombstones | Hard deletes; a delete fan-out to timelines | Gone from every feed at once; conversations keep their shape | Storage until a purge job; legal erasure needs a real purge later |
| Reposts | A post that points to the original | A flag on the original; a copy | One kind of timeline entry, and undo is delete | One more lookup per repost when read |
| Who may reply | Set by the root for the whole conversation | Per post; none | One rule per conversation, as people expect | No control per branch |

### Fan-out and timelines

| Decision | Chosen | Alternatives | Why | Cost / when the alternative wins |
|---|---|---|---|---|
| Distribution | Hybrid push and pull | Push only; pull only | Bounded cost for posts and for reads | Two paths; a reader who follows many celebrities merges many outboxes |
| Push or pull for a post | Decided once and recorded on the post | Decided at read from the author's current status | No post lost when an author crosses the threshold | A former celebrity stays in every merge that includes them while their pulled posts exist (production trims pulled outboxes by age) |
| Fan-out | Two stages, batches of 1,000, in the background | One task per post; inline | Small retries, spread load, instant posting | Followers see a post after a delay |
| Following check at delivery | None: filtered at read | Check each recipient | The read check is needed anyway | A few wasted writes after unfollows |
| Inactive followers | Skipped, rebuilt on return | Push to everyone; evict by LRU | Saves writes and memory on dormant accounts | The first read after a long absence pays for a k-way merge |
| Timeline entries | Ids only, newest 800 | Copies of posts; unbounded | Small, and edits and deletes show at once | Every read hydrates posts; older posts only through profiles |
| Delivery | At least once into sets | Exactly once | Simple and robust | Repeated work on retries |

### Feeds and ranking

| Decision | Chosen | Alternatives | Why | Cost / when the alternative wins |
|---|---|---|---|---|
| Visibility | Checked for every entry when read | Enforced when written, by purging timelines | Correct under every race; privacy changes reach old posts | Graph lookups on every read; batched in production |
| Latest pages | Id cursors | Offsets; server-side cursors | Stable and stateless | No jumping to page 10 |
| Repost dedupe | Within a page | Across the whole scroll | The cursor stays stateless | A post can come back on a later page through another repost |
| Scan budget | 20 entries per item asked for | Unbounded scans; pre-filtered timelines | Bounded worst case | Short or empty pages are possible |
| Top feed | Sessions of up to 500 entries, frozen for 10 minutes | Re-ranking every page; ranking on write | Stable pages, one ranking per session | Memory per session; new posts appear only on refresh |
| Ranking | Engagement × affinity × decay, then greedy diversity | A learned model; chronological only | Explainable without training data | A learned model ranks better once there is engagement data |
| Affinity | Plain interaction counts | Decayed counts; learned embeddings | Simple | Never forgets: a friendship from two years ago weighs as much as today's |

### Privacy

| Decision | Chosen | Alternatives | Why | Cost / when the alternative wins |
|---|---|---|---|---|
| Where the rules live | One `Visibility` class | Rules in each service | One place to audit and test | Every read path depends on it, so it must be fast |
| Replies in restricted conversations | Also need the root's audience | Only the reply's own audience | No leaks of private conversations | A public reply is invisible to the replier's followers who cannot see the root |
| Reposting | Only public posts of public accounts | Allowed, inheriting the original's audience | A repost reaches the reposter's followers | Users cannot share a friend's followers-only post with mutual followers |
| Error messages | Unknown and hidden alike; "deleted" only to those who could have seen it | Precise errors | No probing for hidden posts | Vaguer messages; support needs internal tools to tell the cases apart |

### Trending

| Decision | Chosen | Alternatives | Why | Cost / when the alternative wins |
|---|---|---|---|---|
| Measure | Velocity against the previous 6 hours, smoothed | Raw counts; a z-score; moving averages | Finds what is rising | No daily or weekly seasonality: comparing with the same hour last week would catch "#monday every Monday" better |
| Counting | A Count-Min sketch per bucket | Exact maps; Space-Saving heavy hitters | Fixed memory | Overestimates under collisions, and a tag that never reaches a bucket's top 100 is never a candidate |
| One vote per user | A Bloom filter per bucket | Exact sets of pairs; HyperLogLog per tag | Fixed memory, never double counts | Undercounts by about 1%; HyperLogLog per tag counts distinct users mergeably, at a cost per tag |
| Window | 12 buckets of 5 minutes in a ring | Exact timestamps; decaying counters | Constant memory, lazy reset | Up to 5 minutes of lag |
| Concurrency | One lock | Shards by tag hash, merged | Simple | Throughput; production shards and merges the sketches |
| What counts | Public posts of public accounts, root included | Everything, filtered later | Trends never leak private conversations | A topic discussed mostly in private never trends |

### Notifications and consistency

| Decision | Chosen | Alternatives | Why | Cost / when the alternative wins |
|---|---|---|---|---|
| Grouping | On write, while unread | On read; none | An inbox holds few entries | A group keeps every actor; production keeps a count and the newest few names |
| Dedupe | A key per (type, post, actor), dropped with its notification | Keys with a time to live; none | Like, unlike, like again notifies once, in bounded memory | After 200 newer notifications, a like flapped again may notify again |
| Filtering | When read: blocks, mutes, deletions | When written only; purges on block | Later changes reach old notifications and can be undone | A cost on every inbox read |
| Listener failures | Isolated, kept as dead letters | Failing the write; retrying inline | A committed write stays committed | Dead letters need a replay job; here `check()` only reports them |
| Listener timing | Called after the write; fan-out on an executor | Everything asynchronous through a log | Deterministic and simple to test | The request waits for trending and notifications; production puts a log between them |

## 27. Interview Q&A

Follow-up questions an interviewer typically asks once the design is on the board. Try answering before reading the answer.

### Fan-out and feeds

#### Q1. Push or pull: how do you choose?

Both, by author. A push costs one timeline write per follower when the post is made; a pull costs one more source to merge on every read by every follower. For an account with 200 followers, pushing is 200 cheap writes in the background, and the post then costs nothing to read. For an account with 50 million followers, pushing is 50 million writes, most of them to people who will not open the app before the entry is trimmed. So accounts below the threshold (10,000 followers) are pushed and accounts above it are pulled. The most expensive post is then 10,000 writes, in ten background tasks. The most expensive read merges the reader's timeline, their own outbox and one outbox per celebrity they follow, usually a few dozen sources. This is the design Twitter described for its home timelines.

#### Q2. Why record `pulled` on each post instead of asking whether the author is a celebrity?

Because the answer changes and the posts do not. Suppose reads asked "is this author a celebrity now?" to decide whether to merge the author's posts. When a celebrity drops below the threshold, their earlier posts were never pushed into any timeline, and readers would stop merging them: the posts would vanish from every feed. Recording the decision on the post, when it is written, means every post is found the way it was distributed. Pushed posts are in timelines, and pulled posts are in the pulled outbox, which is merged as long as it has posts. `postsSurviveCelebrityTransitions` moves an author across the threshold both ways and checks every post is still seen.

#### Q3. How does an author see their own post before the fan-out finishes?

The read merges the reader's own outbox with their timeline. The outbox is written before `publish` returns, so the author's next read includes the post even if the fan-out has not started (read-your-writes). Followers see it once their timeline is written: eventual consistency, seconds in production. Writing the post into the author's own timeline instead would work too, but the outbox is already there, and it keeps timelines to other people's posts, which `check()` verifies.

#### Q4. Someone unfollows while a fan-out is in flight. Can they see the post?

No. The planner may already have put them in a delivery batch, and the delivery may write the entry after the unfollow purged their timeline (section 9). It does not matter, because timelines are hints. Every read checks that the reader still follows the entry's source, that they may see it, and that they have not muted the author. The purge on unfollow only frees space. The same reasoning covers blocks, switches to private and close-friends changes, so no write path has to be perfect for privacy to hold. `anUnfollowRacingAFanOutIsHiddenOnRead` reproduces the race step by step with a manual executor.

#### Q5. What happens to users who have not opened the app for months?

They get no pushed posts. A delivery that finds a follower inactive for 30 days marks their timeline stale and moves on. When they return, their first read takes the stale mark and rebuilds the timeline with a k-way merge of the outboxes of everyone they follow, stopping at capacity: O(F + C log F) for F followees and capacity C, however much those accounts posted. The rebuild adds to the timeline rather than replacing it, so a push that lands meanwhile is kept. Dormant accounts are a large share of every network, so skipping them saves both fan-out work and cache memory.

#### Q6. A worker crashes in the middle of a fan-out. What happens?

Its task runs again. The fan-out is a planning task that queues small delivery tasks, and a queue redelivers a task its worker did not acknowledge. Running a delivery twice writes ids into sets that already hold them, so nothing changes. A planner that crashes after queuing half its batches is rerun and queues all of them again; the repeats are harmless for the same reason. Order between batches does not matter either, because timelines sort by id. `deliveryRetriesAreIdempotent` runs a batch twice.

#### Q7. How do you page a feed that changes while the user scrolls?

With a cursor that names a position in the data, not a count. The latest feed's cursor is the last id scanned, and the next page reads strictly older ids, so new posts at the top never shift the pages below. The top feed ranks once and freezes the order in a session, so a post that gains likes does not jump onto a page already shown or off the next one. Follower lists page by handle. An offset (`?page=3`) would repeat a post whenever one arrived above it, and skip one whenever one above it was deleted.

#### Q8. Why do timelines hold ids instead of posts?

An id is 8 bytes; a post with its counts is closer to a kilobyte, and every post is copied into thousands of timelines. Ids also make edits and deletes free: the text is read when the page is built, so an edit shows everywhere at once, and a deleted post is skipped without touching a single timeline. And privacy is checked when the post is read, against the graph as it is now, rather than frozen into a copy. The cost is hydration: a page of 20 ids needs a multi-get of 20 posts, served by a post cache in production.

#### Q9. A user follows 3,000 celebrities. What happens on each read?

Their read merges 3,000 pulled outboxes. The heap starts with 3,000 heads, so a page costs about 3,000 reads plus O(log 3,000) per entry: noticeably heavier than a normal read, but bounded. Some mitigations:
- The threshold keeps celebrities rare, so such readers are rare too.
- `pulledFollowees` walks whichever is smaller: the reader's follows or the set of pulled authors.
- A production system can cache each heavy reader's merged celebrity stream for a minute, or merge only the celebrities the reader engages with and fold the rest in occasionally.
- It can also push celebrity posts to their most active followers only.

The design leaves room for all of these because the merge takes any list of sources.

#### Q10. A celebrity with 50 million followers posts. Walk through the load.

The write is one row in the posts table, one entry in the outbox and one in the pulled outbox, plus trending and mention notifications; there is no fan-out. The load moves to reads: millions of followers open their feeds and each merges this author's pulled outbox. That outbox becomes a hot key, so production keeps each celebrity's recent ids in a replicated cache and coalesces concurrent requests, which turns millions of reads into one per cache node. Counts on the post (likes, reposts) are hot too, and use sharded counters. Notifications to followers ("new post from") are not part of this design. A real system sends them to a sample of followers through a separate, rate-limited pipeline.

#### Q11. Why are replies hidden unless you follow both accounts?

A reply is half of a conversation. If Ben replies "The one by the station" to Ana's "Best bakery in town?", a reader who follows Ben but not Ana sees an answer to a question they never saw. So a reply reaches a home feed only if the reader also follows the account replied to, or wrote the reply, or is the one replied to. Anyone who may see the conversation can still open it from Ana's post and read the reply there. In the demo, Dev (who follows both) gets Ben's reply and Gil (who follows Ben only) does not.

### Ranking

#### Q12. How is the top feed ranked?

Each candidate gets score = engagement × affinity × freshness:
- engagement = 1 + ln(1 + likes + 2 reposts + 3 replies), damped so one viral post cannot drown the rest;
- affinity = 1 + ln(1 + interactions), where interactions counts how often the reader liked, replied to or reposted the author;
- freshness = 0.5^(age / 6 h), with age counted from when the entry reached the feed.

A greedy diversity pass then fills each position with the best remaining post whose author differs from the previous one. The weights are hand-set here. The structure (candidate generation, scoring, re-ranking for diversity) is what production rankers have, with a learned model as the scorer.

#### Q13. Why freeze a ranked session instead of re-ranking each page?

Because scores move while the reader scrolls. If page 2 were ranked afresh, a post from page 1 that gained likes could rank again on page 2 (a repeat), and a post that lost ground could drop from page 2 to page 1, which the reader has already passed (a skip). The session ranks up to 500 candidates once and pages through that order for 10 minutes. Each entry is re-checked as it is shown, so a post deleted or hidden since is skipped, and its place is taken by the next entry. After 10 minutes the cursor expires and the app refreshes. The cost is memory per session (500 ids) and posts that arrive during the session appearing only after a refresh.

#### Q14. How would you move to a learned ranking model?

1. Log what was shown and what the reader did (like, reply, repost, dwell time, hide).
2. Build features: the author's affinity with the reader, the post's engagement so far and its velocity, its age, media, the reader's history with similar posts.
3. Train a model to predict the probability of each action.
4. Score as a weighted sum of those probabilities, with weights the product team chooses.
5. Keep the shape of this design: generate candidates (here, the merge; later also accounts outside the network), score them with the model, re-rank for diversity and integrity, freeze a session.
6. Ship behind an A/B test with guardrail metrics: time spent, reports and hides, and the share of followed accounts the reader actually sees.

### Privacy and the graph

#### Q15. Where is privacy enforced, and why when reading?

In one class, `Visibility`, which every reader asks: feeds, profiles, conversations, notifications, replies, reposts and likes. It is asked when content is read because everything that decides visibility can change after a post is written: follows, blocks, privacy switches, close-friends lists. Enforcing it at write time would mean rewriting every affected timeline on every change, and any race (an unfollow during a fan-out) would leak. Checking at read time makes timelines hints that can be stale without harm. A block, a switch to private or a close-friends change applies to old posts at once, and nothing has to be purged for privacy's sake.

#### Q16. How do you avoid leaking that a hidden post exists?

- **The same answer for unknown and hidden.** An id that never existed and a post the reader may not see both give "This post is unavailable", so probing ids reveals nothing.
- **"Deleted" only for those who could have seen it.** "This post was deleted" is said only to readers who could have seen the post had it not been deleted; everyone else hears "unavailable".
- **No hint of a block.** A blocked user who tries to follow is told "You can't follow @ann", not why.
- **Conversations show placeholders.** A hidden post is shown as "This post is unavailable" only if visible replies hang below it, which the viewer sees anyway.
- **Hidden actors drop out of notifications.** Blocked or muted actors are removed from notifications when the inbox is read.

One deliberate leak: counts are global. A post's reply count includes replies some viewers cannot see, as on major networks, because per-viewer counts would cost a visibility check per reply.

#### Q17. Why can't private or followers-only posts be reposted?

A repost exists to carry a post to the reposter's followers, and a post its author limited is not meant to reach new people. The visibility check would still protect it, since a repost is visible only to those who may see the original. But the repost would then be a ghost to most of the reposter's followers, and it would still count toward the original's repost count and the reposter's profile. Refusing it up front ("Only public posts from public accounts can be reposted") is clearer. When an account goes private later, its existing reposts by others disappear for non-followers at once, because they are checked at read.

#### Q18. A public reply under a followers-only post: who sees it?

Only those who may see the conversation's root. A reply carries its own audience, but the root's audience applies too, otherwise a public reply would leak what a followers-only conversation is about, and quote its author. The root keeps governing after it is deleted: the check ignores the root's deletion flag for this purpose, so deleting the root does not suddenly publish the replies. Trending applies the same rule, so a hashtag in a public reply inside a private conversation does not count.

#### Q19. How do blocks interact with follows, timelines and notifications?

A block is a graph change and a read-time rule:
- **The graph.** Both users' locks are taken; follows both ways, requests both ways and close-friends membership are removed; new follows are refused both ways.
- **Timelines and notifications.** Listeners hear an unfollow for each cut edge, so the feed purges entries and unread follow notifications are taken back.
- **Reads.** Every read checks blocks: the blocked user sees none of the blocker's posts, not even through someone else's repost, and no notification from either side shows.
- **Likes.** A blocked user cannot like the blocker's posts, but can still unlike them.

Unblocking restores nothing, because silently re-following someone would surprise both users.

#### Q20. How do you avoid deadlocks when two users act on each other at once?

Any change involving two users takes both users' locks in a fixed order, by handle. `follow(ann, bob)` and `block(bob, ann)` both lock ann then bob, so neither can hold one lock while waiting for the other. Listeners are called only after the locks are released, so feed or notification code never runs inside a graph lock and cannot take a lock in the other order. Other locks (an author's write lock, a timeline, an inbox, trending) are each held alone and never nested with another service's. The concurrency tests run with timeouts, so a deadlock would fail them instead of hanging.

#### Q21. Why hysteresis on the celebrity threshold?

Without it, an account at 9,999 followers flips between push and pull with every follow and unfollow around 10,000. Each flip is safe, since posts record how they were distributed. But a stream of posts alternating between paths makes caching and capacity planning harder. With hysteresis, an account becomes a celebrity at 10,000 and returns to ordinary only below 5,000, so an account near the line stays on one path. The scrubber checks the flag against the count with both thresholds.

### Posts and ids

#### Q22. Why Snowflake ids, and what if the clock goes backwards?

Snowflake ids are 64 bits made by each server alone (41 bits of time, 10 of worker, 12 of sequence) and sort by time. The id is the post's key, its place in every timeline, and the cursor. If the clock steps back a little (NTP), the generator keeps issuing ids from the last millisecond it used, so ids never repeat or go backwards. If it steps back more than 5 seconds, the generator refuses until the clock catches up, because continuing would stamp a long stretch of posts with the wrong time; the load balancer sends traffic elsewhere meanwhile. When one millisecond's 4,096 ids run out, it borrows the next millisecond rather than spinning.

#### Q23. How do you make posting idempotent?

The client sends an idempotency key with each post and reuses it on retries. The server keeps, per author, key → (fingerprint of the content, post id) for 24 hours, and checks it under the author's write lock together with the rate limit and the insert, so two concurrent retries cannot both create a post. The same key with the same content returns the original post: no second fan-out, no second notification, no rate-limit charge. The same key with different content is refused, because returning the old post would silently drop the user's edit. Fan-out deliveries, likes and reposts are idempotent by construction (sets), so retries anywhere downstream are safe too.

#### Q24. How does the rate limiter work, and why GCRA?

GCRA keeps one number per user, the theoretical arrival time (TAT): when the next post would be due at the sustained rate. A post at time t is allowed if TAT − t ≤ (burst − 1) × interval, and moves TAT to max(TAT, t) + interval. It behaves exactly like a token bucket of `burst` tokens refilled every `interval`, but stores one timestamp instead of a count and a refill time, so Redis can apply it in one atomic operation. A fixed window allows double the rate across a window boundary, and a sliding log stores every request; GCRA has neither problem. The refusal tells the user how long to wait.

#### Q25. How do edits and deletes reach every feed?

They don't have to travel: timelines hold ids, and the post is read when the page is built. An edit adds a version and every feed shows the newest at once. A delete sets a tombstone flag, and every read skips the post; its reposts vanish too, because a repost is visible only while its original is. Nothing is fanned out. In production the post cache must be invalidated, by publishing an "edited" or "deleted" event that cache nodes consume, with a short time to live as a backstop. Edits do not touch trending, and they notify only newly mentioned users.

#### Q26. How do you count 280 characters?

As code points after NFC normalisation. Java strings are UTF-16, so an emoji outside the Basic Multilingual Plane is two `char`s; counting `char`s would charge it double. Without normalisation, "é" typed as "e" plus a combining accent would count twice. Code points are still not what people see: a family emoji is five code points joined by zero-width joiners, and a flag is two. Counting grapheme clusters (`BreakIterator`) matches perception. Real networks use weighted counts: some scripts count double, and URLs count as a fixed length after shortening. The choice is a product decision.

### Trending

#### Q27. How do you find trending tags without counting every tag exactly?

With fixed-size, mergeable structures per 5-minute bucket, in a ring of 84 buckets (an hour of window and six hours of baseline):
- A **Bloom filter** of (user, tag) pairs makes each user count once per tag per window, at about 9.6 bits per pair for a 1% false-positive rate.
- A **Count-Min sketch** estimates any tag's count in 2,048 × 4 counters, never below the truth.
- A list of each bucket's **100 heaviest tags** provides the candidates, because a sketch cannot list what it holds.

Ranking sums each candidate's estimates over the window and the baseline. The whole structure is about 6 MB, whatever the traffic, and old buckets are reset lazily when the ring wraps.

#### Q28. Why velocity instead of raw counts?

Raw counts would show the same big tags all the time: #news, #monday, #coffee. Trending means unusual, so each tag is compared with its own history: velocity = (mentions + 5) / (expected + 5), where expected is the previous six hours scaled to one hour. In the demo #coffee has 12 users, exactly its usual 12 an hour (velocity 1.00), and #eclipse has 7 users against none expected (velocity 2.40), so only #eclipse trends. The smoothing constant stops tiny tags from scoring infinity, and a minimum number of users stops two friends from starting a trend. Comparing with the same hour of the previous week would also remove daily and weekly cycles.

#### Q29. How do you stop one user, or a bot army, from pushing a tag?

One user counts once per tag per window, however often they post it. Edits do not count, so old posts cannot be rewritten into a campaign. A minimum number of distinct users is required, and velocity is smoothed. Only public posts of public accounts count. Against coordinated accounts, production adds more: weight users by account age and reputation, detect bursts of near-identical posts from new accounts, rate-limit per network and device, and let a trust and safety team remove a trend. Trends are also shown per region, which makes a global push more expensive.

#### Q30. How would you shard trending, and what about regions?

Shard by a hash of the tag. Each tag's sketch counters and its (user, tag) Bloom pairs then live on one shard, so a shard can rank its own tags. The global top k is the merge of each shard's top k, which is exact because the tags are partitioned. Regional trends are separate rings fed by posts from each region. Count-Min sketches add up cell by cell and Bloom filters OR together, so regions roll up into national and global views by merging, as long as every shard uses the same hash functions. That is why `Hashing` is fixed rather than seeded per process.

### Notifications, consistency and extensions

#### Q31. How does notification grouping work, and what about like spam?

Likes, reposts and follows merge while unread: a new like on a post with an unread like notification puts the liker first in that group and moves it to the top, rendered as "@gil, @fern and 2 others liked your post". Reading closes the group, and later likes start a new one. Each (type, post, actor) is delivered once, so like, unlike, like again does not notify three times. An unlike before the owner reads takes the actor out of the group, and an unlike after reading changes nothing, because what was seen stays seen. Blocked and muted actors, and deleted posts, are filtered when the inbox is read. The inbox keeps its 200 newest notifications, and their dedupe keys go with the rest.

#### Q32. A listener fails. What happens to the post?

Nothing: the post was committed before any listener ran. `Listeners` calls each listener in its own try block. A failure is recorded as a dead letter ("published ORIGINAL <id> by @ana: search index unreachable"), and the listeners after it still run, so a broken notification service neither turns the post into an error nor stops the fan-out. `check()` reports dead letters. In production the post and an event are written in one transaction (transactional outbox), and each consumer reads a log from its own offset and retries until it succeeds. Consumers are idempotent (sets, dedupe keys), so a replay is safe.

#### Q33. How would you delete an account?

In two phases:
1. **Deactivate.** Set a flag that `Visibility` treats like a block from everyone, so the account and all its posts disappear at once. Keep a grace period (30 days, say) in which the user can come back.
2. **Purge.** An asynchronous job removes the edges, emitting unfollow events so timelines and notifications clean up. It removes likes and reposts (adjusting counts) and posts, which become tombstones and then disappear from conversations. It deletes media from storage and the CDN, and removes the account from search and caches.

Legal holds can pause the purge. Trend counts are aggregate and anonymous and can stay. Replies by others to the deleted posts remain, under placeholders.

#### Q34. How would you add search?

As another listener, feeding an inverted index (the [online-bookstore](../online-bookstore/) module builds one). Index the text, hashtags, author and time of each post, and update or remove documents on edit and delete events. Recency matters more than anywhere else, so the index is real time and ranking weighs freshness and engagement (Twitter's Earlybird is this design). Privacy is the hard part:
- the simple, common choice is to index only public posts of public accounts, and drop documents when an account goes private;
- searching followers-only posts needs a visibility filter per result at query time, which is expensive.

#### Q35. How would you run this in several regions?

Each user has a home region where their writes go. Posts, edges and events replicate asynchronously to the other regions through the log, and each region builds timelines for the users it serves from its copy of the log, so reads are local. Snowflake ids reserve a few bits for the region, so ids stay unique. Cross-region lag shows up as a follower in another region seeing a post a little later, which a feed tolerates. The read-time privacy check runs against the local graph copy, so a block made in one region takes effect elsewhere after replication lag; for blocks this window is kept small by sending them on a priority stream.

#### Q36. How do you know the system is correct?

Every service has a `check()` that recomputes its invariants from the data:
- follows recorded on both sides, counts equal to set sizes, no edge across a block, close friends who follow, celebrity flags that match counts;
- reply counts equal to live replies, a repost index matching live reposts, edits within the limit;
- timelines within capacity, holding no unknown, pulled or own posts;
- notification groups unique, never empty, and dedupe keys matching what is kept;
- no undelivered events.

Every test calls `assertConsistent()` at the end, and the concurrency tests call it after thousands of random operations. They also check that no reader was ever shown a post they may not see. In production the same idea runs as reconciliation jobs: sample timelines against the graph, recount followers, compare sketches with exact counts on a sample.

#### Q37. How would you add direct messages, media, stories, ads and moderation?

- **Direct messages.** A separate service. Conversations are partitioned by conversation id and messages ordered by Snowflake id. Delivery goes over a persistent connection with read receipts. Blocks apply. Messages are end-to-end encrypted if required, which rules out server-side search.
- **Media.** Uploaded to object storage through signed URLs, transcoded asynchronously and served by a CDN. The post holds media ids. A post waits in a pending state until its media is ready, or publishes with placeholders.
- **Stories.** Posts with a 24-hour time to live and a viewers list, pushed to a separate tray per user. The tray is a small pull-merge of followed accounts with unseen stories.
- **Ads.** Another candidate source for the ranked feed, inserted at fixed slots by an ads ranker with frequency caps. The organic ranking is left alone.
- **Moderation.** Listeners on post events run classifiers and send borderline posts to a review queue. A takedown is a tombstone with a reason, and repeat offenders get stricter rate limits.

## 28. Complexity

| Operation | Time |
|---|---|
| Follow, unfollow, approve, block | O(log n) set operations under two locks, for sets of size n |
| Go public with R pending requests | O(R log n) |
| Follower page of size L | O(log n + L) |
| Publish | O(text length) to parse, O(log P) to insert into the outbox, then the listeners; the fan-out runs in the background |
| Fan-out to F recipients | O(F log C) timeline inserts for capacity C, in about F / 1,000 tasks |
| Backfill on follow, purge on unfollow | O(B log C) for B backfilled posts; O(C) |
| Latest page of size L from k sources | O(k log k) to start the merge, then O(log k) per entry, at most 20L entries, each checked with O(1) lookups |
| Rebuild a stale timeline | O(F + C log F) for F followees |
| Open a top session of S entries | The merge as above for up to 20S entries, O(S log S) to rank, and O(S) to O(S²) for the diversity pass (quadratic only when one author dominates) |
| Later top page of size L | O(L) |
| New posts count | At most 99 × 20 entries |
| Profile page | O(log P + entries scanned) |
| Like, unlike, repost | O(1), plus a publish for a repost |
| Edit | O(text length + versions) |
| Delete | O(1); reads skip the tombstone |
| Conversation | O(posts in it) |
| Record T tags | O(T × 23 × k) Bloom lookups (the buckets sharing a window with the event's), O(T × d) sketch updates, and O(c) when a candidate is replaced, for c candidates per bucket |
| Trending top k | O(12c) candidates, each estimated over 84 buckets in O(d), then a sort |
| Deliver a notification | O(N) to find an unread group in an inbox of N ≤ 200 |
| Read an inbox | O(N × actors per notification) |
| Snowflake id | O(1) |
| Memory | O(users + edges + posts + likes + active users × C timeline ids + users × 200 notifications); trending is fixed |

## 29. Interview Plan (60-90 min)

| Minutes | Focus |
|---|---|
| 0-8 | Clarify: directed follows, post rules, the two feeds, privacy features, celebrities, trending, notifications, scale. |
| 8-15 | Entities, APIs and ids: users, the graph, posts, timelines; Snowflake ids and why they sort. |
| 15-35 | Feeds: push, pull and the hybrid; the `pulled` flag; two-stage fan-out; read-your-writes; inactive users; read-time checks; cursors and the scan budget. |
| 35-45 | Privacy and the graph: one visibility policy, private accounts, blocks, replies that inherit the root's audience, reposts, leak-free errors, pair locks. |
| 45-53 | Ranking: engagement, affinity, freshness, diversity, frozen sessions. |
| 53-65 | Trending: velocity, the bucket ring, Bloom filters, Count-Min sketches, candidates, late events, what counts. |
| 65-75 | Notifications, idempotency keys, the rate limiter, edits and deletes. |
| 75-90 | Scale: Redis timelines, the log, hot celebrity keys, sharding the graph and trending, multiple regions, reconciliation. |

## 30. Project Structure and How to Run

```
social-media-platform/
├── src/main/java/com/lld/socialmedia/
│   ├── SocialMediaDemo.java, SocialPlatform.java, Settings.java, Listeners.java, SocialException.java
│   ├── id/        Snowflake
│   ├── user/      UserService, User
│   ├── graph/     SocialGraph, GraphListener, FollowResult
│   ├── post/      PostService, PostStore, Post, Draft, PostView, ThreadLine, Visibility, Audience, ReplyPolicy,
│   │              TextParser, RateLimiter, PostListener
│   ├── feed/      FeedService, Timeline, KWayMerge, Ranker, Affinity, FeedItem, FeedPage
│   ├── trend/     TrendingService, TrendListener, TrendSettings, Trend, BloomFilter, CountMinSketch, Hashing
│   └── notify/    NotificationService, Notification, NotificationType
└── src/test/java/com/lld/socialmedia/
    ├── support/                MutableClock, ManualExecutor, TestPlatform
    ├── SnowflakeTest.java      (ordering and decoding, overflow, clock steps, worker ids, range scans)
    ├── TextTest.java           (hashtags, mentions, length, blank text, handles)
    ├── GraphTest.java          (follows, requests, blocks, follower removal, close friends, hysteresis,
    │                            going public, paging, mutes)
    ├── PostTest.java           (keys, rate limits, reposts, reply policy, edits, deletes, conversations,
    │                            failing listeners, likes)
    ├── FeedTest.java           (batched push, read-your-writes, pull, transitions, inactive users, backfill,
    │                            races, retries, replies, repost dedupe, cursors, scan budget, new posts,
    │                            bounds, profiles)
    ├── PrivacyTest.java        (private accounts, followers-only, close friends, blocks, replies, going private)
    ├── RankingTest.java        (engagement, affinity, diversity, frozen sessions, expiry, deletions)
    ├── TrendingTest.java       (velocity, one vote per user, the sliding ring, late events, minimum users,
    │                            what counts, Count-Min, Bloom)
    ├── NotificationTest.java   (grouping, silence, flapping, read groups, mentions, later blocks, follows, bounds)
    └── ConcurrencyTest.java    (graph contention, exactly-once counting, the whole platform under load)
```

```bash
mvn -pl social-media-platform test
mvn -q -pl social-media-platform compile exec:java
```

An excerpt of the demo's output:

```
== 3. Hybrid fan-out: push for most, pull for celebrities ==
ana posts; 1 fan-out task waiting
  ana already sees the post: [ana: Morning all]; ben does not yet: []
  fan-out ran 3 tasks (1 plan, then deliveries to 3 followers in batches of 2): ben sees [ana: Morning all]; timeline writes 3
town_crier posts (pulled: true): timeline writes still 3; ben's read merges it in: [town_crier: Storm warning tonight, ana: Morning all]

== 4. Inactive followers: skipped by fan-out, rebuilt by a k-way merge on return ==
31 days on, cara posts; eli's timeline stale: true, entries: 1
eli returns; rebuilds so far 1; feed: [cara: Back from the mountains, cara: Packing for the mountains, town_crier: Storm warning tonight]

== 6. The top feed: engagement x affinity x freshness, diversity, frozen sessions ==
kai's latest: [pia: Quiet morning, omar: New mural on Dock Street, nora: Ferry photos, nora: Ferry timetable changes]
kai's top:    [omar: New mural on Dock Street, nora: Ferry timetable changes, pia: Quiet morning, nora: Ferry photos]
10 minutes later page 2's cursor says: "This feed has expired: refresh to see the latest posts"

== 7. Privacy: audiences, close friends, protected replies, going private ==
close-friends post: lena sees it true, milo (a follower) false
ana takes lena off the list: lena now sees it false
ben's public reply to ana's followers-only post: gil (follows ben, not ana) sees it false; cara (follows ana) true
ivo goes private: june (not a follower) still sees it: false; reposting it: "This post is unavailable"

== 9. Trending: velocity over volume, one vote per user, public posts only ==
this hour: 12 users post #coffee; 7 post #eclipse, ana twice, plus milo to followers only
mentions: #coffee 12, #eclipse 7
trending #eclipse: 7 users, 0.0 expected, velocity 2.40
#coffee is bigger but normal for the hour (12 expected, velocity 1.00 < 1.5), so it does not trend

== 11. Retries, rate limits and failing listeners ==
same key twice -> same post: true; same key, other text: "The key req-7 was already used for a different post"
a 4th post within the burst of 3: "You are posting too fast: try again in 10 s"
a failing listener does not fail the post; kept for replay: published ORIGINAL <id> by @ana: search index unreachable

== 12. Consistency check ==
all invariants hold
```
