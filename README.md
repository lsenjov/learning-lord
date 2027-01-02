# Learning Lord

Learning Lord is a Clojure desktop game prototype. The Swing town starts at 06:00 with two farmers, two weavers, two tailors, a carpenter and a woodcutter. Citizens act on their own observations, tend fields, make clothing and trade for coins. Open **Trade ledger** for a snapshot of completed goods purchases. Tick **Show failed haggles** to include unsuccessful attempts. Select a row to read its offers and replies.

Drag to pan and use the mouse wheel to zoom from the estate survey into floor plans. Each household has a two-colour pattern shared by its shield and residents. Hover over a citizen to see their activity. Select a piece to inspect that citizen or a home to inspect the household.

Select **Land** and drag a rectangle to grant land to an existing household or settle a new one. Choose the profession and number of members. Each new household arrives with 3,000 coins, a furnished home and supplies. Each new farmer needs space for 12 starter fields. Households can travel freely and build within their grants.

Open **Taxes** to see all rules and how many households each covers. Search by name or profession and select a household to see its rates and where they come from. Choose **+ New tax** to create a rule or select a row to edit or remove it. For each tax, household rules take priority over profession rules, then town rules. Set a rate of 0% to grant an exemption. Removing an override restores the inherited rule shown in the preview.

Socage sends a share of all or selected harvests, gathered goods and crafted goods to the warehouse. Wealth tax takes a share of available household coins every 14 calendar days. Revenue tax comes out of sales and commissions at the rate in force when they finish. Changing the rate leaves existing quotes in place. Fractional amounts accumulate per household until a whole unit is due. Open **Treasury** to inspect collections or give coins and goods to a household.

In **Estate**, select a project and site. The lord estimates materials and labour from remembered prices and standard rates. The spending limit defaults to 15% above that estimate. You can change it before submitting the request. Only the lord can arrange estate construction, using the Hiring duty. Open **Estate** again to check progress or cancel.

In **Estate**, choose **Designate warehouse** to assign one finished room that is empty or contains only empty, unreserved chests and wardrobes. Each chest holds 100 kg and each wardrobe holds 150 kg. Only goods in those stores are available for grants. **Treasury** lists excess levies by payer until space opens. Sheep remain pending because neither container can hold livestock. Household supplies stay separate.

Use **Estate staff** to request a hire and set priorities for hiring and refilling the estate jug. The lord starts with both duties. Recruiters read requests at the estate and need a sighting or a remembered location to approach a candidate. They negotiate one shift for the next day from 8 am to noon. The estate pays the agreed wage to the worker’s household when they agree. Workers read duty changes at the estate. Personal needs and prior commitments take precedence.

A wagon beside Market Square marks a visiting caravan. It visits every third morning from day 1 and trades all market goods except livestock. It buys at half reference value rounded down and sells at one and a half times reference value rounded up, calculated for the whole lot before tariffs. Its stock, funds and carrying capacity are unlimited. Representatives give local buyers the first opportunity before offering surplus. Shoppers compare remembered quotes including import duty and favour local sellers on ties. Read live and past enquiries and negotiations in the citizen’s **Conversations** tab.

Use **Caravan trade** to allow or block citizen imports and exports for each good. Both start open. A ban immediately ends affected negotiations at the square. Local and estate trade are exempt.

Set separate import and export tariffs for the domain in **Taxes**. Both start at zero. Each caravan negotiation keeps the rate in force at its opening quote. Residents pay import duty on top of the caravan price. When exporting, they keep the caravan price less export duty and revenue tax, both calculated on the full sale price. Each household carries fractional duties forward separately for imports and exports. The **Trade ledger** shows the breakdown and **Treasury** shows cumulative receipts.

In local trades, buyers pay the negotiated gross price. Sellers account for revenue tax in their minimum prices. After a failed haggle, buyers and sellers adjust their expectations toward the other party's final offer while they sleep. Each citizen also combines well visits and field inspections into daily summaries by location. They remember the latest condition, how often a well had water and which crops they saw. The last seven days stay separate. Older days merge into 30-day months and months merge into years once twelve months have passed. Foraging observations remain individual records.

Each participant remembers a trade or failed inquiry from their own perspective. Their memories share the ledger entry's ID. They remember the quantities requested, offered, negotiated and purchased when known. They also keep the first and last asking prices and the last bid. Personal price limits stay private. Buyers also remember their purpose and the time spent travelling, negotiating and collecting purchases. The trade ledger keeps the full negotiation.

Nighttime learning normally runs in the background. If all workers are busy and the queue fills, the simulation thread runs the next job. The simulation applies completed results during the night and waits for any unfinished work when the citizen wakes or you dump the town. A learning failure pauses playback and writes the error and stack trace to `logs/learning-errors.log`.

Residents get a first name and a shared household surname from the [Suffolk poll tax lists](components/town/resources/names/README.md). The two starting weavers who live together share a home, a purse, a food chest and one bed. Residents shop for their household and pack one 600 kcal meal at home. They bring extra food back on their next visit, when they need room for work or when the household is short of meals. Away from home, they return for food only if they are still hungry after eating what they carry. When their wake times are within an hour and they have food for two, they meet for a 15-minute breakfast. They prefer seats at the same table and can eat standing. Missing a table or a chair on two of three mornings prompts a furniture request. At bedtime, the first resident to reach the free bed can use it. The other can sleep on the floor. After a recurring shortage, the household can commission a carpenter to build another bed. The carpenter buys planks from a woodcutter, who cuts logs in the forest and saws them at a bench. Open **Households** to see each household's members, purse, property, stock and orders. Select a member to see personal needs, sleep and carried goods.

