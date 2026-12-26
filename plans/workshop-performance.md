# Workshop decision performance

Preserve the order of recipe choices, supplier preferences, purchase quantities,
fuel choices, unloading, and the plans used for pricing. Keep simulation timing
unchanged. Use the seed-zero, stage 4 town with one-second steps.

1. Reuse supplier lookups for a material within one workshop decision.
   Keep failed lookups local to that decision. Test repeated lookups, quantities
   and reconsideration in a later decision.
2. Defer the 12-hour forecast until an input purchase is possible. Test
   unsuccessful searches, zero quantities, fallback choices and firewood.
3. Reprofile the same replay. Measure the cost of event boundaries before
   recommending any further changes.

For each code step, reload the development JVM, run focused tests, compare the
full datoms at 200, 1,000 and 2,000 seconds against b82292a, and get an
independent review before committing. Run the town and desktop suites on the
combined changes.

## Results

The 40-person replay ran from 06:00 to 06:33:20 in separate JVMs with a
2 GB heap and four active processors. Timings include the first 200 steps,
then Java Flight Recorder profiling for the remaining 1,800. They exclude
town creation, snapshot export and Swing. Each row is a single run, so
small timing differences can reflect machine load.

| Revision | Wall seconds | Simulated seconds per second | MB allocated per step on simulation thread |
| --- | ---: | ---: | ---: |
| b82292a original | 89.49 | 22.35 | 81.89 |
| 1eeff6e shared supplier searches | 85.27 | 23.45 | 74.72 |
| a22ee06 deferred forecasts | 58.18 | 34.38 | 35.39 |

All three exported datom lists matched the original byte for byte at every
checkpoint, including transaction IDs. A second check alternated the original
and final workshop code in one JVM from the 1,000-second snapshot. After two
warm-up pairs, the median for four 100-step runs fell from 5.81 to 2.83
seconds. Each pair ended with identical data.

Separate counters between 06:15 and 06:20 recorded the same 2,928 workshop
decisions. Supplier searches inside those decisions fell from 40,556 to
9,151 and material forecasts from 18,825 to 25. In the last 1,000 steps of
the full replay, material planning fell from 36.0% to 1.3% of sampled
simulation stacks. The town and desktop suites passed 617 tests with 3,274
assertions. The development JVM was reloaded.

## Remaining cost

In the final 1,000 seconds, 128 of 1,583 simulation slices required retries,
adding 685 passes over all 40 citizens. When a trade changes negotiation
state during a tentative walk but the change disappears at the start of
the slice, advance-to-event halves the duration and checks again. At
1,756,477 ms, Lucy's trade with Robert took 20 passes to advance 1 ms.
Investigate that case before changing the retry logic. The retries preserve
the order of contact, movement and interruptions. No event timing changed
in this pass.
