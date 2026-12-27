# <span style="color:hsl(339,80%,58%)">ATM System: follow-up questions</span>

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

**At the machine**

<img src="images/tables/FOLLOW-UPS/edge-cases.webp" width="953" alt="Table: Edge cases (the notes can't make the amount?, the notes jam halfway?, the notes jam before the first one?, the customer forgets the cash?, the customer forgets the card?, the customer takes the cash just as it …)">

<details><summary>Table as text (to search, copy and use the links)</summary>

<!-- title: Edge cases -->
| What if... | Then | Test |
|---|---|---|
| the notes can't make the amount? | It is refused, with the nearest amounts that work | `amountsTheMachineCannotPayAreRefusedWithTheNearestAmountsItCan` |
| the notes jam halfway? | The customer gets and pays for what came out. Withdrawals are off until an engineer clears the fault | `aJamPaysOutPartOfTheCashChargesOnlyThatAndStopsWithdrawalsUntilItIsCleared` |
| the notes jam before the first one? | The hold is reversed | `aJamBeforeTheFirstNoteReversesTheWithdrawal` |
| the customer forgets the cash? | It is pulled back into a separate bin and the hold is reversed | `cashLeftInTheTrayIsRetractedAfter30SecondsAndTheWithdrawalReversed` |
| the customer forgets the card? | It is kept, and an approved withdrawal is never paid out | `aCardLeftInTheSlotIsKeptAndItsApprovedWithdrawalIsNeverPaidOut` |
| the customer takes the cash just as it times out? | One lock, so one outcome: taken or pulled back | `takingTheCashAtTheVeryMomentItTimesOutHasExactlyOneOutcome` |
| someone deposits a fake note? | It is handed back. The rest waits in escrow until the customer confirms the count | `depositedNotesAreCountedIntoEscrowBadOnesHandedBackAndCreditedOnlyAfterConfirming` |
| there is no cash, no paper, or the deposit bin is full? | The menu shows only what works. Without paper there are just no receipts | `theMenuOffersOnlyWhatTheHardwareCanServeAndNoPaperOnlyMeansNoReceipts` |

</details>

**Between machine and bank**

<img src="images/tables/FOLLOW-UPS/what-if-then-test.webp" width="671" alt="Table: What if..., Then, Test (the bank's answer is lost?, the network is down after the cash was taken?, the bank is down during a deposit?, an id is used again for another request?, the card is blocked right after …)">

<details><summary>Table as text (to search, copy and use the links)</summary>

| What if... | Then | Test |
|---|---|---|
| the bank's answer is lost? | The machine reverses, and the customer isn't charged | `aRequestWhoseReplyIsLostIsReversedSoNobodyPaysForCashTheyDidNotGet` |
| the network is down after the cash was taken? | The completion waits in the queue and is applied once | `advicesWaitWhileTheBankIsDownAndAreAppliedExactlyOnceWhenItIsBack` |
| the bank is down during a deposit? | The notes are in the machine, so the credit is sent later, once | `aDepositMadeWhileTheBankIsDownIsCreditedLaterExactlyOnce` |
| an id is used again for another request? | Refused as an error | `resentMessagesAreAppliedExactlyOnceAndAReusedIdForAnotherRequestIsRefused` |
| the card is blocked right after a deposit? | The deposit still counts; nothing else is allowed | `notesDepositedBeforeACardWasBlockedAreStillCreditedButTheCardCanDoNothingElse` |
| the card is reported stolen while it is in the machine? | The next request answers "keep the card" | `aCardReportedStolenWhileItIsInTheMachineIsKeptAtTheNextRequest` |
| a reversal of a PIN change arrives after a newer change? | The newer PIN stays | `aLateReversalOfAPinChangeDoesNotUndoANewerOne` |

</details>

**What the model leaves out:** until a queued reversal gets through, the screen's "your PIN is unchanged" or "no money was moved" may not be true yet. And a customer who takes only some of the notes from the tray is not detected.

<a id="2-design-choices-and-their-price"></a>
## 2. <a name="h-02-design-choices-and-their-price"><img src="images/icons/heading/FOLLOW-UPS/02-design-choices-and-their-price.svg" height="36" align="middle" alt="Design choices and their price"></a>

