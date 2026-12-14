# Nighttime learning

1. Implement and verify the complete sleep-to-wake lifecycle. Replace pruning with retained observations, move price revision into pure learning over an immutable bedtime snapshot, and submit work to a bounded executor. Apply finished transactions to the current simulation incrementally, waiting for remaining work at actual wake and before export. Keep sleeping sellers available and protect newer trade memories. Pause, surface and log failures with their stack traces. Test retry, breakfast, fast-forward, failure and save paths, benchmark the cost of retaining observations and learning, review and commit.

The first learning process uses outstanding price signals only. A later work unit will consolidate experience. Job handles belong to the runtime, outside persisted town data. Worker completion order may affect when a price becomes visible during sleep.

## Verification

The default town advanced seven days in one-second steps. The previous implementation took 45.1 seconds and kept 97 observations. The final run took 47.9 seconds and kept 1,058. Both recorded 105 ledger entries, with matching entry counts and household balances at every midnight. These single runs include JVM warmup, so the timing is indicative only. Retained observations will keep growing until consolidation is implemented.
