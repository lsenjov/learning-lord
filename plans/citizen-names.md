# Citizen names

## One implementation step

Transcribe the distinct first names and surnames from the Suffolk tax lists in
Powell's 1896 appendix. Preserve spelling variants in three editable UTF-8
files and document the source. Load the lists once. Choose a surname for each
household and draw first names uniformly from either list with equal chances.
Avoid repeated full names while possible. Keep Lord as a title.

Store display names on new residents and households. Use a separate naming
seed for new desktop games and reproducible names for explicitly seeded towns.
Keep simulation IDs, traits, decisions and existing save labels intact. Resolve
names in the desktop and citizen-facing text without changing selection keys.

Check the transcription against the scan, test creation, settlement, persistence,
legacy labels and UI behaviour, reload the development JVM, run the suite and
get an independent code review before committing the feature.
