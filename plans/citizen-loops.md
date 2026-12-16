# Citizen actions without time advancing

1. Clear a pending deposit when the citizen successfully fetches the same good. Reproduce Edith's full chest and partial fetch, check that unrelated and unsuccessful fetches preserve the deposit, review and commit.
2. Stop a citizen after 100 consecutive iterations at the same simulation time. Log the citizen, simulation time and recent actions, and pause playback with the last committed town intact. Verify the threshold, reset on time advancing, diagnostics and playback behaviour, review and commit.
