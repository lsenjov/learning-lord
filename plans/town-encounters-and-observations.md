# Town encounters and observations

Preserve personal knowledge, exact observation and contact times, and task
decisions. Review, replay and commit each step separately.

1. Reject people too far away to meet before checking supplier eligibility
   and individual walking speeds. Cover moving contacts and speed limits.
2. Index landmarks and exploration regions by location. Retain exact sight
   and wall checks, stale memory correction and geometry invalidation.
3. Share contacts when all visitors at a public place occupy the same
   point. Preserve individual visit records and mixed-position visibility.
4. Avoid processing an unfinished craft or a market wait twice at the end
   of a step. Keep interruptions, completions and trades at their exact time.

Compare ordered DataScript datoms including transaction IDs against
`bf75074` in the seed-zero 40-person town. Cover short playback steps,
one-second steps, trade, exploration and busy markets. Run the town and
desktop tests, reload the development JVM and time paired replays without
rendering.

## Verification

All six replay windows matched the ordered DataScript datoms from
`bf75074` after each step, including transaction IDs. The windows used
33 ms and 100 ms steps from the 1,000 s snapshot, and 1 s steps from the
2,000, 4,000, 7,400 and 10,800 s snapshots. Each began after 20 steps.
Separate sight comparisons matched in 8,784 cases across two towns,
including edits, changes to map dimensions and restoration of old snapshots.

Over 400 steps of 100 ms, the same 8,618 sight updates required 631,678
point visibility tests, down from 4,152,461. Detailed first-contact checks
fell from 17,797 to 73. Citizens chose tasks 32 times in both replays.
Over 300 steps of 1 s in the busy market, the simulation skipped all
243,600 pairwise visitor checks and retained all 8,700 public place checks.
End-of-step market calls fell from 8,897 to 46.

A separate run from town creation matched all six original checkpoints
through 10,800 simulated seconds. The combined town and desktop test
suites passed 687 tests with 3,558 assertions.

## Timings

Both versions ran in the same JVM without rendering, alternating which
ran first. Each window began 20 steps after the snapshot. Values are the
medians of five paired runs after two warmup pairs. Allocation measures
the simulation thread only. All 35 pairs finished with identical datoms.

| Snapshot | Steps per run | Before (ms/step) | After (ms/step) | Before (MB/step) | After (MB/step) |
| --- | --- | ---: | ---: | ---: | ---: |
| 1,000 s | 160 x 100 ms | 3.837 | 3.084 | 4.181 | 3.245 |
| 2,000 s | 110 x 1 s | 4.777 | 4.194 | 4.348 | 3.541 |
| 4,000 s | 130 x 1 s | 3.443 | 3.001 | 3.311 | 2.787 |
| 7,400 s | 200 x 1 s | 1.903 | 1.622 | 1.932 | 1.670 |
| 10,800 s | 240 x 1 s | 1.830 | 1.578 | 2.156 | 1.843 |
