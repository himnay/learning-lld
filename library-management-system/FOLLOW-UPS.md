# <span style="color:hsl(339,80%,58%)">Library Management System: follow-up questions</span>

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

**Borrowing and returning**

<img src="images/tables/FOLLOW-UPS/edge-cases.webp" width="860" alt="Table: Edge cases (a member wants a second copy of the same book?, the membership ends next week?, a member has an overdue book or unpaid fines?, a book comes back one day late?, a member renews early?, someone else …)">

<details><summary>Table as text (to search, copy and use the links)</summary>

<!-- title: Edge cases -->
| What if... | Then | Test |
|---|---|---|
| a member wants a second copy of the same book? | Refused | `aMemberCannotBorrowTwoCopiesOfTheSameTitle` |
| the membership ends next week? | The book is due on that day at the latest | `dueDateNeverPassesTheEndOfMembershipAndExpiredMembersCannotBorrow` |
| a member has an overdue book or unpaid fines? | They can't borrow until that is settled | `overdueBooksAndUnpaidFinesBlockBorrowing` |
| a book comes back one day late? | No fine, there are two days of grace. Later it is 0.50 per day, up to the maximum | `lateReturnIsFinedAfterTheGracePeriod`, `finesStartAfterTheGracePeriodAndAreCapped` |
| a member renews early? | The new date counts from the old one, so no day is lost | `renewalExtendsFromTheDueDateUpToTheTierLimit` |
| someone else is waiting for the book? | No renewal | `renewalIsRefusedWhileSomeoneIsWaitingOrTheLoanIsOverdue` |

</details>

**Reservations**

<img src="images/tables/FOLLOW-UPS/what-if-then-test.webp" width="860" alt="Table: What if..., Then, Test (a copy is on the shelf?, another member wants the copy on the hold shelf?, nobody collects it?, the member cancels the hold?, the library buys another copy?, the first in the queue is …)">

<details><summary>Table as text (to search, copy and use the links)</summary>

| What if... | Then | Test |
|---|---|---|
| a copy is on the shelf? | Borrow it, there is nothing to reserve | `reservingIsOnlyForBooksThatAreNotOnTheShelf` |
| another member wants the copy on the hold shelf? | Refused | `returnedCopyIsHeldForTheFirstMemberInLine` |
| nobody collects it? | After three days it goes to the next member | `uncollectedHoldExpiresAndPassesToTheNextMember` |
| the member cancels the hold? | The copy goes to the next member at once | `cancellingAReadyHoldPassesTheCopyOn` |
| the library buys another copy? | It goes straight to the first in the queue | `newCopyGoesStraightToTheWaitingMember` |
| the first in the queue is suspended? | They are skipped and lose their place | `suspendedMembersAreSkippedInTheQueue` |
| the member takes another copy from the shelf instead of the held one? | Fine. The held one becomes free | `holderMayTakeAnotherCopyAndTheHeldOneIsReleased` |

</details>

**Lost books**

<img src="images/tables/FOLLOW-UPS/what-if-then-test-2.webp" width="700" alt="Table: What if..., Then, Test (a member loses a book?, it turns up again?, the copy disappears from the hold shelf?)">

<details><summary>Table as text (to search, copy and use the links)</summary>

| What if... | Then | Test |
|---|---|---|
| a member loses a book? | They pay for it, plus the fine so far | `lostBookCostsReplacementPlusFineAndIsRefundedIfFound` |
| it turns up again? | The price of the book is given back, the fine is not | same |
| the copy disappears from the hold shelf? | The member goes back to the front of the queue | `copyLostFromTheHoldShelfKeepsTheMemberFirstInLine` |

</details>

**What the model leaves out:**

- Everything is in memory, and old loans are never deleted.
- A member who loses their place in the queue because of a suspension gets no message.
- If the reminder job runs twice on one day, members get the reminder twice. A real system stores the date of the last one.
- Someone can reserve a title of which every copy is lost, and then waits until a new one is bought.

