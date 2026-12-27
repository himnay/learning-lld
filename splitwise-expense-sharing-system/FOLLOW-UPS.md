# <span style="color:hsl(339,80%,58%)">Splitwise: follow-up questions</span>

What an interviewer tends to ask after the explanation in [README.md](README.md). The last column of the first table names the test that shows the answer.

---

<a id="table-of-contents"></a>
## <a name="h-00-table-of-contents"><img src="images/icons/heading/FOLLOW-UPS/00-table-of-contents.svg" height="36" align="middle" alt="Table of contents"></a>

1. [Edge cases](#1-edge-cases)
2. [The fewest payments](#2-the-fewest-payments)
3. [Design choices and their price](#3-design-choices-and-their-price)
4. [Questions and answers](#4-questions-and-answers)

---

<a id="1-edge-cases"></a>
## 1. <a name="h-01-edge-cases"><img src="images/icons/heading/FOLLOW-UPS/01-edge-cases.svg" height="36" align="middle" alt="Edge cases"></a>

<img src="images/tables/FOLLOW-UPS/edge-cases.webp" width="671" alt="Table: Edge cases (Splitting, 100.00 is split three ways?, the app sends the people in another order?, percentages have decimals, or add up to 90?, exact amounts don't add up to the total?, the payer didn't take …)">

<details><summary>Table as text (to search, copy and use the links)</summary>

<!-- title: Edge cases -->
| What if... | Then | Test |
|---|---|---|
| **Splitting** | | |
| 100.00 is split three ways? | 33.34, 33.33, 33.33 | `equalSplitGivesLeftoverCentsToTheFirstParticipants` |
| the app sends the people in another order? | The same person gets the extra cent | `leftoverCentDependsOnUserIdNotOnInputOrder` |
| percentages have decimals, or add up to 90? | Decimals are fine. The sum must be exactly 100 | `percentSplitHandlesFractionalPercentagesAndMustTotalHundred` |
| exact amounts don't add up to the total? | Refused | `exactSplitMustAddUpToTheTotal` |
| the payer didn't take part, for example for a gift? | Allowed. The others owe the whole amount | `payerDoesNotHaveToBeAParticipant` |
| somebody is listed twice, or has a share of zero? | Refused | `rejectsDuplicateOrNonPositiveParticipants` |
| **Ledger** | | |
| the app sends an expense twice? | The second time returns the first expense | `retriedRequestDoesNotCreateASecondExpense` |
| an expense is deleted twice? | One reversal. A reversal can't be reversed | `deleteAppendsAReversalAndRestoresBalances` |
| an expense is deleted after one of its people left? | Refused until they are added again | `deleteNeedsEveryoneStillInTheGroup` |
| **Settling** | | |
| somebody pays more than is owed? | Refused. Paying a part is fine | `settleUpReducesDebtAndRejectsOverpayment` |
| the plan asks me to pay a person I never owed? | The payment is accepted, and the debts behind it move | `theSuggestedPlanCanBePaid` |
| only a part of the plan is paid? | Each payment counts by itself, in any size | `randomPlansCanBePaid` |
| A owes B, B owes C and C owes A the same amount? | Once nobody in the group has a net balance, everyone is settled | `debtsInACircleCancelOut` |
| a member with an open debt wants to leave? | Refused until it is settled | `memberWithAnOpenBalanceCannotLeave` |

</details>

**What the model leaves out:**

- One payer per expense, one currency, and no date of the expense other than the time it was added.
- A circle of debts is removed only when the whole group is settled. Before that, a person in the circle can have a net balance of zero and still not be able to leave.
- The extra cent always goes to the smallest user id on a tie. Over a year, that can be the same person each time.
- Any caller can delete or settle for anybody. A real app checks who is signed in.

<a id="2-the-fewest-payments"></a>
## 2. <a name="h-02-the-fewest-payments"><img src="images/icons/heading/FOLLOW-UPS/02-the-fewest-payments.svg" height="36" align="middle" alt="The fewest payments"></a>

Five people have these net balances: A +10, B +9, C +8, D -17, E -10.

- **Greedy** lets D pay A first, because these are the two largest. It ends up with 4 payments.
- **The best plan** sees two teams whose balances add up to zero: A and E, and B, C and D. E pays A 10. D pays B 9 and C 8. That makes 3 payments.

A team of `s` people needs `s - 1` payments. So the fewest payments are the number of people minus the number of teams, and the task is to find **as many teams as possible**.

No fast way is known for that in general (it is NP-hard, because it contains the question "does some subset add up to zero?"). For a small group, all subsets can be tried:

1. Write a subset as a number with one bit per person. For 16 people, there are 65,536 subsets.
2. For each subset, take the best result of the same subset without one person. Add one if the balances of the subset add up to zero.
3. The result for all people is the number of teams. Walking back shows who belongs to which.
4. Settle each team with the greedy method.

This takes `2^k x k` steps for `k` people with a balance. Above the limit of 16, the greedy plan is used: maybe a payment too many, but always correct. `randomBalancesAlwaysSettleAndOptimalIsNeverWorse` compares both on 300 random groups.

<a id="3-design-choices-and-their-price"></a>
## 3. <a name="h-03-design-choices-and-their-price"><img src="images/icons/heading/FOLLOW-UPS/03-design-choices-and-their-price.svg" height="36" align="middle" alt="Design choices and their price"></a>

<img src="images/tables/FOLLOW-UPS/design-choices-and-their-price.webp" width="700" alt="Table: Design choices and their price (long cents, Extra cents to the largest remainder, Reversal entries, Balances stored, Debts between pairs, One lock per group, Overpaying refused)">

<details><summary>Table as text (to search, copy and use the links)</summary>

<!-- title: Design choices and their price -->
| Choice | Instead of | Why | The price |
|---|---|---|---|
| `long` cents | `BigDecimal` | Exact and simple to compare. An overflow throws an error | Currencies without cents, such as the yen, need more |
| Extra cents to the largest remainder | round each share | The shares always add up | Someone pays a cent more |
| Reversal entries | delete the row | History stays, and balances can be checked | The list must hide reversed pairs |
| Balances stored | computed on each read | Fast to read | Two things to keep the same, so there is a check |
| Debts between pairs | only the net balances | People ask "what do I owe Bilal?" | A payment from the plan has to move debts |
| One lock per group | a lock per pair | An expense changes many pairs | A busy group waits, for microseconds |
| Overpaying refused | a debt the other way | Catches typing errors | No paying in advance |

</details>

<a id="4-questions-and-answers"></a>
## 4. <a name="h-04-questions-and-answers"><img src="images/icons/heading/FOLLOW-UPS/04-questions-and-answers.svg" height="36" align="middle" alt="Questions and answers"></a>

**Which design patterns are in here?**

- **Strategy:** `SplitStrategy` for the four ways to split, `DebtSimplifier` for the two ways to plan.
- **Template method:** `AbstractSplitStrategy` does the checks and the sorting, and checks at the end that the shares add up. A new kind of split can't get that wrong.
- **Observer:** `ExpenseListener`, for messages to the members.
- **Event sourcing, in a small form:** the ledger is the truth, and the balances are computed from it.

For four small formulas, a `switch` would do too. The strategies pay off when a fifth kind of split is likely.

**How would you support two payers for one expense?**
Store a list of payers with their amounts. Compute the shares as today. Then divide each share among the payers with `allocate`, using what they paid as weights.

**How would you support several currencies?**
Give `Money` a currency, and keep one balance sheet per currency. Never add them up. Convert only when somebody settles, and store the rate with that payment.

**How would you add the monthly rent?**
A timer adds the expense with a key such as `rent-G7-2026-03`. If the timer runs twice, the key makes sure that there is one rent.

**Two people enter the same dinner. Can you detect it?**
Not for sure, because two equal dinners are possible. Same payer, amount and day is a good reason to ask "Is this the same?".

**Isn't it strange to pay somebody I never owed?**
For many people it is. So the plan should be a setting of the group. `pairwiseDebts` still shows the direct debts.

**What would you leave out in a 45-minute interview?**
The optimal plan, listeners, and percent and shares. Explain in two sentences why greedy isn't always the best.
