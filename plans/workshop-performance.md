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
