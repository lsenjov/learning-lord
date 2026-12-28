# Self-sourced restock estimates

## One implementation step

Extend the seller's existing restock estimate to include work they can do
themselves to supply missing inputs for their intended batch. Use available
stock first, count whole batches and reuse the production timing rules for
skills and equipment. Omit travel. Leave the date unknown when the work is
infeasible or depends on an unconfirmed purchase. Preserve existing forecasts,
the daily inquiry limit, conversations, production decisions and commissions.

Test the seller's estimate and the buyer's next inquiry, including Agnes
cutting a log before sawing planks. Cover other professions, multiple steps,
partial stock and infeasible work. Compare matched town runs for commission
turnaround, carpenter idle time, purchases and unsuccessful inquiries.
Reload the development JVM, run the regression tests and workspace check,
get independent review and commit.

## Matched runs

Compared against `186e816` in standalone JVMs with seed 0 and one-second
steps. Alice commissioned a bed at the start of the eight-person town.
Thomas knew Agnes and started beside her. She had one plank and no logs.
The sale left her out of stock. The new estimate predicted another batch
in 30 minutes. The daily inquiry limit still applied.

With normal conversations, both versions delivered the bed in 26h 15m,
rounded up to the next minute. Over four days each recorded 55.16 idle hours
for Thomas, five town purchases and 18 out-of-stock replies.

For a second pair of runs, the temporary harness withheld plank restock
news from conversations. After 48 hours the original town still had an open
order, one purchase and 27.32 idle hours for Thomas. With estimates he made
the second purchase and delivered the bed in 26h 15m, with 24.40 idle hours.
Both towns recorded 14 out-of-stock replies. These are ledger counts, so
they exclude walks that never reached a supplier. The controlled run isolates
the effect of missing news and does not predict its frequency in normal play.
