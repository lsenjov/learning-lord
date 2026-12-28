# Quantity-aware supply enquiries

## One implementation step

Use existing open supplier and availability questions to ask a known producer
outside the household for the current shortfall. Record demand when the buyer
finishes asking. When the seller finishes replying, disclose enough, an exact
partial quantity, or none with an estimate if available. Keep both memories
personal, preserve completed turns on interruption, and leave the trade ledger,
daily purchase allowance, pricing and reservations alone.

Reuse the stockout trial rule. Repeated or revised quantities from one buyer
for the same good update the need without stacking trials across conversations
and purchase attempts. Keep partial sales, production targets and supplier
ranking unchanged.

Verify turn timing, knowledge, shortfalls, trial consumption, eligibility,
partial purchases and restock estimates. Compare matched towns for production,
purchases, stockouts and outstanding needs. Reload the development JVM, run
regression tests, obtain independent review, address findings and commit.

## Decisions and checks

An undated refusal uses the existing seven-day report lifetime. It cannot
shorten an earlier direct refusal. A positive reply clears the stock wait,
and an estimate allows a retry at the stated time. None of these turns
changes the daily trade limit. In an early replay, clearing the wait on
an undated refusal sent buyers back to empty sellers.

The seller records the need and whether they have anything to sell at the
end of the question. The reply checks stock again at the end of its own
turn. The buyer remembers the smaller of the requested and available
quantities. Equality means at least that much is available.

A manual round trip through EDN and DataScript between turns preserved
the transcript and both learning summaries for zero, five, twelve and
twenty planks against a request for twelve. In a separate purchase check
Agnes disclosed five planks and Thomas bought two immediately, the most
his empty pack could hold. His remaining requirement was ten.

The first review found that an exclusion applied to all producers and
that clothing enquiries assumed a single finished garment. The revised
rules exclude only the named seller and count the remaining ingredients
when asking about materials for clothing.

A reply uses the quantity available for a direct offer from the selected
store or pack, before buyer capacity and price limits. A seller can own
more across several stores. The partial reply says what they can offer
without claiming this is their whole inventory.

## Matched seven-day comparison

Two standalone runs started with the default eight citizens, seed 0, and
advanced in one-second steps. The baseline was `edee002`. Production hours
include the final partial day. For each closing save, recheck active supplier
and availability questions with the same shortfall calculation and count
each buyer and good with a positive shortfall once. Different foods can
cover the same calorie gap, so this measure can count alternatives.

| Measure | Baseline | With enquiries |
| --- | ---: | ---: |
| Production hours | 114.42 | 110.60 |
| Completed purchases | 18 | 20 |
| Out-of-stock replies during trade | 58 | 48 |
| Unavailable at settlement | 0 | 4 |
| Lost contact | 0 | 1 |
| Price rejections | 3 | 0 |
| Buyer and good pairs still short | 10 | 11 |

All 69 direct conversational enquiries received a reply. Sellers could
offer the full amount five times and a partial amount six times. Of the
58 replies with no stock, 23 included an estimate. These are separate
from the trade outcomes in the table. The comparison is one deterministic
town. It does not establish a reduction in unmet demand.

The town and desktop suites passed. The Polylith workspace check reported
the same pre-existing dependency from desktop cartography to town industry
on the baseline and the revised checkout.
