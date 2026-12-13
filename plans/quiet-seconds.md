# Fast forward through quiet seconds

The current town spends most of its time repeating decisions that leave the database unchanged. Keep the same one-second steps and clock transactions. Reuse a quiet result only for the exact immutable snapshot it produced and only while every resident is known to be waiting. Resume normal processing before any possible deadline or immediately after a town edit.

1. Add the guarded fast path and regression tests. Compare fixed-length replays against the original code, measure a full day on the same snapshot, run the suite, review and commit.
