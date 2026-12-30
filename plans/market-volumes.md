# Market volumes

One implementation step covers the town data and its Market page display.
Keep the new measurements for inspection only.

1. Add live household surplus and unfulfilled order totals, retain 90 midnight
   snapshots and expose them alongside daily sales. Draw available units above
   zero and sold then unfulfilled units below, using one scale. Add current
   quantities to the overview for every period. Verify the order lifecycle,
   shared inventory, midnight rollover, missing history, chart and live refresh.
   Run tests and independent review before committing.
