# Persistent walking tasks

Keep a citizen's purpose and destination while moving. Continue sight,
needs, time accounting and interactions. Reconsider on relevant personal
observations, completion, interruptions, a known deadline or a blocked
route. Finish exploring when sight covers the target region. Do not add
a periodic work check.

1. Retain water exploration for thirsty citizens and farmers. Test need
   boundaries, discovery and exploration completion.
2. Retain commercial exploration. Include visible trading opportunities,
   knowledge, commitments and the time to depart for a known market.
3. Retain the remaining uncommitted walks, including home, forest and food
   trips. Verify the integrated simulation and measure the 40-person town.

For each step, compare the interruption rules against the existing decisions
before enabling them. Run focused tests, review and commit separately.
Compare the updated town with the household-knowledge baseline, including
a normal playback window and market opening. Keep the simulation interval,
committed actions, pathfinding and economic priorities unchanged.

## Verification

Used the 40-person town from `(expanded-town 4 0)` and the planner from
`5d9cd59` as the baseline. Over 400 steps of 100 ms starting at 1,000 s,
calls to `work-choice` fell from 7,335 to 44. These counts measure how often
the planner ran. A call can select the same task again.

Timed the two planners in alternating order in one JVM without rendering.
Each figure is the median time per step across five runs after two warmups.
The samples were taken before the final sleep and public bed checks.

| Start | Steps per run | Before | Persistent walks |
| --- | --- | --- | --- |
| 1,000 s | 150 x 100 ms | 8.74 ms | 4.89 ms |
| 4,000 s | 120 x 1 s | 11.61 ms | 4.19 ms |
| 7,000 s | 120 x 1 s | 27.93 ms | 17.35 ms |

The replay matched all 12 baseline checkpoints through 7,400 s, including
the normal playback window. Comparisons excluded transaction IDs and
`:citizen/walk`. The town and desktop suites passed 670 tests with 3,496
assertions. A separate doorway test checks that a citizen remembers an
occupied bed until they see it free or go to sleep.
