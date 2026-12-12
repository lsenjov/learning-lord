# The coloured surveyor's map

Verify, independently review and commit each unit. Stop after unit 1 for visual review.

1. Render a local Java2D prototype using the current town, reusable furniture illustrations and carved wooden pieces. Use warm parchment, precise hatched walls, flat colour washes and fine survey marks. Keep the prototype separate from the running game.
2. Generalise household ownership and rooms. Use all buildings for movement, visibility and site clearance, and each household's own rooms for storage, work, meals, sleep and expansion. Verify that neighbouring homes remain independent.
3. Give every starting household a compact, furnished home. Start near 8 by 6 metres and allow space for access. Downsize Alice and Hugh's home while keeping their single bed. Supply a bed and chair per resident otherwise, a table and food chest per household, and the workstations required by each profession. Check reachability, restocking, commissioning and economic activity over time.
4. Add cursor-centred zoom, drag to pan and a shared map projection for rendering and selection.
5. Draw architectural plans locally and an estate survey at distance, with roofs, household shields, fields, woodland and landmarks. Use simulated geometry for buildings and fields. Omit invented roads and property boundaries.
6. Give each household a stable two-colour geometric pattern without emblems. Apply it to the carved figurines' clothes and to shields. Show profession through clothing and equipment locally, and an icon on a heraldic counter at settlement scale. Handle overlapping citizens, motion, selection and household highlighting. Check legibility at 50+ households. Hide citizens only in a future regional view.
7. Integrate the map, themed records and playback in one Swing window. Add pause, retain the existing speeds and export, and check responsiveness at fast-forward.
8. Theme the snapshot trade ledger. Default to completed goods trades, allow all failed attempts to be shown with their reasons and retain negotiation details.
9. Replace Citizens with a household register linking to individual records. Separate shared funds, orders, stock and property from personal needs, activities and carried goods. Link from the map and use the household patterns.
10. Give Market a goods overview and commodity details over 7, 30 and 90 days. Show weighted unit prices, ranges, units sold, failure reasons and recent transactions. Leave gaps on days without sales.

## Reproducing the prototype

Run this at the project nREPL to write both views to the JVM's working directory. The compact 12 by 8 metre study rearranges the starting furniture and residents for visual review only. The current view uses the simulation's positions. Both enlarge small symbols for legibility.

```clojure
(require '[learning-lord.survey :as survey])
(doseq [[file compact?] [["current.png" false] ["compact.png" true]]]
  (javax.imageio.ImageIO/write (survey/render compact?) "png" (java.io.File. file)))
```
