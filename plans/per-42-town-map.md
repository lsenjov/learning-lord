# PER-42 - Expand the default town

## One implementation step

Measure the current household town, then move the homes, grants, resources and
two working wells together on the 1,152 by 1,056 m map. Keep the existing
small scenarios and saved towns intact. Use the actual dimensions for survey
marks. Keep sight, movement, knowledge, trading and water collection unchanged.

Check the three furnished routes to (576, 550), land and access, wet and dry
wells, and full and zoomed views. Replay the same interval before and after,
record drinks, meals, irrigation, foraging and trade for PER-43 and PER-47,
run the tests and workspace check, and review the complete change before commit.

## First-day baseline for PER-43 and PER-47

I replayed fresh default towns from 06:00 to 22:00 in one-second steps, with
the same starting supplies and no interventions. The original build was
`cc9f5f8`. Times below are elapsed minutes and seconds from 06:00 for drinks,
and local clock times for the first meal.

| Resident | Original drink | Expanded drink | Original meal | Expanded meal |
| --- | ---: | ---: | ---: | ---: |
| Joan | 2:50 | 8:10 | 12:06:12 | 12:36:28 |
| Will | 1:18 | 8:10 | 12:07:16 | 12:36:32 |
| Agnes | 1:28 | 9:41 | 12:00:00 | 12:00:00 |
| Alice | 0:47 | 0:36 | 12:30:13 | 12:40:49 |
| Hugh | 0:50 | 0:39 | 12:31:42 | 12:40:49 |
| Thomas | 1:05 | 0:35 | 12:00:00 | 12:00:00 |
| Edith | 2:28 | 0:39 | 12:43:28 | 12:56:19 |
| Robert | 5:14 | 0:39 | 12:37:03 | 12:47:20 |

| Town totals | Original | Expanded |
| --- | ---: | ---: |
| Irrigation jobs started / completed | 35 / 33 | 24 / 22 |
| Irrigation walking | 9.55 km | 16.79 km |
| Food searches / walking | 12 / 1.61 km | 12 / 5.98 km |
| First observed foraging start | 06:30:25 | 08:35:23 |
| Foraging work blocks started | 62 | 54 |
| Combined foraging time | 59.37 h | 51.83 h |
| Trade actions started / walking | 39 / 2.79 km | 44 / 4.45 km |
| Trade ledger outcomes | 13 out of stock, 1 lost contact | 14 out of stock |

Travel sums each resident's displacement per second using the activity at
the end of the second. Turns and transitions make these distances approximate.
Food searches count entries into `:seeking-food`, excluding general
exploration. A resident can start consecutive foraging blocks at the
forest without another trip. Trade actions include leads that never reached negotiation.
Neither run had a successful purchase. Everyone started with 12,000 kcal, so
the first meal alone says little about long-term food supply.

With furnished routes and no stops, Joan and Will each took 299.65 s and
Agnes took 301.09 s to reach the centre. All eight residents could reach
both wells and the forest. I checked the doors, 24 fields, sawbench, shared
loom and renders of the estate, town, farm and shared home.
