# PER-43 - Time water collection at each well

## One implementation step

Use arrival times on drink, jug and irrigation actions to share each well
in arrival order, breaking ties by citizen ID. Resolve handoffs at simulation
event boundaries. Keep waiting separate from work and allow conversation
until service starts. Check interruption, access and dryness, stored water,
planning, skill practice, labour cost and fast-forward.

Compare the expanded town at 06:00 to 22:00 and through the first harvest
with timed draws alone and with queues. Review and test the change before
committing. Leave well selection, construction and social learning alone.

## Replay results

I advanced fresh default towns in one-second steps from 06:00, first to
22:00 and then through four full days. The baseline was `ebbecde`. For the
timing control I allowed every arrival to start drawing immediately, keeping
the same drink, jug and irrigation durations. The queued run used one line
per well. I issued no construction orders.

| Period and rules | Queue seconds | Water trips (km) | Irrigation (km) | Awake and thirsty (person-hours) | Waterings |
| --- | ---: | ---: | ---: | ---: | ---: |
| First 16 hours, baseline | 0 | 25.35 | 16.79 | 6.64 | 22 |
| First 16 hours, timed | 0 | 25.14 | 16.57 | 7.03 | 22 |
| First 16 hours, queued | 268 | 25.14 | 16.57 | 7.34 | 22 |
| Four days, baseline | 0 | 89.71 | 58.42 | 22.80 | 78 |
| Four days, timed | 0 | 88.59 | 57.25 | 25.29 | 78 |
| Four days, queued | 1,153 | 88.58 | 57.25 | 24.78 | 78 |

Four-day household totals below follow the same order in each column,
baseline / timed / queued. Alice's totals include Hugh.

| Household | Water trips (km) | Awake and thirsty (seconds) | Queue seconds |
| --- | --- | --- | ---: |
| Joan | 34.21 / 33.87 / 33.86 | 13,729 / 14,529 / 14,552 | 32 |
| Will | 34.25 / 33.45 / 33.45 | 13,730 / 14,491 / 14,491 | 0 |
| Agnes | 5.40 / 5.40 / 5.40 | 5,470 / 6,189 / 6,215 | 42 |
| Alice | 7.65 / 7.66 / 7.66 | 29,630 / 33,332 / 32,399 | 228 |
| Edith | 3.84 / 3.85 / 3.85 | 10,396 / 11,022 / 9,887 | 245 |
| Robert | 3.84 / 3.84 / 3.84 | 8,751 / 10,387 / 10,550 | 606 |
| Thomas | 0.52 / 0.52 / 0.52 | 390 / 1,110 / 1,110 | 0 |

Both farmers completed 11 waterings by 22:00 and 39 each over four days in
all three runs. Each harvested 9 kg of potatoes, 24 kg of onions and 4 kg
of flax before tax. No other household harvested crops. Water trips include
seeking water, jug runs and irrigation. Distances sum displacement each second
using the starting activity, except for the irrigation column which uses the
ending activity to match PER-42. Waiting and awake thirst are sampled at
the start of each second. Thirst means at most 300 ml. Including sleep gives
192 person-hours of thirst in each four-day run. Different trip timings
change later decisions, so the lower awake thirst with queues than with
timers alone does not establish a benefit.

In a separate check six visitors arrived one per minute or all at once.
Both groups finished six drinks in six minutes. Only one person drew at a
time. The first group had no waiters, the second started with five and
broke ties by citizen ID.

The three outlying households waited about 74 seconds combined. I would
defer a private well proposal based on congestion. Irrigation travel alone
took about 11 person-hours at 1.4 m/s, so a future comparison of shorter
routes could test the value of a well near the fields.