<img src="images/tables/FOLLOW-UPS/design-choices-and-their-price.webp" width="860" alt="Table: Design choices and their price (One record per state, tick() drives all timeouts, Dynamic programming for the notes, Reverse when unsure, Set a refused report aside, Keep every transaction id, A reversed …)">

<details><summary>Table as text (to search, copy and use the links)</summary>

<!-- title: Design choices and their price -->
| Choice | Instead of | Why | The price |
|---|---|---|---|
| One record per state | an enum and a `switch` | Each state shows only what it allows | More types; for three or four states a `switch` is shorter |
| `tick()` drives all timeouts | a scheduled task per timeout | No task to cancel, and tests move the clock by hand | Up to one tick late |
| Dynamic programming for the notes | largest note first | Never misses an amount that can be paid | A few thousand steps per withdrawal, which nobody notices |
| Reverse when unsure | ask the bank for the status first | One rule for every request | Sometimes a reversal for a request that never arrived |
| Set a refused report aside | keep trying, or drop it | The reports behind it still go out, and nothing is lost | People must look at the refused ones |
| Keep every transaction id | forget them after a while | Exact | Storage grows. Real banks keep them for a fixed time |
| A reversed transfer may overdraw the target account | refuse the reversal if the money is spent | The books stay right | The bank must collect the difference |

</details>

`MinCostStrategy` takes its cost as a parameter. `fewestNotes()` keeps the stack small. `evenWear()` makes notes from emptier cassettes more expensive, so that all cassettes run down together.

<a id="3-questions-and-answers"></a>
## 3. <a name="h-03-questions-and-answers"><img src="images/icons/heading/FOLLOW-UPS/03-questions-and-answers.svg" height="36" align="middle" alt="Questions and answers"></a>

**Which design patterns are in here?**

- **State:** `AtmState` and its seven records; `Atm` only hands events to the current one.
- **Strategy:** `DispenseStrategy` chooses the notes, with `GreedyStrategy` and `MinCostStrategy`.
- **Facade:** `Atm` is one small set of methods for the hardware, the timer and the operator.
- **Decorator:** `FaultyHostGateway` wraps any `HostGateway` and loses messages on purpose, for the tests and the demo.

**How would you add a service, such as paying a bill?**
Add a method to `AtmState` that refuses by default, override it in `Menu`, and add an entry to `Service` and a message to `HostGateway`. The other states don't change.

**Why don't pulled-back notes go back into the cassette?**
Nobody knows whether the customer took one or swapped one. They go into a separate bin and are counted by hand. The books still balance: loaded = in the cassettes + taken + pulled back (`everyNoteIsAccountedForAndWhatCustomersTookMatchesWhatTheBankCharged`).

**A customer says no cash came out. What now?**
The bank refuses to reverse a completed withdrawal by message (`cashThatWasTakenCannotBeReversedByAMessage`). A person decides, using the machine's journal, the note counters and the camera, and books a correction.

**Can a deposit be reversed?**
No. The notes are in the machine. The credit must arrive, however long it takes.

**Four digits are only 10,000 PINs. Why hash them?**
The salted, slow hash (PBKDF2) only slows down someone who has stolen the database. The real protection is the limit of three tries, and it works because the bank counts across all machines (`threeWrongPinsEvenSpreadOverTwoAtmsMakeTheAtmKeepTheCard`). The comparison takes the same time for every wrong PIN, so its duration gives nothing away.

**When does the daily limit start again?**
At midnight in the bank's time zone, not the machine's. A reversed or partly paid withdrawal gives its share back.

**Why may the machine call the bank while it holds its lock?**
Only this one machine waits. The call ends after the network timeout, and its customer can't do anything else in the meantime anyway.

**How would you add withdrawals without a card?**
The banking app creates a one-time code for an amount. A new state `AwaitingCode` replaces card and PIN; hold, cash and completion stay the same.

**How would you add cheques?**
The machine takes a picture, and the bank credits the cheque but holds the money until it clears. If it bounces, the bank takes the credit back, not the machine.