<a id="2-design-choices-and-their-price"></a>
## 2. <a name="h-02-design-choices-and-their-price"><img src="images/icons/heading/FOLLOW-UPS/02-design-choices-and-their-price.svg" height="36" align="middle" alt="Design choices and their price"></a>

<img src="images/tables/FOLLOW-UPS/design-choices-and-their-price.webp" width="860" alt="Table: Design choices and their price (One lock per title, A counter on the member, Reserve the title, Hold the copy for one member, A daily job for expired holds, Membership as an enum with numbers, A sorted map for …)">

<details><summary>Table as text (to search, copy and use the links)</summary>

<!-- title: Design choices and their price -->
| Choice | Instead of | Why | The price |
|---|---|---|---|
| One lock per title | One per copy, or one for all | Return and hand over is one step, and titles don't disturb each other | Everybody at one very popular title takes turns |
| A counter on the member | A lock per member | No second lock inside the first | One slot must be given back wherever a loan ends |
| Reserve the title | Reserve one copy | The first copy that comes back will do | Can't ask for a certain copy |
| Hold the copy for one member | Tell everybody, first come first served | Fair, no pointless trips to the library | The copy stands around for up to three days |
| A daily job for expired holds | A timer for each hold | Simple, and a second run finds nothing to do | A hold can last some hours longer |
| Membership as an enum with numbers | A class per kind of member | They differ only in numbers | A new kind needs a new release |
| A sorted map for search | A search engine | Finds the start of a word at once, and needs no server | No ranking and no typing mistakes |

</details>

**What it costs to run.** Borrowing and returning take the same time however many books there are, except that a member's hold is found by looking at all holds. Searching costs little more than the number of matches.

<a id="3-questions-and-answers"></a>
## 3. <a name="h-03-questions-and-answers"><img src="images/icons/heading/FOLLOW-UPS/03-questions-and-answers.svg" height="36" align="middle" alt="Questions and answers"></a>

### Which design patterns are in here?

- **Facade:** the desk, the website and the daily jobs talk only to `LibraryService`.
- **Strategy:** `FinePolicy`, with `PerDayFinePolicy`. A library without fines passes `(dueOn, returnedOn) -> BigDecimal.ZERO`.
- **Observer:** email and text messages register as `LibraryEventListener`. If one fails, it is logged, and the others are still told.
- **State machine,** in its small form: `ItemStatus` for copies and `Reservation.Status` for the queue, with a `switch` where the states behave differently.

Left out on purpose: subclasses such as `PremiumMember`. The kinds of membership differ only in three numbers, so an enum is enough.

### How does the search work while someone is typing?

`Catalog` stores every word of a book twice, as `any:martin` and as `author:martin`, in a sorted map. All words that start with "mart" lie next to each other there, so a prefix is a small range of the map. If there are several words, a book must match all of them: "rob mart" finds Robert C. Martin.

Capital letters and accents are removed first, so "garcia" finds "García". An ISBN works with and without hyphens.

### Why not a queue for each copy?

A member wants the book, not copy number three. With one queue per title they get whichever copy comes back first.

### Why can't I renew a book that others are waiting for?

One person could keep it as long as the renewals last. A member who can't borrow any more, because of a suspension or an expired membership, doesn't count as waiting.

### Can I collect a hold on the day after it ran out?

Yes, if the daily job hasn't run yet. The copy is still there for you, so it would be silly to refuse. Once the job has run, it belongs to the next member.

### How do you know that the copies and the queues always agree?

There are only a few ways to change them, and all of them run under the title's lock. The test `copiesLoansAndQueuesAlwaysAgree` mixes them at random with 20 threads and checks the result. If you take the lock out, it fails.

### How would you add e-books?

A licence behaves like a copy: only one person can have it at a time, and there is a queue. The loan ends by itself on the due date, so there are no returns and no fines.

### How would you handle days when the library is closed?

Give `dueDate` a calendar and move the date to the next open day. The hold shelf needs the same: three *open* days.
