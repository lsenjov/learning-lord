# Fast forward performance

Use a fixed copy of the running town with three idle farmers. Measure repeated one-second advances before and after each step, and compare the resulting town data. Keep the simulation clock, decisions and work accounting unchanged.

1. Reuse routes for repeated endpoints under unchanged geometry. Bound the cache for moving citizens and test invalidation, including unreachable routes. Benchmark, test, review and commit.
2. Avoid redundant farm planning while fields have no available work. Preserve when farmers can act and how blocked time is recorded. Benchmark, test, review and commit.
