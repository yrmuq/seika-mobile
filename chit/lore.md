# Lore

## Required Behavior

- Use native Android UI and media APIs to keep lifecycle, permissions and device routing under platform control.
- Full defaults to WebSocket. Firebase starts only after opt-in. The FOSS flavor excludes Firebase so a distributor can build without it.
- Include FOSS in a development draft only by manual request. Before the workflow reaches main, use the [include-foss] marker on an explicitly requested dev build.
- Partition sessions, drafts, cached files, outbox records and notification registration by installation so accounts can use different servers.
- Move each draft into its own durable outbox row atomically. Keep rejected drafts visible without blocking later messages.
- Releasing the send button after recording stages a voice attachment. Publishing always requires a separate send action.
- Never request the camera, microphone or projection during startup. Stop local screen capture on lock. Drop incoming video subscriptions in the background without PiP and while locked so audio calls can continue without video traffic.
- Keep Dev visibility independent from overrides. Export numeric changes only and remove saved values on reset.

## External Compatibility Constraints

- Use the server-issued LiveKit shared key as bytes at index zero and the same Ogg Opus voice file naming convention as the desktop client.
- Use independent application IDs and signing identities for development and production. Keep the development certificate stable across test updates.
