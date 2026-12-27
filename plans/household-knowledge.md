# Household knowledge and daily goals

1. Make household decisions personal. Keep snapshots of the purse and
   stores for travel, refresh them at home and account for the citizen's
   own transactions. Validate transfers and payments against real stock.
   Replace private reads of housemates' plans, work, packs and experience
   with personal expectations. Use completed breakfast turns to communicate
   production goals and ingredient needs for the day. Keep actual promises,
   later conversations and physical observations distinct from predictions.
   Test these changes together because the decisions consume the records
   produced by breakfast, then review and commit.
2. Verify the integrated behaviour with the town and desktop suites and
   a 40-person replay. Update the documentation to reflect the verified
   rules and limitations, then review and commit.

Keep exploration and scheduling unchanged. Missing breakfast can lead to
duplicate errands. Nobody should learn that a housemate has changed plans
from the change alone.

## Verification

The town and desktop suites passed 654 tests with 3,439 assertions. The
development JVM advanced a fresh 40-person town by 100 ms after reload.

In a staged morning with all 40 residents waking together, 10 listeners
remembered workshop plans and 10 promises were made. Each remembered plan
matched a completed breakfast turn attended by that listener.

A separate seed 0 replay ran 7,400 one-second steps from the normal start.
It finished with 40 citizens and 230 ledger entries. At each 1,000-second
checkpoint and at the end, balances and quantities in packs and chests
were nonnegative.
