# Production and trade

**Implemented scope for segments 1 through 6.** The first economy test is about whether six citizens can find suppliers, make goods and trade using their own knowledge. Coins are deliberately plentiful. The default town runs all six segments. The farming-only scenario retains the initial rotation for comparison.

## Test town and citizen decisions

- Use two farmers (Joan and Will), two weavers and two tailors. Give each household 10,000 coins, for a fixed town total of 60,000. Labour valuations create no coins.
- Each citizen starts thirsty and carries five days of food (12,000 kcal from 8,000 g each of roots and berries). When carried food falls below 2,400 kcal, shop to replenish it to 4,800 kcal. Prefer buying available food to foraging. Forage for one hour as a fallback. Continue using the existing water, food, sleep, vision, exploration and direct-observation memory rules.
- One worn garment satisfies clothing for 20 days from the time it is put on. Stored garments do not wear out. Start the six citizens with 2, 5, 8, 12, 15 and 18 days of wear remaining. When replacement is due, use an owned spare first. Seek a garment when higher needs and the food reserve are covered. A shortage persists until the need is met. Citizens may hold any number of garments.
- Finish a work block before acting on personal needs. Thirst and bedtime can come due during work. Keep the existing one-hour forage block. Conversation occupies the initiator only. The person approached continues their work or movement.
- Keep objective world facts and each citizen's observations distinct in DataScript. Farmers plan from remembered field states. Buyers plan from remembered people, places, quotes and trades. The observer's public ledger supplies no knowledge to other citizens.

```mermaid
flowchart TD
    A[Finish current block and update memory] --> B{Personal need or food reserve due?}
    B -->|Yes| C[Attend to needs in priority order]
    C --> A
    B -->|No| D{Clothing due?}
    D -->|Yes| E[Use a spare or seek a seller]
    D -->|No| F[Choose farm work or a profitable recipe]
    E -->|Unavailable today| F
    F -->|Feasible| W[Perform one work block]
    F -->|Missing materials| M[Make the input or seek a supplier]
    M -->|Next job now feasible| W
    M -->|Still short| X[Try another feasible job]
    X -->|All jobs blocked on materials today| G[Forage for one hour]
    F -->|Stock targets satisfied and needs met| I[Idle]
    W --> A
    G --> A
```

## Fields, hauling and harvests

Each farmer starts knowing which 12 sections they own and where to inspect them. Arrange them in three rows of four near their own home, initially empty. Keep the existing wells and actual walking distances. Inspecting a section reveals crop, remaining watered growth, water balance and work state at the observation time. The farmer's own actions refresh that memory. An uninspected section has unknown condition. Project growth from the latest observation, including water and weed stalls, and verify the state on arrival.

| Per section | Rule |
|---|---|
| Sow | One active hour. Choose potatoes, onions or flax. Assume a seed supply. Growth starts after sowing and requires water. |
| Water | A whole load adds 24 hours to one section, up to 48 hours stored. Haul when at most 24 hours remain and stored water will run out before maturity. One job includes walking to a remembered well, filling for 5 minutes, carrying the load and applying it for 5 minutes. A dry well ends the attempt and updates memory. Keep hauling water separate from personal hydration. |
| Weed | One active hour per planting. Eligible after 24 hours of accumulated growth. At 48 hours of growth, an unfinished pass stalls growth until completed. |
| Mature | All three crops take 72 hours of watered growth. Dry or weed-stalled time delays maturity. Yield is preserved. |
| Harvest | One active hour. Credit goods to carried inventory on completion. One section yields 3,000 g potatoes at 0.8 kcal/g, 6,000 g onions at 0.4 kcal/g, or 1,000 g flax. Either food harvest provides 2,400 kcal. |

```mermaid
flowchart TD
    P{Need provisions and remember ripe food?} -->|Yes| H[Harvest food before foraging]
    P -->|No, choosing farm work| S{Any stalled section?}
    S -->|Yes| R[Restart growth. Weed first if both stalls apply on site]
    S -->|No| U{Imminent water or weeding stall?}
    U -->|Yes| V[Attend to the tightest deadline including travel and work]
    U -->|No| M{Mature section?}
    M -->|Yes| H2[Harvest]
    M -->|No| N{Empty section worth planting?}
    N -->|Yes| O[Sow]
    N -->|No| T[Top up eligible growing sections, driest first]
```

For the initial farming-only run, plant flax every fourth sowing and alternate potatoes and onions otherwise. Count a planting when sowing starts. Once valuation is in use, choose crops by profitability-weighted stock. Count expected yields of remembered sown sections alongside harvested stock. Replace the expected yield with the actual harvest once. The farmer can leave land unused.

## Finished goods and labour

