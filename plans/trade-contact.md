# Trade contact timing

One implementation and review step. Preserve contact at the start of an
interval. During movement, compare both people's positions at the same
time and stop at a change of contact before crediting the next interval.
Keep the two-metre range, doorway visibility and negotiation deadlines.

Reproduce Lucy and Robert at Helen's door and Gilbert and Walter approaching
in open ground, with the participants processed in both orders. Check
genuine separation, immediate contact, conversation interruptions and
turn deadlines. Run the town and desktop suites and reload the development
JVM. Replay the seed-zero 40-person town and the original 1,000-second
checkpoint to measure remaining retries. Reassess repeated zero-duration
checks after correcting contact timing.

## Results

The original saved exchanges now give the same positions and contact times
in both processing orders. At 1,756,477 ms Lucy and Robert walk the full
523 ms without breaking contact. At 1,161,134 ms Gilbert and Walter enter
talking range after 1 ms. A separate check moved Lucy one millimetre left
and verified that the wall really does break contact after 4 ms.

The original 1,000-second checkpoint replay required 114 extra whole-town
passes across 1,399 slices, down from 685 across 1,583 slices. Simulation
thread allocations averaged 40.24 MB per one-second step, down from
50.88 MB. The corrected timing changes later decisions. This replay ended
with 125 ledger entries, compared with 143 before the fix.

A fresh seed-zero 40-person town ran for 2,000 one-second steps with 207
extra passes across 2,768 slices. Neither replay repeated a zero-duration
check within a retry loop, so there was no work for a cache to save.

All 627 town and desktop tests passed with 3,315 assertions. The development
JVM was reloaded.
