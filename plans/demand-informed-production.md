# PER-40 - Demand-informed production

## Implementation

Replace the stock-hours ceiling in one coordinated change. Use a household
forecast for each batch, field section and simulated purchase plan. Combine
timely supply after tax with personal needs, promises, recipe inputs, recent
ordinary sales and bounded trials. Keep current provisioning, price formation,
liquidation and the farming comparison scenario intact. Use the same shortfalls
for work, shortages, sourcing and opportunity cost so these decisions agree.

## Verification

Exercise the forecast and work choices with focused tests, run the town and
desktop suites, reload the development JVM and check formatting and Polylith.
Compare matched towns over multiple crop cycles. Record labour, planting,
stock, trade, food security and the limits of the comparison here. Review the
whole change before committing.

## Decisions

- Food needs cover four days to the next harvest and two days of reserve.
  Allocate roots, berries and crop stock above customer targets before using
  quantities that could supply those customers. Either edible crop can close
  a calorie gap. Recompute the gap after each section.
- A crop needs stored water or a known accessible source. Include travel,
  interruptions for irrigation or weeds, and harvest time. Assume timely
  tending after that, without predicting future queues or competing errands.
  Only food already available can cover a meal or the seller's food floor.
- Forecast one day of workshop work and timber, with the existing 12 active
  hours for a material plan. A paid collection is already owned. An incoming
  batch is counted net of output tax and its committed inputs have already left
  the pack. Keep the purpose of each recipe step when another worker can
  make its inputs. Count sales and independent recipe uses separately.
  Deliver through shared storage, keeping the ingredients for a ready batch
  so a spinner cannot endlessly deposit and fetch the same flax.
- Rebuild input estimates as each worker's plan changes. When plans repeat
  in a cycle, use the minimum quantity for each input and purpose across
  that cycle. A missing input counts as zero. Bound the search by the number
  of distinct recipe inputs plus one pass, using the last two estimates if
  the limit is reached. This can defer work until the next decision.
- A carpenter's load and paid pickups cover their own commission first.
  Allocate the remaining shared planks to earlier orders and check again
  on arrival. A carpenter assigned a new job during a delivery can still
  deposit planks and have to fetch them back.
- Use the larger of the last ordinary sale and the seven-day rate over the
  horizon. A partial sale exhausting stock can lift this target by one batch,
  bounded by the request. An initial trial requires no stock or earlier start
  or sale. Treat repeated requests for the same quantity from one buyer as
  one inquiry until a sale. Check older memories only to identify spent
  inquiries when a duplicate outlives the original in the seven-day window.
- Idle time without a shortfall stays idle. Only a feasible job held up by a
  field or station supports a capacity shortage. This change adds no voluntary
  leisure decision.

## Comparison method

Run `learning-lord.town.demand-comparison` in a separate JVM against both
the town sources at `eb7a8b9` and the revised sources, using the same test
directory. Both start with the default eight residents, seven households,
no sales history and one-second simulation steps. The scenario is deterministic.
The 16 elapsed days include the opening and closing partial civil days.

Work hours use the household accounts. The ledger counts completed trades and
direct out-of-stock outcomes, including repeated visits. Scarcity counts
in-stock offers below four hours at quotation. A forage batch is 15 minutes.
Sample physical food and planted sections every five simulated minutes. There
is no missed-meal event, so count each distinct deadline once when an awake
resident is at least 600 kcal behind. This can include a delayed breakfast
after sleep even when food is in storage.

For a separate arithmetic check, express the issue's day 51 food totals
and targets in potatoes and mark initial trials as used. Joan has 80.75
person-days against 7.5 and pauses. Will has 13 against 17.3 and chooses
potatoes. This checks the decision at those totals without reconstructing
the original town, crop mix or routes.

The two revised replays agreed at every daily checkpoint. The last changes
to mixed-skill recipe reservations and old saves with a plank pickup already
underway were checked separately. The default town has neither of these
starting conditions.

## Matched 16-day results

| Measure | eb7a8b9 | PER-40 |
| --- | ---: | ---: |
| Production hours | 795.6 | 268.2 |
| Work travel hours | 86.7 | 47.7 |
| Blocked hours | 62.29 | 0.00 |
| Idle hours | 602.2 | 928.2 |
| Joan, sections sown | 61 | 23 |
| Will, sections sown | 63 | 23 |
| Joan, mean sections planted | 10.79 | 4.09 |
| Will, mean sections planted | 11.65 | 3.93 |
| Joan, closing food in person-days | 9.75 | 3.50 |
| Will, closing food in person-days | 8.33 | 3.50 |
| Alice and Hugh, closing thread / cloth | 48 / 16 | 4 / 0 |
| Robert, closing garments / blocks | 8 / 8 | 0 / 7 |
| Agnes, closing planks / firewood | 32 / 70 | 2 / 10 |
| Ordinary sales | 102 | 58 |
| Clearance sales | 0 | 0 |
| Material purchases | 79 | 54 |
| Out-of-stock conversations | 90 | 145 |
| In-stock offers below four hours | 39 / 106 | 55 / 66 |
| Foraging hours | 441 | 732.25 |
| Lowest sampled household food, kcal | 1200 | 1800 |
| Joan, minimum kcal | 4800 | 4800 |
| Will, minimum kcal | 4800 | 4800 |
| Overdue meal deadlines | 0 | 2 |

Joan and Will each kept at least two days of food on hand at the sampled
times. They closed with 3.5 days each, plus four and five planted sections
respectively. The mixed starting conditions of the day 51 example are absent
here. Both farmers reduced planting.

The smaller inventories came with fewer sales, more out-of-stock visits and
more foraging. There were 19 potato or onion sales before and none after.
About 83% of in-stock offers were below four hours of stock, up from 37%.
This run cannot isolate the effect of scarcity pricing from the change in
supply. Neither town had a clearance sale, so that rule was checked in tests.

Both overdue meal deadlines were in Alice and Hugh's household, whose lowest
sampled stock was 19,275 kcal. The observations show delayed eating and do
not establish that food ran out. One deterministic town cannot establish how
other starting conditions will behave.
