# Second 40-person town performance pass

Preserve citizen knowledge and the order of decisions, trades and movement.
Leave exploration and sight checks unchanged. Review, replay and commit
each step separately.

1. Limit workshop buy and sell price lists to the inputs and outputs of
   the worker's available recipes. Include byproducts and the purchase
   cost of existing output stock.
2. Let the shortage check and work choice share forecasts when the same
   citizen, town snapshot and time apply. Restart the decision scope if
   recording a shortage or commissioning work changes the town.
3. Check footwear using one household lookup. Preserve item assignment,
   remaining life, boot priority and legacy bowl and jug handling.
4. Precompute outdoor clearance bounds when building room geometry.
   Preserve exact wall bounds for sight and interior movement.

## Verification

Compare ordered DataScript datoms including transaction IDs against
39dd072 at 200, 1,000, 2,000 and 3,000 seconds in the seed-zero 40-person
town. Also replay 400 normal ticks of 100 ms from the 1,000-second
checkpoint. Measure simulation-thread allocation and elapsed time outside
Swing, then run the combined town and desktop tests. Reload the development
JVM after edits.

## Results

All five exports matched the original byte for byte after each step.
Each replay ran in a fresh JVM with a 2 GB heap and four active processors.
The table shows average MB allocated per tick on the simulation thread.
The changes are cumulative.

| Revision | 1 s ticks | 100 ms ticks |
| --- | ---: | ---: |
| 39dd072 baseline | 20.94 | 14.80 |
| Workshop pricing | 18.55 | 13.14 |
| Forecast reuse | 17.51 | 12.50 |
| Footwear checks | 16.67 | 11.83 |
| Room clearance | 15.65 | 10.94 |

Separate counters covered the 1,000 seconds starting at the 1,000-second
snapshot. The 16,048 workshop evaluations produced 173,322 price entries
instead of 2,022,048. Forecasts fell from 28,307 to 16,653 for household
demand and from 28,048 to 16,470 for production. Equipment stock lookups
fell from 558,758 to 21,340. Room bounds were expanded 30 times, down
from 8,917,490. The instrumented replay also matched the original.

Some full replays overlapped with tests. For timing, the original and
final code ran under separate namespaces in one JVM, alternating which
ran first. Each pair started from the same snapshot and ran 100 ticks.
All 24 pairs produced identical datoms. Times below are median wall seconds
for four pairs per window after two warm-up pairs. The smaller morning
difference is more sensitive to machine load.

| Window | Original | Final |
| --- | ---: | ---: |
| Fast-forward from 200 seconds | 0.649 | 0.616 |
| Fast-forward from 1,000 seconds | 1.728 | 1.406 |
| Fast-forward from 2,000 seconds | 1.585 | 1.257 |
| Normal playback from 1,000 seconds | 1.101 | 0.912 |

The combined town and desktop suites passed 642 tests with 3,366 assertions.
After refreshing stale project namespace aliases, the running development
JVM reloaded the project and advanced a fresh 40-person town by 100 ms.
