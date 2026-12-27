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
