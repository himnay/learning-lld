# <span style="color:hsl(339,80%,58%)">Online Bookstore: follow-up questions</span>

What an interviewer tends to ask after the explanation in [README.md](README.md). The last column of the first tables names the test that shows the answer.

---

<a id="table-of-contents"></a>
## <a name="h-00-table-of-contents"><img src="images/icons/heading/FOLLOW-UPS/00-table-of-contents.svg" height="36" align="middle" alt="Table of contents"></a>

1. [Edge cases](#1-edge-cases)
2. [Design choices and their price](#2-design-choices-and-their-price)
3. [Questions and answers](#3-questions-and-answers)
4. [Search, ratings and recommendations](#4-search-ratings-and-recommendations)

---

<a id="1-edge-cases"></a>
## 1. <a name="h-01-edge-cases"><img src="images/icons/heading/FOLLOW-UPS/01-edge-cases.svg" height="36" align="middle" alt="Edge cases"></a>

**Buying**

<img src="images/tables/FOLLOW-UPS/edge-cases.webp" width="700" alt="Table: Edge cases (eight people want the last copy?, one book of three is sold out?, the card is declined?, the provider doesn't answer?, the customer clicks twice?, the mail server is down?, the same e-book is …)">

<details><summary>Table as text (to search, copy and use the links)</summary>

<!-- title: Edge cases -->
| What if... | Then | Test |
|---|---|---|
| eight people want the last copy? | One gets it | `theLastCopyGoesToOneShopper` |
| one book of three is sold out? | The order isn't placed, and nothing stays reserved | `aFailedLineUndoesTheOthers` |
| the card is declined? | The same, and the key can be used again | `aDeclinedCardKeepsNothing` |
| the provider doesn't answer? | The charge is undone. A second try charges once | `aLostAnswerAtCheckoutGivesTheMoneyBack` |
| the customer clicks twice? | They get the same order | `aRetryReturnsTheSameOrder` |
| the mail server is down? | The order stands, only the message is missing | `aFailingNotifierDoesNotUndoAnOrder` |
| the same e-book is bought in two tabs? | One order | `twoTabsCannotBuyTheSameEbook` |

</details>

**Waiting**

<img src="images/tables/FOLLOW-UPS/what-if-then-test.webp" width="860" alt="Table: What if..., Then, Test (the first in the queue needs two copies and one arrives?, a new customer comes at that moment?, someone orders on release day before the job has run?, the price drops before the …)">

<details><summary>Table as text (to search, copy and use the links)</summary>

| What if... | Then | Test |
|---|---|---|
| the first in the queue needs two copies and one arrives? | It waits for them | `backordersAreServedInOrder` |
| a new customer comes at that moment? | They can't have it | `newOrdersDoNotJumpTheQueue` |
| someone orders on release day before the job has run? | They queue behind the preorders | `anOrderBeforeTheReleaseJobQueuesBehindPreorders` |
| the price drops before the release? | The lowest price counts | `thePriceIsTheLowestSinceTheOrder` |
| the provider fails on release day? | The next run charges again, once in total | `aProcessorOutageDuringReleaseIsRetriedSafely` |
| the customer cancels after such a failure? | The charge is undone | `cancellingAfterALostAnswerGivesTheMoneyBack` |
| the book is withdrawn from sale? | Whoever still waits gets the money back | `aWithdrawnEditionCancelsWhatIsWaiting`, `aWithdrawalDuringALostAnswerCancelsThePreorder` |

</details>

**Cancelling and returning**

<img src="images/tables/FOLLOW-UPS/what-if-then-test-2.webp" width="700" alt="Table: What if..., Then, Test (a line is cancelled?, the provider is down just then?, the e-book was already downloaded?)">

<details><summary>Table as text (to search, copy and use the links)</summary>

| What if... | Then | Test |
|---|---|---|
| a line is cancelled? | The money goes back and the copy goes to the next in the queue. Shipping is refunded with the last printed book | `cancellingRefundsAndPassesCopiesOn` |
| the provider is down just then? | The cancellation counts, and the refund follows | `refundsFollowWhenTheProcessorIsBack` |
| the e-book was already downloaded? | It can't be returned | `anEbookCanBeReturnedUntilDownloaded`, `aReturnAndADownloadCannotBothWin` |

</details>

**E-books**

<img src="images/tables/FOLLOW-UPS/what-if-then-test-3.webp" width="700" alt="Table: What if..., Then, Test (someone passes the download link on?, the e-book was returned after the link was made?, many people share one account?)">

<details><summary>Table as text (to search, copy and use the links)</summary>

| What if... | Then | Test |
|---|---|---|
| someone passes the download link on? | It works once and for five minutes, and the file carries the buyer's name | `aSignedLinkDownloadsOnce`, `tamperedOrExpiredLinksAreRefused` |
| the e-book was returned after the link was made? | The link is refused | `aLinkDiesWithItsLicenceOrDevice` |
| many people share one account? | Five devices, and two changes in 30 days | `devicesAreLimited`, `removingDevicesIsRateLimited` |

</details>

**What the model leaves out:**

- Everything is in memory. After a crash in the middle of a payment, a real system finds the open orders in the database and asks the provider about them.
- A charge that reaches the provider after its `undo` would stay. Real providers let you cancel the payment itself.
- A refund that never gets through is sent again for ever. `retryRefunds` returns how many are open, and a real service would raise an alarm when that number stays up.
- The customer pays the price at the moment of checkout, which may differ from the one they saw in the cart.
- Printed preorders are sent without a shipping fee.
- Alerts for "back in stock" come when copies are delivered, not when a cancelled order sets one free.
- Printed books that were sent can't be returned.

<a id="2-design-choices-and-their-price"></a>
## 2. <a name="h-02-design-choices-and-their-price"><img src="images/icons/heading/FOLLOW-UPS/02-design-choices-and-their-price.svg" height="36" align="middle" alt="Design choices and their price"></a>

<img src="images/tables/FOLLOW-UPS/design-choices-and-their-price.webp" width="700" alt="Table: Design choices and their price (One status per line, One lock per shelf, one at a time, Strict queue, Charge preorders on release day, One job for the whole release, Keep every price, Search a moment behind)">

<details><summary>Table as text (to search, copy and use the links)</summary>

<!-- title: Design choices and their price -->
| Choice | Instead of | Why | The price |
|---|---|---|---|
| One status per line | One status per order | The parts of an order go different ways | "Where is my order?" has several answers |
| One lock per shelf, one at a time | Lock all shelves of the cart | No deadlock, and no order of locks to remember | A failed checkout must put copies back |
| Strict queue | Serve whoever fits | Fair, and nobody waits forever | A copy may lie there for a while |
| Charge preorders on release day | Charge at once | Nobody pays for a book that may never come out | Some cards will be declined by then |
| One job for the whole release | A timer for each customer | The preorders are served in a fixed order | The book goes on sale only when the job is done |
| Keep every price | Only the current one | "Lowest price since" becomes a lookup | A little more data |
| Search a moment behind | Search always exact | Changing a price never waits for the index | A new price shows up a second later |

</details>

**What it costs to run.** A checkout costs as much as the number of its lines. Serving a queue costs as much as the copies that arrived. `check` compares everything with everything and is meant for tests and for the night.

<a id="3-questions-and-answers"></a>
## 3. <a name="h-03-questions-and-answers"><img src="images/icons/heading/FOLLOW-UPS/03-questions-and-answers.svg" height="36" align="middle" alt="Questions and answers"></a>

### Which design patterns are in here?

- **Facade:** `Bookstore` builds the parts and connects them.
- **Observer:** `CatalogListener`, `PurchaseListener`, `StockListener` and `RatingListener`. The search index, the recommendations and the alerts hear about changes, and selling doesn't need to know them.
- **Strategy:** `TaxPolicy`, because tax rules differ by country and by format.
- **Adapter:** `PaymentGateway` and `Notifier` hide the outside services.
- **Decorator:** `Notifier.neverFailing` wraps a notifier, so that a mail server that is down can't undo an order.
- **State machine,** in its small form: the `Stage` of an `OrderLine` and a `switch`.
- **Snapshot:** the search publishes a finished, unchangeable `Snapshot`. Readers need no lock.

Left out on purpose: subclasses of a book for each format. The formats differ in one question, "is it digital?", and an enum answers it. There is also no class for each status, because most of the rules look at the shelf and the order as well.

### Why is a book two things, a work and an edition?

The hardcover and the e-book share the title, the authors and the reviews. They differ in ISBN, price and stock. With one class, a review of the hardcover wouldn't show up at the e-book, and a search would list the same novel four times.

### How is the lowest price since the order found?

`CatalogService` keeps every price with its date. `lowestPriceSince` looks at the price that was valid on the day of the order and at all later ones, and takes the smallest.

### What if the release job stops halfway?

It takes one preorder at a time from the front of the queue. Those that are done have been charged under their own key. The rest are still in the queue, and the book stays off normal sale until a later run has finished.

### What if the publisher delays the release?

This isn't built in, but it is a small change: the edition gets a new release date. `releaseDue` only takes editions whose day has come, so the preorders simply wait longer. The lowest price keeps counting until the charge, and customers can still cancel for free.

### 10,000 people wait for a sold-out book, and three copies arrive. What now?

The queue of paid orders is served first. If copies are left, only as many people are told as there are copies, in the order in which they asked. Telling all of them would bring thousands of customers at once, and nearly all would be disappointed.

### How does a signed download link work?

The link says who may download which e-book, on which device and until when. A signature (HMAC) at the end proves that we wrote it, so the download server needs no lookup to trust it. But a signature can't be taken back. So `redeem` also checks that the licence and the device are still valid, and remembers the link as used.

The key is changed from time to time. Links with the previous key stay valid until the next change.

### How do you know that all of this adds up?

`Bookstore.check` recounts everything from the beginning: copies against lines, licences against orders, stars against reviews, the index against the catalogue. `netTaken` is compared with what the payment provider says. The random test calls both at the end. In a real shop such a check runs every night.

<a id="4-search-ratings-and-recommendations"></a>
## 4. <a name="h-04-search-ratings-and-recommendations"><img src="images/icons/heading/FOLLOW-UPS/04-search-ratings-and-recommendations.svg" height="36" align="middle" alt="Search, ratings and recommendations"></a>

### How does the search index work?

It is a list from each word to the books that contain it, an *inverted index*. Titles are first split into words, and capitals, accents and plurals are removed. The same is done with what the user types, so "CAFE story" finds *Café Stories*.

A change in the catalogue only marks the book as changed. `refresh` runs about once a second, reads the marked books again and adds them as a new *segment*. The old entries are marked as deleted. Then the new `Snapshot` replaces the old one in one step. A search takes the current snapshot and keeps it, so it never sees half a change. When there are more than four segments, they are merged.

Why read the book again, instead of applying the change itself? Because then the order of the changes doesn't matter, and a lost one is repaired by the next.

### How are the results ranked?

With BM25, the usual formula. A word counts more if it is rare, and if it stands in a short text. The tenth mention adds little. A match in the title counts three times as much as one in the description.

### How are typing mistakes handled?

Only a word that isn't in the index is corrected. Up to three letters must be exact, up to seven letters may have one mistake, longer words two. A corrected match counts less than an exact one, and the page asks "Did you mean ...?".

### How does the search suggest titles while someone is typing?

Each segment has a sorted map of phrases, starting at each word of the title and of the authors' names. All phrases that begin with "orch" lie next to each other, so a prefix is a small range of the map. What sells best comes first.

### What do the numbers next to the filters mean?

"Paperback (6)" says how many books you would see. For these numbers, each filter ignores itself. Otherwise all other formats would show zero as soon as you tick "Paperback".

Format and price must hold for the *same* edition. A book with a hardcover for 24.99 and an e-book for 9.99 isn't a "hardcover under 10".

### How does "next page" work if the index changes?

The link to the next page holds the last result and the snapshot it came from. The next page starts right after it, in the same snapshot. So nothing is shown twice and nothing is left out. The last 16 snapshots are kept for this.

### Why not simply sort by the average rating?

One single five-star review would then beat a hundred reviews with 4.8. So each book starts with ten imaginary reviews at the average of the whole shop (*Bayesian average*). One real review barely moves it, a hundred do.

Reviews themselves are sorted in a similar spirit. "9 of 10 found this helpful" comes before "1 of 1", because there is more evidence for it (*Wilson lower bound*).

### How do you stop fake reviews?

One review per customer and book, a badge for those who really bought it, and a check of the text before it appears. The imaginary reviews above help as well, because a few fakes barely move the average. A real shop also looks for patterns, such as many five-star reviews from new accounts in one night.

### How does "customers also bought" work?

For each pair of books we count the customers who bought both, and divide by how popular the two books are. Without the division, the bestseller would be recommended everywhere. Pairs that only one customer has bought are ignored.

A new customer has bought nothing yet, so they see what is popular now. A sale counts half after seven days.

### Which tests belong to this part?

`SearchTest`, `RatingTest` and `RecommendationTest`. Good ones to begin with are `changesAppearAfterRefresh`, `pagesNeverRepeatAndReadOneSnapshot`, `editionFiltersMatchOneEdition`, `bayesianAverageNeedsEvidence` and `alsoBoughtNormalisesPopularity`.
