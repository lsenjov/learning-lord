# PER-44 - Learn when people gather at public places

## One implementation step

Observe accepted simulation snapshots once per simulated second, including
quiet intervals. Group awake outdoor visitors by the nearest visible public
well or market square within 8 m. Check sight between visitors. Leave the
forest, private places, conversations and destination choices alone.

Keep one active visit per observer. Deduplicate contacts across the visit
and within each period. Retain counts and equally weighted visit averages
after departure. Expose the estimates through `inspect-citizen` and preserve
active and completed visits in the existing town export.

Check empty and crowded visits, visibility, queue movement, period changes,
sleep and export. Compare the expanded town's observations with position
traces at normal and accelerated playback and check travel and well handoffs
against the same runs without observation. Reload the development JVM, run
the suites and workspace checks, then review the integrated change before
committing.

## Replay results

I replayed the first four minutes of a fresh default town using 40 ms
frames at normal speed and one-second frames at fast-forward. At each speed
I compared the position, activity, well, queue time and completion time of
each citizen every second with the same run on `f0f7fe2`. All samples matched.
Grouping those positions independently gave nine visits at each speed.
Eight had company. The visit counts, distinct contacts, mean simultaneous
company and last observation times matched `inspect-citizen`. Alice crossed
the market square alone. Hugh and Edith each saw the other there for ten
of their eleven samples.

In a separate 24-hour run at one second per step, the hashes of those same
movement and activity fields matched the baseline at all 86,400 steps.
The town recorded 57 visits, 38 with company. Estimates at 23:00 matched
those at 06:00 the next morning and survived an EDN dump and reload.

Sampling uses the first accepted snapshot at or after each second boundary.
An encounter entirely between samples can be missed.
