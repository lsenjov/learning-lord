# Construction scale and continuity

1. Allow repeated purchases of the same good from the same seller after
   success, including partial sales. Preserve existing restrictions on
   unsuccessful enquiries and the other rules for stock and trade.
2. Persist progress on the commission. Let urgent food, water and sleep
   interrupt construction, then return to the site. Require all materials
   before starting, consume on completion and retain existing settlement
   and cancellation rules. Charge tools and practice for work performed,
   applying improved skills to remaining work on resumption.
3. Increase all 28 project durations tenfold and material quantities
   threefold for new commissions. Use the same requirements for purchasing,
   quotations, customer limits and installation. Preserve accepted terms
   across reloads, including commissions from earlier saves.
4. Compare matched simulations for commissions, time use, supplier activity,
   income, outstanding needs and effects on other trades. Record results
   and limitations here. Defer queues and further tuning.

Test, reload the development JVM, independently review and commit each step.

## Matched simulation results

Compared the starting commit `36bc190` with `cab9dc4`. Each pair used
the same starting conditions and one-second advances. The default town ran
for six simulated days. A second pair ran for four days with an immediate
bed request from Alice, eight planks available from Agnes, and Thomas
aware of her location. Neither pair changed the running Swing town.

| Measure | Default before | Default after | Stocked before | Stocked after |
| --- | ---: | ---: | ---: | ---: |
| Accepted / completed orders | 1 / 1 | 1 / 1 | 1 / 1 | 1 / 1 |
| Order to installation | 2h 52m | 30h 19m | 2h 23m | 28h 55m |
| Thomas's production hours | 2.00 | 19.96 | 2.00 | 19.96 |
| Thomas's work travel hours | 0.85 | 2.17 | 0.28 | 0.73 |
| Thomas's idle hours | 68.36 | 48.99 | 57.61 | 38.72 |
| Minutes buying planks, collecting goods and delivering materials | 1 | 37 | 11 | 35 |
| Planks purchased / transactions | 2 / 1 | 6 / 3 | 2 / 1 | 6 / 3 |
| Commission revenue | 84 | 700 | 100 | 860 |
| Income after materials | 64 | 640 | 80 | 800 |
| Agnes's production hours | 2.25 | 3.25 | 0 | 0 |
| Agnes's remaining planks | 2 | 2 | 6 | 2 |
| Other successful trades | 16 | 14 | 2 | 5 |

Orders, installation times and activities were sampled once per minute. Purchase,
collection and delivery minutes overlap the household's work travel hours.
Production, travel, idle and blocked time come from the household reports.
Thomas had zero recorded blocked hours in all runs. Idle time includes
unrelated time without work and cannot be attributed to a particular order.

Both new beds needed three purchases on the same calendar day. In the
default town, Agnes spent about one extra hour producing goods and earned
60 coins from planks instead of 20. Subtracting the 60-coin plank cost
from each new quote and dividing by 20 base hours gives an hourly rate of
40 at the start of the stocked run and 32 when Alice ordered in the
default town. Neither pair ended with an open order or outstanding
household construction need.

Non-plank trades varied in both directions. In the default pair there was
one fewer sale each of cloth, flax and thread and one more berry sale. In
the stocked pair there were two more flax sales and one more thread sale.
With only one commission per run these observations do not establish a
lasting effect on other trades or the capacity to handle a backlog.

## Running town and compatibility

After reload, the paused Day 10 town still had Francis's accepted bed for
60 coins, two planks and two base hours. A read-only quote check treating
Thomas as available found seven households eligible for a 460-coin bed
and one for a 230-coin chair. Those quotes are hypothetical. Thomas
continues to take one commission at a time.

An older save already partway through the construction action has paid
its full tool wear up front. That action retains its remaining work time
after a break, including across skill improvements. Orders that had not
started work and new orders apply the current skill on resumption.
Observation credit ends at the exact break time. An observer may be
released at the end of the simulation slice, less than one second later.
