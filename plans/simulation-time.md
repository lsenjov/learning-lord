# Simulation time and playback

1. Advance the town from elapsed milliseconds in fixed 100 ms intervals. Keep the remainder, date observations on the simulation clock, and tune distances and walking speed in metres. Verify partition independence, idle time, and both well journeys. Review and commit.
2. Add 1×, 5×, 10× and FF playback to Swing. Use actual elapsed real time for paced modes and yield between simulated seconds in FF. Verify smooth movement, switching, responsiveness and equal outcomes. Review and commit.
