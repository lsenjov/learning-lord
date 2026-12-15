# Conversations A

1. Implement and verify one complete conversation cycle, from nearby encounters and shared breakfasts through ten-second turns to permanent shared transcripts and personal reports. Reuse haggling distance and timing, account for deliberate stops, and preserve completed turns on interruption. Expose live and past conversations and each participant's learning on the citizen screen. Test timing, barriers, interruptions, provenance, display, export and fast-forward. Compare seven simulated days, review independently and commit.

Keep haggling separate. Defer secondhand reports, questions, task allocation, behavioural use of reports, productivity penalties during stationary work and memory consolidation for conversations.

## Verification

A seven-day replay of the default town in one-second steps took 48.5 seconds, up from 42.7 seconds in the baseline run. It produced 136 shared conversations, including two at breakfast, with 374 completed turns and 247 personal reports. Seven conversations were interrupted before the first turn completed. The ledger recorded 104 interactions compared with 105 in the baseline. Stopping to talk can change the timing of subsequent trades. Reports do not feed purchasing decisions.

The conversation datoms alone occupied about 162 kB as printed EDN. Personal memories and citizen attributes are additional. The replay checked every turn timestamp and participant history. Tests cover a complete 90-turn breakfast, interrupted turns at different playback speeds and a town export read back into DataScript.
