# Learning Lord

Learning Lord is a Clojure desktop game prototype. The Swing town starts at 06:00 with two farmers, two weavers, two tailors, a carpenter and a woodcutter. Citizens act on their own observations, tend fields, make clothing and trade for coins. Open **Trade ledger** for a snapshot of completed goods purchases. Tick **Show failed haggles** to include unsuccessful attempts. Select a row to read its offers and replies.

Drag to pan and use the mouse wheel to zoom from the estate survey into floor plans. Each household has a two-colour pattern shared by its shield and residents. Hover over a citizen to see their activity. Select a piece to inspect that citizen or a home to inspect the household.

Alice and Hugh share a home, a purse, a food chest and one bed. They shop for the household and carry food away from home. When their wake times are within an hour and they have food for two, they meet for a 15-minute breakfast. They prefer seats at the same table and can eat standing. Missing a table or a chair on two of three mornings prompts a furniture request. At bedtime, the first resident to reach the free bed can use it. The other can sleep on the floor. After a recurring shortage, the household can commission Thomas to build another bed. Thomas buys planks from Agnes, who cuts logs in the forest and saws them at her bench. Open **Households** to see each household's members, purse, property, stock and orders. Select a member to see personal needs, sleep and carried goods.

Weavers need a reachable loom to turn thread into cloth. Chests and wardrobes hold shared food. Public objects are available to everyone, and private objects belong to one household. Repeated shortages of storage, water or workstations can prompt a paid order. Households set aside money for food before ordering.

Thomas estimates the materials and adds his hourly rate for the planned hours. He values his planks at cost and estimates missing ones from his last purchase, then the latest supplier quote he heard, then the baseline price. His rate starts at 40 coins per hour. At midnight he adjusts it by up to 10% based on how much of his available time he spent sourcing materials and building over the last seven days. It can fall to 20 coins per hour.

A household can counter once, starting from the baseline project value and adding 5% of baseline labour for each shortage day beyond the first two. Thomas requires estimated materials plus at least 20 coins per hour. The household reserves the agreed amount. Thomas uses his own money to buy missing planks, so price rises reduce his earnings. He gets paid when the job is complete. Cancellation returns the reserved coins to the household.

Furniture sits on a half-meter grid with a meter of walking clearance. If an indoor object will not fit, Thomas can add an adjoining room or build a separate building nearby. Residents use doors to move between rooms and outdoors. The household still needs the original object after the extra space is ready.

Open **Market** to compare goods over 7, 30 or 90 completed days plus today. Select a good to see daily price ranges, weighted unit prices, units sold, failed attempts by reason and its five most recent sales in that period. Empty price slots mean no sales. **Dump town** overwrites `town-dump.edn` at the repository root with the current database, including citizen memories and the trade ledger.

Use **Pause**, **1×**, **5×** or **10×** above the map to control playback. FF advances a second at a time. FFF batches one-second steps for about 10 milliseconds. Both run on a separate simulation thread.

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

Run the Polylith workspace check from the repository root with `clojure -M:poly check`.

## Formatting

The pre-commit hook uses `~/bin/zprint` to format staged `.clj` and `.cljc` files. Enable it once per clone with `git config --local core.hooksPath .githooks`.
