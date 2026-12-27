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
