# PER-45 and PER-46 - Discretionary time

Implement and review each step independently. Record observations before and
after leisure becomes available. Leave calibration for a separate pass.

1. Give starting residents and arrivals reproducible Big Five traits. Use
   neutral traits for old saves. Consolidate hands-on time by activity at
   night, alongside existing skill learning.
2. Project social need and boredom from elapsed time at activity boundaries.
   Integrate habituation, retain exposure across interruptions, reset it on
   sleep and expose the result through citizen inspection.
3. Count reciprocal conversation, negotiation and joint instruction, including
   simultaneous work. Exclude proximity and observation. Measure ordinary life
   before adding leisure.
4. After an idle wait and fresh work check, compare staying, returning home,
   visiting known public places and walking. Use personal observations,
   openness, anticipated stimulation, company and travel cost. Preserve idle
   and blocked capacity accounting and allow duties to interrupt an outing.
5. Let available citizens independently choose to spend time together and
   leave. Keep ordinary information exchange available and schedule decisions
   at satisfaction and competing deadlines.
6. Compare matched scenarios and the same town before and after leisure.
   Verify save round trips, sleep, partial steps, personality effects,
   habituation, failed visits and economic reporting. Document observations
   and any remaining tuning questions.

Keep PER-46 as a dependency for downstream issues. Leave work avoidance,
relationships, other trait effects, intrinsic interests, secondhand gathering
knowledge, pricing and negative consequences outside this change.

## Comparison before tuning

I ran `learning-lord.town.leisure-comparison/run-day` for 86,400 one-second
advances of a fresh default town with eight citizens. The baseline uses the
town sources from `f0bc4df` (needs and ordinary engagement only). The second
run uses `62f8229` with outings and voluntary company. Both use the same seed.
The clock starts at 06:00. The 18:00 rows use elapsed hour 12, before sleep
clears daily exposure.
To repeat either run, put that revision's town source directory first on the
classpath, followed by the current town tests and the development classpath.

| First day | Baseline | With leisure |
|---|---:|---:|
| Citizens at maximum social need at 18:00 | 8 | 4 |
| Citizens at maximum boredom at 18:00 | 4 | 0 |
| Distinct partners per citizen by 18:00 | 7 | 7 |
| Visits observed at the west well | 19 | 55 |
| Visits observed at the market square | 11 | 62 |
| Visits observed at the chapel well | 25 | 110 |
| Recorded conversations | 45 | 52 |
| Production hours | 10.75 | 10.75 |
| Work travel hours | 12.06 | 12.06 |
| Blocked hours | 0 | 0 |
| Idle hours | 43.86 | 44.46 |

All eight residents had already engaged with every other resident by 10:00
in both runs. Public visit counts include passing through on other business.
Of 96 deliberate visits with time spent at the destination, 44 included
reciprocal engagement. Of the other 52, 43 were additional unsuccessful visits
by the same citizen to the same place. They need not have been consecutive.
Failure means no reciprocal engagement, even if other people were present.

The replay leaves two questions for tuning. How much discretionary time did
the four residents at the social cap have? How strongly should previous
failures and travel costs influence the next choice? No calibration was applied.
The change in idle hours includes counting discretionary trips home as idle.
The blocked weaver and idle carpenter are covered by separate fixtures.

## Matched observations

With a one-minute walk to an unfamiliar square, identical memories and
four independent decisions after one to four hours of solitary work, the
neutral citizen chose a visit twice. At maximum openness, a citizen with low
extraversion chose one visit and one with high extraversion chose three.
At minimum openness, neither chose a visit. Changing the remaining three
traits alone made no difference.

The tests also compare repeated bowls with a switch to water jugs, novice
and experienced workers, sustained company and solitary work, interrupted
visits, sleep, saved intervals and normal and accelerated advances.
A visit uses the five-minute idle window including travel. Citizens reconsider
work each minute of an outing and can leave earlier for urgent needs.
At an exact boundary, inspection can briefly show the preceding activity's
stimulation until time advances. Elapsed totals use the boundary itself.
