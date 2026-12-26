# Expanded household economy

Keep the eight-person town available for comparisons. A new game will start
with 40 people in 30 households. Existing saves keep their residents.
The intermediate settlements have 17, 25 and 35 adults. Keep ordinary
foraging and simple production available. No guaranteed sales, outside trade,
spoilage, seasons, credit, migration or general happiness score.

## Implementation steps

1. Stage 0 foundations and the first complete food chain (stage 1).
   Measure the previous town at e6811ba. Separate recipes, goods and needs,
   include work displaced by gathering, queued production water, wheat,
   milling, baking, construction and storage, competition for equipment,
   recipe costs and household food reserves. Implement deliberate study
   (PER-41) and learned market attendance (PER-48). Keep the old scenario.
2. Stage 2. Introduce fishing and remembered replenishment, rope and nets,
   cooked meals, shared cooking equipment, food variety and durable items.
   Exercise alternative inputs, household cooking, wear and replacement.
3. Stage 3. Add pastures and collective flocks, livestock collection, joint
   products, leather, passive processing, clothing choices, footwear,
   blankets, candles, observation and learning about useful purchases
   (PER-54). Verify cost allocation, ownership and conservation.
4. Stage 4. Add mining, charcoal, iron and tools. Integrate repairs,
   productivity, construction upgrades and equipment procurement. Make
   the expanded settlement the new desktop default. Complete inspection,
   graphics, reporting, save checks and performance comparisons.

Each step includes tests, reloading the development JVM, independent review,
corrections and a commit. Re-review high and medium fixes. Use small
scenario tests for individual causal chains and timed replays for integration.
Leave long-run calibration and the remaining Linear investigations for later.

## Baseline

A separate JVM replayed e6811ba from 06:00 for seven elapsed days with
the existing demand comparison (one-second steps, seed zero). With the
workshop foraging fallback removed there were 477 forage batches (119.25
person-hours), 20 ordinary goods sales, no clearance sales, 30 out-of-stock
inquiries, one berry sale and four onion sales. Wall time was 400.8 seconds.
These numbers supersede the earlier pre-fix, zero-food-sales example.

## Stage 1 verification

The seed-zero grain town advanced 15,000 one-second ticks (4h 10m) in
86.9 seconds in a separate JVM. All 576 town and desktop tests passed
before the final focused construction and market regression checks.

## Stage 2 verification

The seed-zero 25-person replay advanced 11,000 one-second ticks in 148.1
seconds. At 09:00 the ledger contained 156 entries, including inquiries.
The first full pass found three calls to the earlier food allocation arity.
The compatibility fix and review corrections passed 70 focused tests.

## Stage 3 verification

The 35-person settlement completed 4,000 one-second ticks in 155.3 seconds
in a development run. Observing places while walking was the largest
sampled cost. Targeted scenarios exercise passive batches, the split
between food and animal byproducts, live surplus, travel and meal timing.
The timber tests now check the combined cost of the timber product and bark.

## Stage 4 verification

The new desktop game and restart use stage 4. The original scenario remains
available through `town/initial-town`. Use `town/expanded-town` with a stage
from 1 through 4 for the intermediate towns. Settling a household advances
an earlier scenario only as far as needed for the incoming profession.
Existing citizens retain their knowledge and no extra households are added.

The industrial settlement has 20 professions, 73 recipes and 63 market goods.
A seed-zero replay during integration completed 5,500 one-second steps in
289.5 seconds, roughly 19 simulated seconds per wall second. This is an
early-morning sample. It does not measure a full day or long-term balance.

The legacy six-resident EDN dump advanced without acquiring new residents.
The expanded database round-tripped through EDN with identical datoms and
an identical next step. Headless Swing checks rendered the register, all 30
household views and all 40 citizen views. Separate checks settled one
household of each profession into the original town and advanced it.

Review corrections cover material requirements on existing commissions,
repeated workstation upgrades, attempting another repairer after refusal,
tool eligibility for learned work and partial tool life. The market test
also checks that an interrupted negotiation records a single missed purchase.

The final town and desktop suite passed 613 tests with 3,261 assertions.
The final 800-second smoke test retained 400,000 household coins across
40 citizens and 30 households. The last independent review found no
remaining high or medium findings in the corrections.
