# PER-38 - Supplier availability

## One implementation step

Implement the buyer's personal availability evidence, direct estimates and
restock news together. An indefinite pause needs the conversation and market
paths to reopen it. Keep capability, price and availability independent.
Use seller knowledge and the existing production forecast, including the
current inquiry. Keep PER-40's demand and production rules unchanged.

Verify trade, shopping, sourcing, questions, sleep, reports, market behaviour
and estimates with focused tests. Compare matched towns for several crop
cycles, including continuing needs, travel, purchases, meals, stock news and
stalled work. Reload the development JVM, run the suites and check the
workspace. Review the integrated change before committing.

## Rules used for the comparison

- Record an inquiry at contact. Waking and hearing new information leave
  the calendar-day limit intact. A failed settlement alone does not tell
  the buyer why the trade failed.
- A workshop is a lead until the buyer knows who supplies the good there.
  A known workshop stays in consideration if any known supplier is eligible.
  A stranger encountered nearby is independently eligible. This avoids
  sending buyers back to the same empty workshop every day to check for
  hypothetical residents.
- Direct offers use the existing food reserve. Commitments restrict market
  lots and discounts. A seller who has other stock for direct sale after
  their stall sells out can give market closing time as an estimate.
- A seller can confirm an older lot while speaking. Each listener can learn
  that lot once. A relay preserves the original observation date. An offer
  dates to the quote even if the negotiation ends later.

## Measurement

Run the test namespace `learning-lord.town.availability-comparison` with
`clojure.main -m` in a standalone JVM. Compare the same default starting
town for ten 24-hour periods at one simulated second per step. Use the same
test harness with the town sources from `7666781` first on the classpath for
the baseline. Collect output on each simulation snapshot so abandoned
tentative steps do not count.

A continuing need means the same buyer and material appeared in the forecast
at both ends of a 24-hour period. It may have been satisfied and arisen again
between samples. Travel covers recorded trips to inquiries, excluding walks
that ended without contact. A delayed meal means an awake citizen was at
least 600 kcal overdue at a five-minute sample, counted once per deadline.
Two days without production can include voluntary idle time. The comparison
does not establish why each household stopped working.

## Ten-day results

| Measure | Before | PER-38 |
| --- | ---: | ---: |
| Recorded inquiries | 147 | 73 |
| Out-of-stock replies | 101 | 33 |
| Purchases | 31 | 27 |
| Buyer travel to inquiries, hours | 3.22 | 1.07 |
| Continuing needs across all samples | 50 | 52 |
| Out-of-stock replies for continuing needs | 66 | 15 |
| Purchases for continuing needs | 7 | 8 |
| Buyer travel for continuing needs, hours | 1.35 | 0.45 |
| Outstanding buyer-material pairs at the end | 4 | 7 |
| Delayed meals detected | 0 | 0 |
| Household-days with at least two consecutive days without production | 23 | 23 |
| Production hours | 145.63 | 151.11 |
| Flax produced | 4,000 | 4,000 |
| Thread produced | 95 | 100 |
| Cloth produced | 22 | 22 |
| Clothing blocks produced | 16 | 18 |
| Garments produced | 1 | 2 |

Of 170 restock reports, 31 reached someone who had asked for that good on
an earlier day. This counts reports, not unique buyers or sales caused by
the news. Fewer purchases still moved more flax, thread and cloth. The
number of outstanding material needs rose at the final sample, so this run
does not establish that every buyer reconnects with a supplier. In particular
a producer who has used their trial and lacks inputs until a request expires
may have no reason to produce a new batch. Leave that production rule alone
and monitor longer runs before changing it.
