# <span style="color:hsl(339,80%,58%)">Social Media Platform: follow-up questions</span>

What an interviewer tends to ask after the explanation in [README.md](README.md). The last column of the first table names the test that shows the answer.

---

<a id="table-of-contents"></a>
## <a name="h-00-table-of-contents"><img src="images/icons/heading/FOLLOW-UPS/00-table-of-contents.svg" height="36" align="middle" alt="Table of contents"></a>

1. [Edge cases](#1-edge-cases)
2. [Ranking the top feed](#2-ranking-the-top-feed)
3. [Trending hashtags](#3-trending-hashtags)
4. [Notifications](#4-notifications)
5. [Design choices and their price](#5-design-choices-and-their-price)
6. [Questions and answers](#6-questions-and-answers)

---

<a id="1-edge-cases"></a>
## 1. <a name="h-01-edge-cases"><img src="images/icons/heading/FOLLOW-UPS/01-edge-cases.svg" height="36" align="middle" alt="Edge cases"></a>

<img src="images/tables/FOLLOW-UPS/edge-cases.webp" width="671" alt="Table: Edge cases (Privacy, an account goes private?, ...and somebody still has a notification about a post?, someone answers publicly to a followers-only post?, a stranger tries to edit or delete a hidden post?, a …)">

<details><summary>Table as text (to search, copy and use the links)</summary>

<!-- title: Edge cases -->
| What if... | Then | Test |
|---|---|---|
| **Privacy** | | |
| an account goes private? | Old posts and their reposts disappear for non-followers at once | `goingPrivateHidesPostsAtOnce` |
| ...and somebody still has a notification about a post? | It disappears too, or it would show the text | `oldNotificationsFollowTheGraph` |
| someone answers publicly to a followers-only post? | Only people who may see that post see the answer, even after the post is deleted | `repliesInheritTheRootsAudience` |
| a stranger tries to edit or delete a hidden post? | "This post is unavailable", without the author's name | `editAndDeleteDoNotNameAHiddenAuthor` |
| a friend is taken off the close-friends list? | They no longer see the posts they saw before | `closeFriendsPostsFollowTheList` |
| somebody reposts a followers-only post? | Refused | `onlyPublicPostsCanBeReposted` |
| **Feed** | | |
| two people repost the same post? | It appears once on a page | `repostsOfOnePostAppearOnce` |
| new posts arrive while the reader scrolls? | The next page continues below the last post shown | `latestPagesAreStableUnderNewPosts` |
| an account crosses the celebrity limit? | No post is lost, in either direction | `postsSurviveCelebrityTransitions` |
| an account moves around the limit? | It becomes a celebrity at 10,000 followers, and stops being one only below 5,000 | `celebrityStatusHasHysteresis` |
| nearly everything in a timeline is hidden? | A page looks at no more than 20 entries per post asked for. It may be short, but has a cursor | `pagesHaveAScanBudget` |
| **Posts** | | |
| a reply is sent twice, and the first post is deleted in between? | The second try still returns the first reply | `aRetriedReplySurvivesItsParentsDeletion` |
| a post in the middle of a conversation is deleted? | A placeholder stays if there are visible replies below | `threadsKeepTheirShape` |
| somebody posts too fast? | 10 at once, then one every 30 seconds | `postsAreRateLimited` |
| the clock of a server goes back? | Up to 5 seconds, ids continue from the last one. Beyond that, no ids until the clock has caught up | `aSmallClockStepBackIsRiddenOut`, `aLargeClockStepBackIsRefused` |

</details>

**What the model leaves out:**

- The counts on a post include replies that this reader can't see. A check per reply would cost too much.
- One post can come back on a later page, because someone else reposted it as well.
- `thread`, `unlike` and `undoRepost` answer differently for a hidden post than for an unknown id. Somebody who tries ids can learn that a post exists, but not what it says or who wrote it.
- Copying ends at 800 ids. Older posts are found on the profiles.
- Events a listener failed on are kept, but nothing sends them again.

<a id="2-ranking-the-top-feed"></a>
## 2. <a name="h-02-ranking-the-top-feed"><img src="images/icons/heading/FOLLOW-UPS/02-ranking-the-top-feed.svg" height="36" align="middle" alt="Ranking the top feed"></a>

`Ranker` gives each post a score from three questions: How much do people react to it? How close is the reader to the author? How old is it?

```
score = (1 + ln(1 + likes + 2 x reposts + 3 x replies))
      x (1 + ln(1 + how often the reader reacted to this author))
      x 0.5 ^ (age / 6 hours)
```

The logarithm keeps one very popular post from drowning everything else. After 6 hours, half of the score is left. Then a second pass avoids two posts by one author in a row, as long as somebody else is waiting.

Scores change all the time, so pages would overlap if each one were ranked again. That's why `top` ranks up to 500 posts once, keeps this order for 10 minutes and reads the pages from it. Whether the reader may see a post is still checked on each page.

<a id="3-trending-hashtags"></a>
## 3. <a name="h-03-trending-hashtags"><img src="images/icons/heading/FOLLOW-UPS/03-trending-hashtags.svg" height="36" align="middle" alt="Trending hashtags"></a>

"Trending" doesn't mean "used a lot". #monday is used a lot every Monday. It means **much more than usual**: the users in the last hour, compared with the hours before.

```
velocity = (users in the last hour + 5) / (users expected from the 6 hours before + 5)
```

A tag needs at least 10 users and a velocity of 1.5. The 5 keeps a tag with two users from looking like an explosion.

The hard part is memory, because there are millions of tags and users. `TrendingService` cuts the time into pieces of 5 minutes and uses two structures of fixed size for each:

- A **Bloom filter** answers "did this user already use this tag?" It never forgets anyone, but in about 1 of 100 cases it says yes by mistake, and that user isn't counted. So nobody can push a tag by posting it 100 times.
- A **count-min sketch** counts the tags in a small table. Tags may share a counter, so a count can be too high, but never too low.

Only public posts of public accounts count. The same is true for reposts: a repost by a private account doesn't count. Otherwise the trends would tell what private accounts talk about.

In an interview, begin with two exact maps. Mention the two structures when the question about memory comes.

<a id="4-notifications"></a>
## 4. <a name="h-04-notifications"><img src="images/icons/heading/FOLLOW-UPS/04-notifications.svg" height="36" align="middle" alt="Notifications"></a>

- **Grouping.** Likes for one post become one line, "@cy, @bob and 2 others liked your post", as long as it is unread. After reading, a new line starts.
- **No flood.** Like, unlike and like again gives one notification. An unlike before the reader has looked takes it back.
- **Silence.** Nobody hears about their own actions, or from accounts they block or mute.
- **Checked twice.** Once when the notification is made, so a mention in a post you can't see tells you nothing. And again when the inbox is read, because the post may be hidden by now.

The inbox keeps the newest 200.

<a id="5-design-choices-and-their-price"></a>
## 5. <a name="h-05-design-choices-and-their-price"><img src="images/icons/heading/FOLLOW-UPS/05-design-choices-and-their-price.svg" height="36" align="middle" alt="Design choices and their price"></a>

<img src="images/tables/FOLLOW-UPS/design-choices-and-their-price.webp" width="860" alt="Table: Design choices and their price (Push and pull, Check at reading, Ids in timelines, Deleted posts stay as an empty mark, Id with the time inside, Two limits for celebrities, Locks on both accounts, in fixed order)">

<details><summary>Table as text (to search, copy and use the links)</summary>

<!-- title: Design choices and their price -->
| Choice | Instead of | Why | The price |
|---|---|---|---|
| Push and pull | only one of them | Cheap for normal posts and for celebrities | Two paths to understand and to test |
| Check at reading | clean up the timelines | Right at any moment, for old posts too | Work on every read |
| Ids in timelines | copies of posts | Small. An edit or a delete shows everywhere at once | Each read has to fetch the posts |
| Deleted posts stay as an empty mark | remove them | Conversations keep their shape | The text must really be erased some day |
| Id with the time inside | a random UUID | Sorting and paging come for free | Servers need their own number and a good clock. The id shows when a post was written |
| Two limits for celebrities | one | An account near the limit doesn't change with each follower | One more number to choose |
| Locks on both accounts, in fixed order | one lock for the graph | Other people's follows go on | Each change needs the same careful order |

</details>

<a id="6-questions-and-answers"></a>
## 6. <a name="h-06-questions-and-answers"><img src="images/icons/heading/FOLLOW-UPS/06-questions-and-answers.svg" height="36" align="middle" alt="Questions and answers"></a>

**Which design patterns are in here?**

- **Observer:** `PostListener` and `GraphListener`. `PostService` doesn't know the feed, the trends or the notifications.
- **Strategy, without an interface:** push or pull is one flag on the post. Two classes would only hide an `if`.
- **Iterator:** `KWayMerge` merges many sorted lists and reads only as much as the page needs.
- **Facade:** `SocialPlatform` builds the parts and connects them.

**How does the merge of many outboxes work?**
Put the newest post of each outbox into a heap. Take the newest one out, and put the next one of the same outbox in. For a page of 20 posts out of 2,000 outboxes, that reads about 2,020 ids.

**A celebrity follows nobody back and posts once. What does it cost?**
One write. Each follower's next read finds the post in the celebrity's outbox. That outbox is read very often, but it is the same small list for everyone, so it is easy to cache.

**Why isn't the celebrity limit a problem for somebody who follows 3,000 celebrities?**
It is the expensive case, with 3,000 lists to merge. Few people do it. If it hurts, the merged result can be kept for a minute.

**Why must a reply check the first post of the conversation?**
"Congratulations on the new job, Ann!" says enough. If Ann told only her followers, the answer must not go further than her post.

**How would you delete an account?**
Hide it first, with one flag that `Visibility` checks. The feeds are right at once. The posts, likes and follows are then erased in the background.

**How would you add search?**
As one more `PostListener` that fills a search index. The results go through `Visibility` like everything else.

**How do you count 280 characters?**
Not with `length()`, which counts most emojis as two. `TextParser` first brings accented letters into one common form and then counts code points, so "é" and a simple emoji count once. A family emoji still counts as several, because it is built from several.

**How do you stop a group of fake accounts from pushing a hashtag?**
One user counts once per tag and hour, but a thousand fake users count a thousand times. Real systems give new accounts less weight, look for many nearly equal posts, and let a person take a trend down.

**What would you leave out in a 45-minute interview?**
Trends, ranking, notifications, edits and the rate limit. Keep the graph, posting, the timelines and the check at reading.
