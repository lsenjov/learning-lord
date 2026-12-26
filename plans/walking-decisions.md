# Defer decisions on unfinished walks

In one implementation and review step, end an ordinary movement update
after recording time and sight when the step runs out mid-walk. Reconsider
at the start of the next step using the current town. Keep arrivals, hunger,
thirst and bedtime immediate, including exact ties with the step boundary.
Leave scheduled actions, leisure, conversations and playback unchanged.

Check the decision count, exact boundaries and conversation opportunities.
Run the town tests. Compare two and ten minutes from the paused town and
ten minutes from a new town against the original simulation. Measure time
separately from counting decisions.

## Results

Urgent walkers still reconsider immediately. This covers both a need that
falls due at the boundary and an already thirsty citizen spotting a well.

Replayed the paused eight-citizen town from 307528632 ms and a new default
town in one-second steps. Each replay ended with the same database values
as before, comparing entity, attribute and value without transaction IDs.

| Replay | Work decisions before | Work decisions after |
| --- | ---: | ---: |
| Paused town, 2 minutes | 975 | 491 |
| Paused town, 10 minutes | 3,022 | 1,530 |
| New town, 10 minutes | 4,005 | 3,594 |

For the two-minute replay, median elapsed time fell from 880 ms to 521 ms.
The comparison alternated the old and new versions of advance-citizen in
one JVM for 11 pairs after five warm-up pairs, without step counters or
desktop rendering. Other towns can see different gains. A deferred choice
can also change if someone else moves before the next step.
