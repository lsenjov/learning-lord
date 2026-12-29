# Requirements for clothing and food

1. Evaluate clothing requirements across known garment types. Use the same
   shortfall for procurement and rechecks, household errands and enquiries.
   Retain actual goods for use, delivery, pricing and recipes. A remembered
   promise assigns responsibility. A personal order covers procurement until
   its owner learns otherwise. Keep existing deadlines and one replacement
   at a time. Test the paused town on an immutable copy.
2. Apply the calculation to household reserves in kcal. Use known food and
   paid collections, preserve the restocking thresholds and distinguish food
   for eating from food earmarked for a recipe. Keep hunger, farm forecasts
   and physical delivery separate. Test mixed stock and partial purchases.
3. Evaluate the shared calculation against both cases. Remove redundant
   reasoning where the rules match. Verify the town and desktop suites,
   workspace and development JVM. Record the outcome here.

Each step includes focused checks, independent review, fixes and a commit.
Keep the existing sources of knowledge. Learning new uses is deferred.

## Evaluation

Keep the shared calculation small. A clothing requirement counts garments,
a food reserve counts kcal across foods and a recipe counts the specified
good. A single rule now measures both the gap when choosing an errand and
the amount delivered for a clothing promise. This removes the old convention
that asking for a plain garment always meant any garment.

The change adds code overall. Most of the work is keeping purchases, enquiries
and plans consistent when circumstances change. A remembered order can prevent
a second purchase while the promised delivery is still outstanding. A person
can also need to eat while a housemate is responsible for restocking. Keep
those decisions with the caller, which knows the purpose and what the citizen
has seen. Leave pricing, recipes and the choice of supplier specific to the
actual good.

## Verification

After reloading the development JVM, a copy of the paused town advanced
one game hour in one-second steps. Alice cancelled the redundant enquiry
with Robert at 692321995 ms and retained her order with Edith. The live
town stayed unchanged.

All 771 town and desktop tests passed with 4014 assertions. The workspace
check still reports error 101 for the direct dependency from desktop
cartography to town industry, also present at the starting commit 509e9ed.
