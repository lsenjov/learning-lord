# 40-person town performance

Keep the current knowledge and decision rules. Each step gets a separate
measurement, review and commit. Compare every DataScript datom, including
transaction IDs, against 9a990a4 at 200, 1,000 and 2,000 simulated seconds
in the seed-zero town. Also check normal playback from 1,000 seconds.
Reload the development JVM after edits and run the town and desktop suites
on the combined changes.

1. Reject segments entirely on one side of a room before calculating
   the open intersection interval.
2. Reuse demand forecasts within a single citizen's decision. Preserve
   the distinction between household demand and production input needs.
3. Share the resident and visibility scan across goods for that same
   buyer and decision. Keep beliefs, eligibility and ranking specific
   to each good.
4. Calculate each unexplored centre's straight-line distance once.
   Preserve path distances, unreachable destinations and tie-breaking.
5. Read or rebuild the buyer's personal availability evidence once
   per contact search, keeping the existing daily and restock rules.

Investigate use of unseen citizens' activities and undiscovered geometry
separately. Changes to those rules would affect choices in the replay.

## Replay checks

The seed-zero 40-person town ran for 2,000 one-second ticks in a fresh JVM
per revision. Normal playback used 400 ticks of 100 ms starting from the
1,000-second checkpoint. Every step matched all four baseline exports byte
for byte, including datom transaction IDs. Each run used a 2 GB heap and
four active processors. The measurements exclude Swing and snapshot export.

| Cumulative changes | MB allocated per one-second tick | MB allocated per 100 ms tick |
| --- | ---: | ---: |
| 9a990a4 baseline | 31.57 | 22.23 |
| Room intersections | 26.32 | 18.32 |
| Demand and production forecasts | 24.54 | 17.30 |
| Shopping scans | 22.31 | 15.79 |
| Exploration distances | 21.27 | 15.14 |
| Availability evidence | 20.62 | 14.82 |

Allocation is the mean on the simulation thread. Some full replays ran
alongside tests, so individual wall times varied with machine load.

A second check alternated the original and final functions in a single
JVM, reversing the order each round. Each pair started from the same
snapshot and ran 100 ticks. All 18 pairs produced identical datoms.
The table gives median wall seconds for four timed pairs per window
after two warm-up pairs. The small early difference was within the
variation between runs.

| Window | Original | Final |
| --- | ---: | ---: |
| Fast-forward from 200 seconds | 0.743 | 0.705 |
| Fast-forward from 1,000 seconds | 2.271 | 1.886 |
| Normal playback from 1,000 seconds | 1.510 | 1.287 |

The town and desktop suites passed 635 tests with 3,332 assertions.
The development JVM was reloaded.

## Existing knowledge issues

Both cases below reproduced on 9a990a4. The performance changes retain
the same rules.

- In the 2,000-second snapshot, asking Joan to choose a source for one
  garment targeted Edith at her remembered position. Changing only Edith's
  activity to study, about 392 units away, redirected Joan to Edith's
  workshop. The shopping scan removes studying and experimenting residents
  before checking visibility. Trade execution can also abandon an unseen
  seller for the same reason. A separate fix should apply that information
  only when the buyer can observe it or learns it from a report.
- In a controlled exploration case at [144, 144], a citizen who had explored
  only the current region chose [48, 144]. Adding an undiscovered room
  with its closest wall 86 units away, beyond the sight radius of 84,
  changed the target to [144, 48]. Exploration ranks routes using all rooms.
  Separate destination ranking using known obstacles from collision checks
  using the actual world.
