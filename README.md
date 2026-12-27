# <span style="color:hsl(201,80%,58%)">Low-Level Design Interview Problems (Java 27)</span>

Eighteen classic **low-level design (LLD)** interview problems. Each one is a Maven module of its own: Java 27 code, tests for the tricky cases, a demo you can run, and an explanation short enough to say aloud.

No problem here has one correct design. Each module names the choices it made, what they cost, and what the model leaves out.

---

## Problems

<img src="images/tables/README/problems.webp" width="860" alt="Table: Problems (1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13, 14, 15, 16, 17, 18)">

<details><summary>Table as text (to search, copy and use the links)</summary>

<!-- title: Problems -->
| # | Problem | What to learn from it |
|---|---|---|
| 1 | [Parking Lot](parking-lot-system/README.md) | Taking the nearest free bay in one atomic step; price lists by version |
| 2 | [Movie Ticket Booking](movie-ticket-booking-system/README.md) | Holding several seats for a few minutes, all or none; refunds |
| 3 | [Elevator](elevator-system/README.md) | The LOOK rule for stops; choosing the car that arrives first |
| 4 | [Splitwise / Expense Sharing](splitwise-expense-sharing-system/README.md) | Splitting money without losing a cent; a ledger; settling with few payments |
| 5 | [Library Management](library-management-system/README.md) | Titles and copies; one lock per title; a fair waiting queue |
| 6 | [Notification System](notification-system/README.md) | Queue, retries with growing pauses, backup providers, circuit breaker |
| 7 | [Chat Application](chat-application/README.md) | Numbered messages per conversation; catching up after being offline |
| 8 | [Food Delivery](food-delivery-system/README.md) | Order states; finding a partner nearby; one offer at a time |
| 9 | [ATM](atm-system/README.md) | State pattern; choosing the notes; hold, charge or reverse at the bank |
| 10 | [Hotel Management](hotel-management-system/README.md) | Selling room types per night; overbooking; the night audit |
| 11 | [Ride-Sharing](ride-sharing-system/README.md) | Geohash search; reserving a driver by compare-and-set; late payment answers |
| 12 | [Shopping Cart](shopping-cart-system/README.md) | Versions instead of locks; offers and coupons; checkout with undo steps |
| 13 | [File Storage (Google Drive)](file-storage-system-google-drive/README.md) | Files as lists of chunk hashes; upload first, commit last; sharing |
| 14 | [Airline Reservation](airline-reservation-system/README.md) | Booking every flight of a trip or none; fare classes; overbooking |
| 15 | [E-commerce Website](e-commerce-website/README.md) | Checkout as a saga; outbox events; flash sales |
| 16 | [Online Bookstore](online-bookstore/README.md) | Works and editions; preorders and waiting queues; a search index |
| 17 | [Social Media Platform](social-media-platform/README.md) | Building feeds by push and pull; checking privacy at reading |
| 18 | [OTP Generation and Verification](otp-generation-and-verification-system/README.md) | Codes stored as keyed hashes; limits in layers; authenticator apps |

</details>

---

## What Every Module Contains

```
<module>/
├── README.md        the design, to say aloud
├── FOLLOW-UPS.md    what an interviewer asks next
├── images/          heading images for the two pages
├── pom.xml
└── src/
    ├── main/java    the code, with a *Demo class to run
    └── test/java    unit, scenario and concurrency tests
```

**`README.md`** opens with the design in one breath and then always takes the same seven steps: requirements, the main objects, the decisions that matter, one flow from start to end, what happens when two things happen at once, what changes at scale, and how to run it. It has two or three diagrams.

**`FOLLOW-UPS.md`** has the rest: edge cases with the test that shows each answer, design choices with their price, and questions and answers, including which design patterns are used. Some have an extra chapter, such as ranking a feed or finding the fewest payments.

---

## Conventions

- **Modules** don't depend on each other. The code uses only the JDK, and the tests use JUnit 5 and AssertJ.
- **No mocking framework.** Tests use small hand-written stand-ins, for example a payment provider that loses its answer.
- **Concurrency tests** let many threads work at the same moment and then check what must always hold: no seat sold twice, exact balances, one winner.
- **Money** is never a `double`. It is a `BigDecimal` or a whole number of cents.
- **Time** comes from a `Clock` that is passed in, so a test can let 15 minutes pass at once. The elevator has no clock and moves in steps.

---

## Build, Test and Run

You need JDK 27 and Maven 3.9 or newer.

```bash
mvn verify                                          # build and test everything
mvn -pl parking-lot-system verify                   # one module
mvn -q -pl parking-lot-system compile exec:java     # its demo
```

---

## How to Practise With This Repo

1. Read only the first section of a module's `README.md`, the requirements.
2. Design it yourself for 30 to 40 minutes: the objects, the main flow, and what happens when two users act at once.
3. Compare with the rest of the page. A different choice is fine if you can defend it.
4. Explain the design aloud without looking, starting with "the design in one breath".
5. Let somebody ask you the questions in `FOLLOW-UPS.md`, or cover the answers and ask yourself.
6. Read the tests named there. Each one states a rule or an edge case.
