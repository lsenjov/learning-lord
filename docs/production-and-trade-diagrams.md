# Production and trade diagrams

Edit the Mermaid blocks in this file and preview the Markdown to check the rendered diagrams. The production plan links to each diagram by its heading.

## Citizen decisions

Read this from the end of a work block. Each branch answers what the citizen tries next, using their own needs, stock and memories. The personal-needs box groups several checks. The crop maintenance diagram expands the farmer's work choice.

When an action moves ahead of another, move its decision branch. When an action can fail, show where the citizen goes next. Check `advance-citizen` and `decision` for when replanning happens, then `craft-or-shop` for how missing materials affect that choice. [Simulation](../components/town/src/learning_lord/town/simulation.clj) · [Economic decisions](../components/town/src/learning_lord/town/economy.clj)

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

## Crop maintenance priority

Read this from the top whenever a farmer is free to choose work. The branches compare jobs across all remembered sections. A ripe food crop can take priority when the farmer needs provisions.

When maintenance rules change, check `project` for when growth stalls, `candidates` for which jobs are eligible, and `choose` for which job wins. Trace a case where one section is ripe and another is about to run dry. Include travel and work time when deciding whether the harvest can wait. [Farming rules](../components/town/src/learning_lord/town/farming.clj) · [Farmer's provisioning decision](../components/town/src/learning_lord/town/simulation.clj)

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

## Finished goods and labour

Start with one field section and follow one of its three possible harvests. The flax branch accounts for every unit needed for one garment. The hours on its arrows cover all batches needed at that stage. The 72 hours of watered growth are elapsed crop time and can overlap the farmer's other work.

When a yield, recipe or duration changes, work back from one garment to find the required batches. Count thread woven into cloth and thread used directly for sewing. Check that both uses add up to the spinning output, then update the arrows and the labour total in the plan. For food crops, multiply harvested grams by kcal per gram. [Recipes](../components/town/src/learning_lord/town/production.clj) · [Field yields and timings](../components/town/src/learning_lord/town/farming.clj) · [Food values](../components/town/src/learning_lord/town/food.clj) · [Labour total](../plans/production-and-trade-wip.md#finished-goods-and-labour)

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
