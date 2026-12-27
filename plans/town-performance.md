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
