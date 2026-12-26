# Retain walking routes

One implementation and review step covers both users of the same movement
logic. Keep the remaining waypoints on the citizen. Reuse them only at the
expected position, for the same destination and the same geometry revision.
Consume reached waypoints and clear the route on arrival, including when a
buyer stops within talking distance. Keep the original route even when a
shortcut opens up partway around furniture. This gives the same arrival
time as following that route in one step.

Keep breakfast routes, planning queries, pathfinding, visibility, walking
speed, trade timing and fast-forward scheduling unchanged.

Verify reuse, interruptions, changed targets and geometry, partial steps,
arrival and moving sellers. Run the town tests and replay the same two
minutes from a running town snapshot before and after the change. Count
movement calls, route requests and calculations separately from timing.

## Replay results

Replayed 120 one-second advances from the eight-resident town at 307528632 ms.
The final citizen positions and activities matched. Of 491 movement calls,
only six requested a route after the change. Total route requests fell from
22,961 to 22,476. All 4,600 route calculations still occurred during decisions
and reachability checks. The movement requests removed here were cache hits.

In the empty outing from the leisure tests, one route calculation covered
the whole walk. Previously there were 65 including the initial choice.

With the test suite idle, the median of 11 warmed runs changed from 802 ms
to 790 ms for the town replay and from 3.42 ms to 3.45 ms for the outing.
Timing ranges overlapped. These measurements show no reliable speedup.
