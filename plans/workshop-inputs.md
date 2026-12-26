# Workshop inputs and household sharing

In one implementation and review step, make workshop collection and sharing
use the same production decision. Check the weight of all missing inputs
before fetching any, unloading spare food when possible. Protect inputs
only for batches the worker can assemble from their pack and storage.
Share surplus and leave split batches available to other workers. Keep
this decision local and leave the simulation loop limit unchanged.

Verify the busy loom and limited pack cases, sharing between two workers
with incomplete batches, and the time recorded against a busy loom. Run
the town tests and replay a copy of the paused town through the failure.

## Review and replay

When another job is available, giving away inputs for a higher-ranked
blocked job can make fetching them the first choice again. For each input,
keep the largest single batch requirement across earlier blocked jobs and
the first confirmed choice. This can protect different materials for
different jobs. A worker who can sew a garment while waiting for a loom
keeps six thread and six clothing blocks when deciding what to share.
The worker can still use one of those thread to sew.

Replayed 70 simulated minutes in one-second steps from 525240632 ms.
Alice kept six thread, left two in the chest and recorded the loom delay.
She then wove cloth and returned to the chest. Playback stayed paused.
