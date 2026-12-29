# Advance purchase agreements

Each step includes focused tests, an independent review, fixes and a commit.
Keep negotiation disabled until settlement and production work.

1. Record agreements between citizens, reserve household funds, settle and
   tax cumulative partial payments and expire unfilled balances. Keep actual
   fulfilment separate from buyer knowledge.
2. Plan outstanding production and ingredients, allocate net output in
   acceptance order to physical storage, protect paid goods and support
   partial collection. Respect essential needs, deadlines and storage limits.
3. Negotiate producible non-food shortfalls at trade and in conversation.
   Use personal estimates, including inputs, prior obligations and travel
   for sourcing where known. Limit deadlines to one through seven days with
   50% contingency. Have buyers act on agreements, visits and reports,
   including expiry checks and unreachable collection points.
4. Show agreements in citizen and household inspection. Verify the full
   lifecycle and compare matched towns over multiple harvest cycles. Check
   the development JVM, town and desktop tests and workspace.

No early cancellation, extensions, financing, automatic downstream
cancellation, penalties or speculative target changes. Buyer and seller
memories are personal. A deadline ends the obligation independently of
when the buyer learns the outcome.

Include live sheep. Allocated animals remain in the pen and count toward
pasture capacity and wool production until the buyer leads them home.
The shepherd keeps the wool. Only unallocated surplus can be sold.

## Matched run

The default household town used seed 0 and one-second simulation steps for
12 days, spanning four 72-hour crop growth periods. The control used
`7e13d70`. The comparison used the simulation in `76e6fdc`. Desktop
inspection has no effect on the simulation.

| Measure | Control | Advance purchases |
| --- | ---: | ---: |
| Production hours | 258.1 | 262.1 |
| Idle hours | 794.8 | 787.7 |
| Gross sales in coins | 6,216 | 5,524 |
| Immediate sales | 37 | 27 |
| Stockout encounters | 58 | 73 |
| Outstanding supply questions | 5 | 8 |

Hours and sales come from household reports including the last partial
civil day. Gross sales include payments for advance deliveries. Immediate
sales and stockouts count ordinary trade ledger outcomes. Supply questions
count distinct citizen and good pairs with active supplier or availability
questions at the end of the run.

Of 19 agreements, 14 were filled, three expired and two remained active.
Hugh delivered eight of Robert's nine cloth before expiry. Robert collected
all eight, Hugh received 496 coins and the remaining 62 coins were refunded.
The other two expired orders had no deliveries.

At the final snapshot, all paid goods on 13 orders had been collected.
Alice still owned 600 flax at Will's chest and Robert owned nine thread
at Hugh's household chest. Both orders were fully paid and past their
deadlines. Neither buyer had yet checked the outcome.

Sellers received 2,708 gross coins from advance deliveries. Another 824
coins remained reserved for active orders. All 13 daily snapshots of the
comparison town accounted for 80,000 coins across household purses,
treasury, construction and advance purchases.

This seed saw slightly more production time, more stockout encounters and
lower gross sales. One matched run cannot establish a general effect on
supply. The starting town has no shepherd, so focused tests cover live
sheep and wool in the expanded town.
