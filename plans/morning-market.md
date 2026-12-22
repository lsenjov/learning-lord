# PER-47 - Morning market

## One implementation step

Add a public square to new household towns. Discover the daily 08:00 to
10:00 market by sight. Choose one representative per household when free,
even without a sale or purchase in mind. Allow shopping and conversation
during the same visit. Keep urgent needs and promises ahead of attendance.

Use the approved household storage rule. Check both parties, reserves,
commitments, money and capacity at settlement, deliver to the buyer's pack
and cancel unfinished negotiations at closing. Keep ordinary trade intact.

Exercise visits, competing buyers, interrupted deals, costs and taxes.
Compare several days of matched towns with and without the square. Check
social contact, travel, failed inquiries, sales, seller time and output.
Run the suites, check formatting and the workspace, and review before commit.

## Three mornings in the expanded town

I ran fresh default towns from 06:00 to 06:00 three days later, in
one-second steps, with no interventions. The baseline was `56c7364`.
I counted conversations with a completed turn and unique participant
groups, sampled actions and movement once per second, and counted output
at the point where production incurs tax. The distance estimate includes
pickup and buyer trips. Representative time includes travel, waiting and
negotiation. A representative buying during the visit still counts as away.

| Measure | Baseline | Morning market |
| --- | ---: | ---: |
| Groups who spoke | 8 | 28 |
| Conversations | 127 | 207 |
| Conversations at square | 0 | 102 |
| Shopping distance, km | 11.87 | 12.75 |
| Out-of-stock inquiries | 42 | 42 |
| Lost contacts | 4 | 5 |
| Sales, all locations | 1 | 1 |
| Representative hours | 0 | 36.36 |
| Logs / planks / firewood | 3 / 4 / 10 | 3 / 4 / 10 |
| Roots and berries, grams each | 34,800 | 31,200 |

All seven households attended on each morning. Alice and Hugh took turns
representing their household. The only sale happened outside the market.
Residents talked more, walked farther to shop and gathered less food.
This run gives little evidence about trade in a town with established stock.
The last change split simulation steps at pending market turns. This run
had no market deals. The closing boundary is covered by a separate test.

The stocked test starts Edith, Alice and Joan at the square and initiates
two purchases. Edith buys cloth from Alice. Alice buys flax from Joan and
can talk at the square during the same visit. These orders verify that
trading works independently of how often the starting town wants to trade.

A free resident may leave up to five minutes early and reassesses purchases
every five minutes while attending. Active promises take priority. Among
available members, lower earnings forgone wins, then citizen ID. Other
shoppers can try the square once each morning and return to direct sourcing.
The square remains a public landmark after closing. Ordinary transactions
still follow the existing handover and pickup rules.
