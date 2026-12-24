# <span style="color:hsl(201,80%,58%)">Social Media Platform</span>

Design a social network for short posts: people follow each other, post, reply, repost and like, and each of them reads a feed made from the accounts they follow.

**The design in one breath:** when somebody posts, the post's id is copied into the timeline of each follower, so reading a feed is cheap. For accounts with very many followers that would be too many copies, so their posts are fetched when a follower reads. Copies get old: people unfollow, block, go private. So a timeline is only a hint, and every post is checked again at the moment it is shown. One class makes that decision for the whole platform.

This page is the explanation you can give aloud. The questions that usually come next are in [FOLLOW-UPS.md](FOLLOW-UPS.md), with chapters on ranking, trending hashtags and notifications.

---

<a id="table-of-contents"></a>
## <a name="h-00-table-of-contents"><img src="images/icons/heading/README/00-table-of-contents.svg" height="36" align="middle" alt="Table of contents"></a>

1. [Requirements](#1-requirements)
2. [The main objects](#2-the-main-objects)
3. [The decisions that matter](#3-the-decisions-that-matter)
4. [How a post reaches a feed](#4-how-a-post-reaches-a-feed)
5. [When things happen at once](#5-when-things-happen-at-once)
6. [What changes at scale](#6-what-changes-at-scale)
7. [Run it](#7-run-it)

---

<a id="1-requirements"></a>
## 1. <a name="h-01-requirements"><img src="images/icons/heading/README/01-requirements.svg" height="36" align="middle" alt="Requirements"></a>

- **Follow** other accounts. A private account approves its followers.
- **Post** up to 280 characters, reply, repost, like, edit for 30 minutes, delete.
- **Read** a home feed, newest first or ranked, page by page.
- **Limit** who sees a post: everyone, followers, or close friends. Block or mute an account.
- **Never** show a post to somebody who may not see it, whatever happens at the same time.

Assumptions to agree on first:

- Following is one-way. Many people read, few post.
- Authors see their own post at once. Followers may see it some seconds later.
- A reply shows up in the feed only if the reader also follows the account it answers.
- Messages, pictures, search and ads are out of scope.

<a id="2-the-main-objects"></a>
## 2. <a name="h-02-the-main-objects"><img src="images/icons/heading/README/02-the-main-objects.svg" height="36" align="middle" alt="The main objects"></a>

```mermaid
classDiagram
    class PostService {
        +publish(draft) Post
        +repost(user, postId) Post
        +like(user, postId) boolean
        +delete(user, postId) boolean
    }
    class SocialGraph {
        +follow(follower, followee) FollowResult
        +block(blocker, target)
        +follows(follower, followee) boolean
        +isCelebrity(handle) boolean
    }
    class FeedService {
        +latest(user, cursor, limit) FeedPage
        +top(user, cursor, limit) FeedPage
        +profile(viewer, author, cursor, limit) FeedPage
    }
    class Visibility {
        +canSee(viewer, post) boolean
        +canReply(user, parent) boolean
    }
    class PostStore {
        +outbox(author) NavigableMap
        +pulledOutbox(author) NavigableMap
    }
    class Timeline {
        ids
        stale
    }
    class PostListener {
        <<interface>>
        +published(post)
        +liked(user, post)
        +deleted(post)
    }
    PostService --> PostStore
    PostService --> Visibility
    PostService --> PostListener
    PostListener <|.. FeedService
    FeedService *-- Timeline
    FeedService --> PostStore
    FeedService --> Visibility
    Visibility --> SocialGraph
```

- `SocialGraph` knows who follows, blocks or mutes whom.
- `PostService` writes posts and `PostStore` keeps them. The **outbox** of an account is everything it posted, newest first.
- `FeedService` keeps one `Timeline` per reader: up to 800 post ids, not copies of posts.
- `Visibility` is the one place that decides who may see a post.
- `PostListener` tells other parts about a new post. The feed listens to it, and so do notifications and trending hashtags.

<a id="3-the-decisions-that-matter"></a>
## 3. <a name="h-03-the-decisions-that-matter"><img src="images/icons/heading/README/03-the-decisions-that-matter.svg" height="36" align="middle" alt="The decisions that matter"></a>

### Push, pull, or both

There are two simple ways to build a feed, and each breaks at one end:

- **Push:** copy each new post into the timelines of all followers. Reading is one lookup. But one post by an account with 50 million followers costs 50 million writes.
- **Pull:** keep only the outboxes, and merge them when somebody reads. Writing is free. But a reader who follows 2,000 accounts merges 2,000 lists on every refresh.

So this design does both. Posts of ordinary accounts are pushed. From 10,000 followers on, an account is a "celebrity" and its posts are pulled. A read then merges one timeline and the few outboxes of celebrities the reader follows.

Each post remembers how it was sent (`Post.pulled`). Asking "is the author a celebrity now?" at read time would lose posts: when an account drops below the limit, its older posts are in nobody's timeline.

### A timeline is a hint, the check at reading is the truth

A copy tells who followed whom **when the post was written**. The reader may have been blocked since then. Cleaning up all the copies each time would be slow, and never quite in time.

So `FeedService` asks again for each entry it is about to show: Do they still follow? Is the account muted? Does `Visibility.canSee` allow it? That makes privacy changes work at once, for old posts too, without touching a single timeline.

It also makes the rest simple. A copy too many does no harm, so the copying can run in the background, be repeated after a crash, and overlap with an unfollow.

### One class decides who sees what

Feeds, profiles, conversations, replies, likes and notifications all ask `Visibility`. Its rules, in short:

- A deleted post is seen by nobody, and a block hides everything both ways.
- A private account shows its posts to approved followers only. Then the post's own audience counts.
- A reply is seen only by those who may see the first post of the conversation. Otherwise a public answer would give away a private post.
- A repost never shows the original to anybody who couldn't see it before.

The messages are careful, too. A hidden post and one that never existed both give "This post is unavailable".

### Ids that sort by time

A feed is "the newest ids first", so the id itself should contain the time. `Snowflake` makes a 64-bit number from the milliseconds, the number of the server and a counter. Servers don't have to ask each other, and "everything older than this post" is one range in a sorted map.

This also gives stable pages. The cursor is the last id shown, and the next page starts below it. With page numbers, three new posts at the top would shift the list, and the reader would see three posts twice.

<a id="4-how-a-post-reaches-a-feed"></a>
## 4. <a name="h-04-how-a-post-reaches-a-feed"><img src="images/icons/heading/README/04-how-a-post-reaches-a-feed.svg" height="36" align="middle" alt="How a post reaches a feed"></a>

```mermaid
sequenceDiagram
    actor A as Ann
    participant P as PostService
    participant F as FeedService
    participant T as Timeline of Bob
    participant V as Visibility
    actor B as Bob
    A->>P: publish("Hello")
    Note over P: id, store, outbox of Ann
    P->>F: published(post)
    P-->>A: done
    Note over F: in the background, 1,000 followers per task
    F->>T: add(post id)
    B->>F: latest(first page)
    F->>T: newest ids
    Note over F: merge with Bob's own posts and with celebrities he follows
    F->>V: canSee(Bob, post), for each entry
    V-->>F: yes
    F-->>B: page and cursor
```

If Ann were a celebrity, the copying step would be missing. Her post would come in at the merge.

Bob's own posts are merged in as well, so he sees a new one at once, even if the background work is late.

What about people who don't open the app for a month? Copying to them is wasted work. They are skipped, and their timeline is marked `stale`. When they return, it is built once from the outboxes.

<a id="5-when-things-happen-at-once"></a>
## 5. <a name="h-05-when-things-happen-at-once"><img src="images/icons/heading/README/05-when-things-happen-at-once.svg" height="36" align="middle" alt="When things happen at once"></a>

- **An unfollow while a post is being copied.** The copy arrives after the unfollow, and the check at reading hides it (`anUnfollowRacingAFanOutIsHiddenOnRead`).
- **Unfollow and follow again, and the messages about it arrive in the wrong order.** The graph is the truth: if the follow exists, the posts are put back (`aLateUnfollowKeepsThePosts`).
- **One follows while the other blocks.** Both changes lock both accounts, always in alphabetical order, so they can't wait for each other for ever. A block never leaves a follow behind (`theGraphStaysConsistentUnderContention`).
- **The app sends a post twice.** The draft has a key, and the second one gets the first post back (`idempotencyKeysDeduplicateRetries`).
- **A copying task runs twice after a crash.** A timeline is a set of ids, so nothing is doubled (`deliveryRetriesAreIdempotent`).
- **A listener fails.** The post stands, the other listeners still run, and the event is kept (`aFailingListenerIsIsolated`).

`theWholePlatformStaysConsistentUnderLoad` posts, follows, blocks and reads at random, and checks that nobody ever sees a hidden post.

<a id="6-what-changes-at-scale"></a>
## 6. <a name="h-06-what-changes-at-scale"><img src="images/icons/heading/README/06-what-changes-at-scale.svg" height="36" align="middle" alt="What changes at scale"></a>

- **The background work** goes through a log such as Kafka. A new post is an event, and the feed, the notifications and the trends each read it at their own speed.
- **Timelines** are sorted sets in a cache, 800 ids each. Losing one is no disaster, because it can be built again.
- **Posts and outboxes** are database tables, split by author, with the id as sort order.
- **The follow graph** is stored in both directions: "who follows Ann" for the copying, "whom does Bob follow" for the reading.
- **The visibility check** runs for a whole page at once, with the reader's follows and blocks loaded only one time.
- **Celebrities** are read by everybody, so their newest posts are kept in the memory of each server.

<a id="7-run-it"></a>
## 7. <a name="h-07-run-it"><img src="images/icons/heading/README/07-run-it.svg" height="36" align="middle" alt="Run it"></a>

From the repository root:

```bash
mvn -pl social-media-platform verify                      # build and test
mvn -q -pl social-media-platform compile exec:java        # demo: feeds, privacy, trends, notifications
```

Start reading at `PostService.publish()`, then `FeedService.published()` and `FeedService.item()`, the check at reading, and then `Visibility`. This is the largest module, so don't try to write all of it in an interview. Write the graph, `publish`, the push into timelines and `latest` with its check. Add the pull for celebrities when it is asked for.
