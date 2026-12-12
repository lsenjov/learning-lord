# Learning Lord art guide

Draw the town as a **coloured medieval survey**, with **carved wooden playing pieces** standing on the paper. Use the same ink, paper and restrained colour in the town's written records.

When adding colour to an existing drawing, keep its silhouette, proportions and level of detail. Lay a wash inside the existing lines. Leave the open parchment between landmarks clear.

## The two map views

### Estate survey

![Estate survey showing roofs, household shields, profession counters and fields on parchment](art/estate.png)

- Keep a straight overhead view. Fit terracotta roofs to the actual room footprints. Adjoining roofs meet at the shared wall. Place one shield below the main roof.
- Draw fields as ruled sections with a flat crop wash. Group a few tree crowns over a pale olive wash for woodland. Give working and dry wells visibly different openings.
- Use fine registration crosses and a small compass rose. Reserve italic serif labels for landmarks. Leave citizen names and activities to hover and inspection.
- Show citizens as round patterned counters with a profession symbol. Keep them visible throughout the estate view. A future regional map could omit citizens and emphasise towns and other points of interest. That third view is still a proposal.

### Local plan

![The weavers' home with hatched walls, a door swing, a loom and two matching wooden pieces](art/weavers.png)

- Draw the walls, door openings and furniture from the simulation. Use the same plan in the household record. Keep positions and access routes readable. Never imply roads, boundaries, rooms or passages that the simulation does not contain.
- Give cut walls the strongest outline, an ochre fill, regular diagonal hatching and a fine inset line. Show the door leaf and its swing with a thin arc. Let board seams, grain, measurement ticks and construction arcs recede behind the furniture.
- Draw furniture from above. Choose details that identify the object at a glance, such as the loom's stretched threads or the chest's iron straps. Keep cast shadows off the plan.
- Stand each citizen upright on a round wooden base with a small contact shadow. Use a rounded head, simple face, visible wood grain and one recognisable trade prop. This is where the scene gains depth.

## Household and profession

**The pattern identifies the household. The tool identifies the profession.** Two weavers in one household can look alike. Hover and selection distinguish individuals.

| Surface | What to show |
| --- | --- |
| Roof shield and household records | Two flat colours divided by a geometric pattern. No emblems, initials or tools. |
| Local figure | The same division on the clothing, with the carving's shading intact. Keep the face, base and equipment in their material colours. |
| Estate counter | The same pattern under a pale profession pictogram with a dark outline. Leave enough pattern visible around the symbol. |
| Selection | Outline the household's pieces and home in russet. Give the selected citizen a heavier line. Preserve the identifying colours. |

Use [the shared heraldry renderer](../bases/desktop/src/learning_lord/desktop/heraldry.clj) for every surface. It pairs six dark colours with four light colours and eight divisions. The divisions are vertical, horizontal, either diagonal, quarters, vertical or horizontal stripes, and chevron. The 192 combinations repeat after that point. Assignment follows household input order. Compute the designs before sorting the register and append new households after existing ones.

For a new profession, design the counter symbol alongside the figure. A tailor holds scissors and has a scissors symbol. Check that the symbol reads across both colours on the counter, even when it crosses a stripe.

## Colour and type

Use these values to match the current renderer. Keep the architectural drawing quieter than the pieces. Use a solid paper colour behind text and numbers.

| Use | Colours |
| --- | --- |
| Map | Parchment grain from `#F6E9C7` to `#FFF2D0`, ink `#432913`, wall wash `#EEAD64` |
| Fields | Bare soil `#E7C58B`, potatoes `#DDA961`, onions `#B8BF73`, flax `#9BAFAC` |
| Records | Paper `#FBF0D2`, ink `#422B19`, rules `#CBAE81`, russet `#883F28`, selected gold `#D6AE6C` |
| Market | Price range `#305C65`, weighted average `#973920`, volume `#657B48` |

Use the [shared serif theme](../bases/desktop/src/learning_lord/desktop/theme.clj). Body text and controls use 16 pt, household section headings use 19 pt bold, and page titles use 25 pt. Keep numbers upright and columns aligned. Use warm paper, fine rules and dark headers to suggest a register. Avoid ornate lettering, heavy distressing and decorative text.

- [Household record](art/household.png) pairs the shield with the name and reuses the home plan at a smaller scale.
- [Trade ledger](art/ledger-sample.png) uses russet for failed attempts and states the reason in words. Completed trades are the default. This sample has **Show failed haggles** enabled.
- [Market](art/market-sample.png) uses range marks, dots and bars so colour is never the only distinction. Leave gaps on days without sales, even in the smallest price trend.

The ledger and market images use sample transactions.

## Preparing artwork for Java2D

The following sizes and crop rules describe the current implementation. Keep source PNGs transparent, with clean edges and no paper, labels, selection outlines or baked-in household colours. Centre each object within its tile and keep its padding consistent with its neighbours.

| Source artwork | Current layout, read left to right |
| --- | --- |
| [Furniture](../bases/desktop/src/learning_lord/art/furniture.png) | 3 by 2 tiles, each 512 px square. Top row has bed, loom, chest. Bottom row has table and two opposing chair views. |
| [Places](../bases/desktop/src/learning_lord/art/places.png) | 3 by 2 tiles, each 512 px square. Top row has tree, working well, dry well. Bottom row has rocks, sawbench, roof. |
| [Figures](../bases/desktop/src/learning_lord/art/figures.png) | 2 by 2 tiles, each 627 px square. Farmer and tailor above carpenter and woodcutter. Use magenta for the fabric that takes household colours. |
| [Weaver](../bases/desktop/src/learning_lord/art/weaver.png) | One 1254 px square study. Its red and teal cloth has a separate tint rule. Use the figure sheet as the template for new professions. |

[Cartography](../bases/desktop/src/learning_lord/desktop/cartography.clj) draws the architectural geometry and places the sprites. The roof uses a fixed crop within its tile. If its padding changes, check the crop against two adjoining rooms. Keep changes to the sheet layout and its tile lookup together.

[Pieces](../bases/desktop/src/learning_lord/desktop/pieces.clj) scales each figure to 192 px square before tinting. It samples fabric only within columns 35 through 158 and rows 62 through 162, counting from zero. Keep the garment inside that area. Check for stray magenta at the seams and accidental tint on hands, hair or tools.

## Reviewing a change

[Run the desktop app](../README.md#run-the-desktop-app) and compare the result with the references above at actual display size.

1. Zoom across the switch at 10 pixels per metre. Check that the same building and household remain recognisable. Inspect the finer survey marks from 24 pixels per metre.
2. Check a 22 px roof shield, a 32 px counter and a local piece at its 42 px minimum. Compare two households in the same profession and two professions sharing one pattern.
3. Check a crowded location and a viewport edge. Each visible piece should remain selectable. Verify that the [map's hit areas](../bases/desktop/src/learning_lord/desktop/atlas.clj) still match the artwork.
4. Open a household beside the map. Check the shield, small floor plan, selection and text at the narrower width. For palette or pattern changes, compare at least 50 households together.
