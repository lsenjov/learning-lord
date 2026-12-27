# Town simulation performance

Keep movement, observations, personal knowledge, prices and negotiation
deadlines intact. Measure with the same 40-person replay windows as the
profile. Review and commit each step separately.

1. Skip wall scans for people at the same position. Check both crowds and
   visitors separated by walls.
2. Reject points outside the sight radius on either axis before measuring
   distance. Preserve the exact circular boundary and indoor visibility.
3. Reuse production purchase plans on workshop walks. Check changes to
   relevant personal information and deadlines, encounters, arrival and
   negotiation turns. Compare decisions and state against the baseline.
4. Trace room and landmark changes, including edits between steps and
   construction during a step. Reuse geometry only where invalidation is
   reliable. Check movement, visibility, furniture and additions.

Run the town and desktop suites and compare normal playback and fast-forward
with the baseline. Keep profiling tools and replay data outside the project.

## Verification

Compared with `3af5736` in the seed-zero 40-person town. All six checkpoints
through 7,400 simulated seconds and five shorter replay windows matched.
The comparison excluded DataScript transaction IDs and the new purchase
check timestamp. The town and desktop suites passed 679 tests with 3,540
assertions.

Over 400 normal ticks starting at 1,002 seconds, buyers recalculated
production purchase plans 7 times, down from 930. The simulation still
checks for a potential supplier on the walk. Buyers at home or with
outstanding commitments, assigned construction orders or processing
batches retain the full supply check.

Compared both versions in the same JVM without rendering, alternating
which ran first. Each window started 20 steps after its snapshot.
The table shows median wall time per step over five pairs following two
warmup pairs.

| Snapshot | Steps per run | Before | After |
| --- | --- | --- | --- |
| 1,000 s | 160 x 100 ms | 5.32 ms | 3.47 ms |
| 2,000 s | 110 x 1 s | 5.56 ms | 3.78 ms |
| 4,000 s | 130 x 1 s | 4.00 ms | 2.87 ms |
| 7,400 s | 200 x 1 s | 2.34 ms | 1.74 ms |