At breakfast, residents can agree on errands and tell each other what they plan to make in the workshop and which ingredients they need. Each listener remembers a plan for the day once the speaker finishes. If the speaker changes their mind, listeners keep the earlier plan until they hear an update or the day ends. Housemates can run the same errand or both go to market.

Residents can check the shared purse and stores at home. Away from home, they rely on what they last saw and account for their own transactions. A purchase can fall through if somebody else has already spent the money or taken the goods. If payment fails for lack of funds, the buyer checks the balance.

Each loom and sawbench serves one worker at a time. When a household loses more than 20% of its working time to a shortage of fields or equipment over seven days, it can add four fields for the farmer who lost the most time or commission another workstation. If fewer than four fields fit, the household keeps its shortage history and checks again the next day. Households prefer separate rooms for sleeping, work, storage and shared meals.

Residents carry up to 25 kg. Chests hold 100 kg of shared goods and wardrobes hold 150 kg. Buyers collect paid goods from the seller's storage or receive carried stock directly. Builders can deliver materials in several trips. Public objects are available to everyone, and private objects belong to one household. Repeated shortages of storage, water or workstations can prompt a paid order. Households set aside money for food before ordering.

A household member or the lord looks for a carpenter in person. They can visit a known workshop, follow a remembered location or ask someone nearby for a lead. A missed visit or unsuccessful negotiation leaves the request open. Only an agreement reserves coins.

The carpenter estimates the materials and adds an hourly rate for the planned hours. Carpenters value their planks at cost and estimate missing ones from their last purchase, then the latest supplier quote they heard, then the baseline price. Their rate starts at 40 coins per hour. At midnight they adjust it by up to 10% based on how much of their available time they spent sourcing materials and building over the last seven days. It can fall to 20 coins per hour.

A household can counter once, starting from the baseline project value and adding 5% of baseline labour for each shortage day beyond the first two. The carpenter requires estimated materials plus at least 20 coins per hour. The household reserves the agreed amount. The carpenter uses their own money to buy missing planks, so price rises reduce their earnings. They get paid when the job is complete. Cancellation returns the reserved coins to the household.

Furniture sits on a half-meter grid with a meter of walking clearance. If an indoor object will not fit, the carpenter can add an adjoining room or build a separate building nearby. Residents use doors to move between rooms and outdoors. The household still needs the original object after the extra space is ready.

Open **Market** to compare goods over 7, 30 or 90 completed days plus today. The overview shows sales for the selected period alongside current available stock and unfulfilled orders. Select a good to see daily prices and quantities, failed attempts by reason and the five most recent sales in that period. Available stock appears above zero. Below zero, each day’s sales are stacked with the units still owed on active orders. Goods set aside for collection count as sold. Stock and unfulfilled orders are measured at midnight for completed days and live for today. Empty price slots mean no sales.

Select **Production chain** to trace a good back to its ingredients. Arrows point to inputs, and OR marks alternative ways to produce a good. Each traded good shows live available stock in green and unfulfilled orders in red, regardless of the history period.

**Dump town** overwrites `town-dump.edn` at the repository root with the current database, including citizen memories and the trade ledger.

Use **Pause**, **1×**, **5×** or **10×** above the map to control playback. FF advances a second at a time. FFF batches one-second steps for about 10 milliseconds. Both run on a separate simulation thread.

If a citizen goes through 100 consecutive iterations without simulation time advancing, playback pauses at the last committed town state. The simulation records the citizen, time and recent actions in `logs/simulation-errors.log`.

## Run the desktop app

Use the Clojure CLI with JDK 17 or newer and a graphical desktop.

```sh
cd projects/learning-lord
clojure -M:run
```

## Artwork

See the [art style guide](docs/art-style.md) for visual references, household heraldry, sprite layouts and review checks.

## Development REPL

From the repository root, run `clojure -M:dev` or `bin/dev.sh`. This opens the Swing window and starts a terminal REPL and an nREPL server with CIDER middleware in the same JVM. In Emacs, run `M-x cider-connect-clj` and connect to `127.0.0.1:7000`. Closing the window or sending Ctrl+D leaves nREPL running. Press Ctrl+C in the terminal to stop the development session.

Inspect the initial town from either REPL.

```clojure
(require '[learning-lord.town.interface :as town])
(town/initial-town)
```

After editing code, run `(clj-reload.core/reload)` in either REPL or use this command from the repository root.

```sh
bin/repl '(clj-reload.core/reload)'
```

The command checks `components/town/src`, `bases/desktop/src` and `development/src`. It reloads changed namespaces already in use and their dependents in dependency order.

Reloading in place preserves the Vars used by the running simulation. This applies to namespaces present on disk at startup. Restart the development session after adding a namespace to give it the same protection. Deleted definitions can linger, and existing Swing callbacks can retain old functions.

Run the Polylith workspace check from the repository root with `clojure -M:poly check`.

## Formatting

The pre-commit hook uses `~/bin/zprint` to format staged `.clj` and `.cljc` files. Enable it once per clone with `git config --local core.hooksPath .githooks`.