| Job | Input | Output | Active work |
|---|---|---|---|
| Raise and harvest a section | Three loads of water and field work | One crop yield above | 3.5 hours plus walking |
| Spin | 200 g flax | 5 thread | 1 hour |
| Weave | 6 thread | 2 cloth | 1 hour |
| Make a clothing block | 1 cloth and 1 thread | 1 block | 1 hour |
| Assemble | 6 blocks and 1 thread | 1 garment | 1 hour |

Commit materials when a job starts and credit output once on completion. A seller can trade while working, including when the work finishes during the conversation. Committed materials are unavailable for sale.

```mermaid
flowchart LR
    F[One section: 3.5 h plus walking and 72 h watered growth]
    F --> P[Potatoes: 2400 kcal]
    F --> O[Onions: 2400 kcal]
    F --> L[Flax: 1000 g]
    L -->|5 h spinning| T[25 thread]
    T -->|18 thread and 3 h weaving| C[6 cloth]
    T -->|6 thread| B[6 clothing blocks]
    C -->|6 h block making| B
    T -->|1 thread| G[1 garment]
    B -->|1 h assembly| G
```

One garment takes one flax harvest, eight weaver hours and seven tailor hours, or **18.5 active person-hours plus walking**. At 40 coins per hour the chain's starting value is **about 740 coins before travel**. Earlier illustrative prices and half-hour or two-hour workshop examples do not set recipe rates.

## Choosing production

1. Calculate expected earnings per active hour from the citizen's own price memories, using starting values for unfamiliar goods. For a conversion, subtract the expected sale value of marketable inputs already held. For example, spending an hour turning thread worth 45 coins into cloth worth 60 earns 15 coins per hour. Acquisition or production cost is tracked separately for the seller's minimum price.
2. A job qualifies at **20 coins per active hour or more**. Use the full earnings per hour as the ratio weight. Crops earning 40 and 20 should have a 2:1 target, including a share for the crop at the threshold.
3. Measure each good's stock in **hours of that recipe's own production**, converting quantity by its batch yield and duration. Among eligible goods, choose the lowest stock-hours divided by profitability weight. Break ties in favour of higher profitability. If a desired output requires an input the citizen can make, work on the missing input. Recalculate after each block from stock actually held.
4. For workshops, target up to eight hours of output **per good**. A whole batch can complete even when the nominal target would be fractional. Inputs used in another recipe leave stock. Never withhold the inputs to a feasible garment just to maintain a block target. This target limits planned production, not ownership or sales.
5. Recipes with free inputs, including crops, have **no stock cap**. They still require labour, a worthwhile return and available capacity. A marketable input has value even when home-produced. For planting, include expected crop stock. For sale offers, count only available harvested goods.
6. If materials cannot be obtained today, try another feasible job. If all profitable jobs are blocked on materials, forage for one uninterrupted hour even with a full food reserve. If all stock targets are satisfied, return to needs and allow idle time.

## Buying materials and meeting sellers

- Shop when the **next job** lacks materials. Request the net shortfall for **up to 12 active hours of planned production**, stopping the lookahead at stock targets. Account for existing stock, intermediates to be produced, and thread needed directly as well as for cloth. This forecast sets buying quantity. Replan the actual work after each block.
- Buy as much of that shortfall as the seller offers and the household can afford at a workable price. To value a partial lot, allocate the offered units to outstanding material needs in planned job order. Add each allocated portion's maximum value for its intended job to get the lot's bid ceiling, capped by available coins. Jobs that receive none of the lot contribute nothing to the bid. Haggle over a fixed quantity and total coins. After a partial purchase, return to work as soon as the next job is feasible. Otherwise seek another seller for the remainder.
- A remembered workshop is a place to look. A reciprocal introduction teaches each citizen the other's profession. A remembered profession or workshop is a lead. Learn the actual stock and price by asking. Trade can happen anywhere the two meet.
- Among eligible sellers the buyer knows how to find, prefer the lowest remembered price for the good. Use the nearest known seller when prices tie or none are known. Approach within 2 metres and follow a moving conversation partner. Only the buyer spends their activity time on the conversation. A first meeting can combine introduction and inquiry.
- A farmer can sell only the food above 4,800 kcal of carried stock, counting all edible goods together. Protect inputs committed to current work. Workshop stock targets impose no restriction on selling. Recheck available goods and coins at acceptance and transfer both together. Concurrent buyers cannot both buy the last item.

## Prices and haggling

