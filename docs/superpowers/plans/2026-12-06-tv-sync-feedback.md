# TV synchronization feedback regression

Observed on Google TV Streamer with AuraBox 100: app CPU around 162%, KeyMint/keystore CPU around 25% each, repeated secure preferences commits growing by roughly 100 per second, and thousands of skipped frames. Force-stopping AuraBox restored idle CPU.

Root cause: refreshDevices publishes a fresh local handoff snapshot; applySnapshotLocally invokes the import callback; the callback applies pairing, persists peer timestamps, emits pairedPeers, then refreshDevices publishes again.

Fix: allow suppression of the import callback for self-publication only. Actual imports keep callbacks by default, preserving profile and pairing application. Do not bypass hardware-backed storage or weaken transport protection.

Validation: regression verifies local publication persists to the handoff bus without notifying the import hook; remote import still notifies. Build 101 optimized TV Preview, followed by real TV CPU, secure-write-rate and D-pad responsiveness checks.

Build 101 installed and opened on TV. Measured app CPU at 9.0%, 6.3%, 4.3% on profile screen; only one 50-frame startup skip and no auraconnect_v1 secure-write storm in new process log. D-pad center opened the profile PIN dialog. Requested user PIN entry to complete main-screen navigation/performance check.
