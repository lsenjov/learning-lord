# PER-61 - Woodland work

1. Spread workers across one woodland. Give the expanded town a physical
   footprint, stable reachable destinations and reproducible variation by
   visit. Keep output, timing and conversation rules fixed. Compare with
   the current expanded town and commit after review.
2. Add renewable timber. Check stock at the work spot, handle competition
   and regrowth, test persistence and measure the change before committing.
3. Use personal observations to weigh the walk against expected availability.
   Compare searches, output and food security before deciding whether to
   extend depletion to food. Review and commit.

Measure fresh household towns over three days in one-second steps. Check
normal speed, accelerated playback and exports separately. Leave the
compact scenarios and old point woodlands usable.

## Step 1 - Placement

The woodland extends from (516, 993) to (636, 1033), below Agnes's grant.
Its 15 spots are 24 m apart horizontally and 14 m vertically. A citizen's
ID selects the starting offset. Advancing seven places per visit cycles
through all 15. A worker can repeat a block where they are standing.
The original landmark remains the discovery point and source of goods.

## Matched results

Each run starts at 06:00 in a fresh household town. The baseline is
`ae55aaf`. The map, market and two-metre conversation range are the same.

| Three days | One point | Spread |
| --- | ---: | ---: |
| Woodland conversations with a turn | 101 | 0 |
| All conversations with a turn | 207 | 108 |
| Woodland encounters | 83 | 7 |
| Pair-minutes within 2 m | 13,115 | 7 |
| Peak simultaneous work spots | 1 | 5 |
| Woodland travel, hours | 4.26 | 4.28 |
| Timber travel, minutes | 6.50 | 7.25 |
| Logs / planks / firewood | 3 / 4 / 10 | 3 / 4 / 10 |
| Foraging, person-hours | 156 | 156 |
| Roots and berries, kg each | 31.2 | 31.2 |
| Minimum household food, kcal | 6,000 | 6,000 |
| Person-minutes past meal deadline | 9,361 | 9,334 |

The replay sampled positions once a minute. An encounter starts when a
pair first appears within 2 m in the woodland after being apart. Brief
crossings can be missed. Travel uses one-second movement samples during
food seeking and woodland work trips, divided by 1.4 m/s. This includes
food exploration and is a proxy for search time. Output counts completed
goods before tax. Meal deadlines can pass while working or asleep even
with food in storage. The counts alone do not establish hunger from a
shortage. One town cannot establish typical behaviour across layouts.

## Step 2 - Renewable timber

Start with one harvestable log per spot. Starting to cut on site consumes
that tree. The usual timed work must finish before the log enters the pack.
No one reserves trees while walking. The spot is available again 48 hours
after cutting starts. Storing the next available time avoids ticking trees.
Fallen wood and food do not consume timber.

The three-day timber run matched the spread column above on every measure.
Three cuts did not exhaust 15 spots. In a separate two-cutter test the
first arrival took the last tree and the other had to choose again. The
depletion survived a town dump and reload. A second harvest succeeded at
48 hours. A second test checks close arrivals within one simulated second
and with the same second split across steps.

## Step 3 - Learning

A cutter starts with a 24-hour guess and waits another day after a failed
attempt. After cutting again, they estimate recovery halfway between their
last empty observation and this success, measured from the previous cut,
with a 12-hour minimum. Once a spot is worth retrying, the cutter will walk
up to 30 m farther for a spot that last yielded timber. Only personal visits
change this record. Two citizens with different histories chose different
spots in a test, and both the tree and the observer's record survived export.

A long gap between checks can lead to a long wait. A second success after
30 days without an intervening check gives a 15-day estimate. The short
replay cannot tell us whether this needs tuning.

| Three days | Renewable timber | With learning |
| --- | ---: | ---: |
| Woodland conversations with a turn | 0 | 1 |
| All conversations with a turn | 108 | 107 |
| Woodland encounters | 7 | 8 |
| Pair-minutes within 2 m | 7 | 22 |
| Peak simultaneous work spots | 5 | 4 |
| Woodland travel, hours | 4.28 | 4.21 |
| Timber travel, minutes | 7.25 | 6.47 |
| Logs / planks / firewood | 3 / 4 / 10 | 3 / 4 / 10 |
| Foraging, person-hours | 156 | 157 |
| Roots and berries, kg each | 31.2 | 31.4 |
| Minimum household food, kcal | 6,000 | 6,000 |
| Person-minutes past meal deadline | 9,334 | 9,332 |

This stage also uses the chosen foraging spot when estimating the trip
cost. Three cuts are too few to establish a benefit from learning. The
timber-only replay preceded the close-arrival fix. The competing arrival
tests cover that case separately.

## Food decision

Leave berries, roots and fallen wood undepleted. In the final replay,
157 hours at 300 kcal per hour yielded 47,100 kcal before tax, about 82%
of the eight residents' 57,600 kcal requirement over three days. The lowest
household reserve observed so far fell from 10,800 kcal on day one to
8,400 on day two and 6,000 on day three. Of the 9,332 person-minutes past
a meal deadline, 498 were awake and 60 of those had no food in the pack.
Household storage could still hold food. There is little evidence here
for how much lost gathering time households could tolerate over a longer
period. Test a longer food budget before limiting edible stock.