- Bootstrap a batch's value from its inputs' starting values plus **40 coins per active hour** for that recipe. The minimum acceptable labour return is **20 coins per active hour**. For a 3.5-hour harvest these give a 140-coin baseline and a 70-coin floor before walking. Account for walking when evaluating the actual return.
- Participants remember the good, quantity, total coins, partner, role and time. Use the latest comparable completed trade on the same side as the baseline. Quotes and rejected offers remain separate observations. Keep fractional unit prices when comparing offers and valuing a lot. Round only the whole lot's total: round the seller's minimum up and the buyer's maximum down. Round each opening offer or counter to the nearest whole coin within the speaker's limit. If no whole coin total satisfies both limits, the lot cannot sell.
- Track stocked inputs at weighted average acquisition or production cost. Carry the consumed share of that cost into each batch once. The seller's floor is consumed input cost plus 20 coins per hour of current processing. For profitability decisions, also consider what the inputs could fetch if sold directly.
- Seller opens about 10% above baseline with one batch for sale. Move the adjustment gradually toward 10% below baseline at eight saleable stock-hours, bounded by the floor. Eight hours also marks the full discount for uncapped crops.
- Buyer opens about 10% below their purchase baseline, capped by their maximum and purse. An input buyer's maximum is expected output proceeds less other inputs and the minimum return for the work. For food or a garment, the buyer uses their latest comparable purchase price for that good, or its starting value on a first purchase. Compare remembered food offers in coins per 1,000 kcal. Buying food takes priority over foraging even when the buyer has no paid work lined up. After an unsuccessful haggle, move that baseline halfway toward a higher remembered final quote for a later attempt. Each new conversation uses current prices.
- Each turn takes 10 seconds. Seller opens. Each citizen currently has **three offers of their own**, including their opening offer or first counteroffer. Space planned offers from opening price toward the private limit. Before countering, accept the current offer if it is at least as favourable as the next planned one. Either side can accept or reject early.
- A citizen marks their last allowed offer final. The recipient's next turn must accept or reject it against their limit. At full length the seller makes their third offer on turn five and the buyer answers on turn six. Maximum duration is one simulated minute. Leave individual offer limits available for later personality tuning.
- **Retry after the buyer's next sleep**, scoped to buyer, seller and good. This applies to failed haggles, an inquiry that finds no stock, and a purchase where the seller tells the buyer they took the last available stock. Receiving the full requested quantity alone reveals nothing about what remains. The buyer can still try other sellers or goods that day. Waking clears eligibility restrictions and sleep culls superseded memories. Keep the observed price or stock outcome as history.

## Public ledger and checks for the first run

Keep one observer-visible entry per negotiation, including failures. Record participants, good, fixed lot, time and an ordered history of turns with speaker, time, action, quoted total coins, final-offer flag and which offer an acceptance or rejection answers. Record actual quantity and coins transferred on success, or the no-sale outcome on failure. Citizens learn only from their own dealings.

1. Run both farms for at least two crop cycles. Check water and weed stalls, memory-based choices, separate ownership, walking costs and food produced per active hour against the forest's 300 kcal/hour.
2. Trace one flax harvest into one garment. Check the 18 thread woven and seven used directly. Verify reserved inputs, worn versus carried garments and the staggered replacement dates.
3. Exercise a sale through the normal planner. For an illustrative lot at baseline 40 with a seller floor of 20, the seller asks 44. An eligible buyer counters at 36. The seller accepts because their next planned ask was 32. Check goods, balances of 10,036 and 9,964, participant memories and the ledger.
4. Hold the lot and seller constant. With expected thread proceeds of 38 coins for an hour's work, the buyer's maximum falls to 18. Check the failed haggle, unchanged inventories and purses, other-seller eligibility and retry after sleep. Also check buying the last known stock and two buyers pursuing the same lot.
5. Run the six-household chain over several harvest and replacement cycles. Follow partner choice, partial lots, pricing, production ratios, food reserves and foraging through individual observations and ledger outcomes. Total coins should stay at 60,000.

## Scope of the first test

The buying, retry and partial-lot pricing rules are settled for the first test. The initial farming rotation is a way to exercise all crops before the economic planner is present.

Deferred topics include seeds, carrying and storage limits, personality-dependent bargaining, interrupting the seller's work, and further ledger visualisations.

## Implementation checkpoints

1. Establish crop, goods, crafting and pricing rules with regression examples for recipe conservation, maintenance, stock targets and valuation.
2. Add household trade, observed seller memories, haggling, settlement and ledger records. Verify partial lots, competing buyers and failed negotiations.
3. Connect the six-household world, needs, jobs and buying decisions to the existing elapsed-time simulation. Show field and trade results through the town interface and desktop. Verify integrated paths and existing saves, then exercise the six-household run.

Review and commit each checkpoint. Dependencies cross the six design segments, so the checkpoints group components that can be verified together.
