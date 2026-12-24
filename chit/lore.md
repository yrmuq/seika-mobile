# Lore

## Required Behavior

- Show one bot token on creation or rotation. A missing token prefix means the owner needs to issue a token before using webhooks.
- Use native Android UI and media APIs to keep lifecycle, permissions and device routing under platform control.
- Full defaults to WebSocket. Firebase starts only after opt-in. The FOSS flavor excludes Firebase so a distributor can build without it.
- Include FOSS in a development draft only by manual request. Before the workflow reaches main, use the [include-foss] marker on an explicitly requested dev build.
- Partition sessions, drafts, cached files, outbox records and notification registration by installation so accounts can use different servers.
- Move each draft into its own durable outbox row atomically. Keep rejected drafts visible without blocking later messages.
- Releasing the send button after recording stages a voice attachment. Publishing always requires a separate send action.
- Never request the camera, microphone or projection during startup. Stop local screen capture on lock. Drop incoming video subscriptions in the background without PiP and while locked so audio calls can continue without video traffic.
- Keep Dev visibility independent from overrides. Export numeric changes only and remove saved values on reset.
- Only show the category selector when there are at least two nonempty categories. Only All has collapsible section headings. Single categories keep unread chats first and reserve the same space above the first row. Stretch lists at both edges, including when all rows fit on screen.
- Keep the settings list free of trailing arrows. Each row opens a separate screen.
- Use the PIN as the fallback for biometric unlock. Never expose the conversation behind the incoming call dialog.
- Load previews without account credentials. Honor the external images preference for both thumbnails and favicons. Keep authored Markdown and HTML links separate from bare URL badges.

- Require an explicit gender choice at registration. Display grammatical variants only in direct chat presence and derive today and yesterday from local dates.
- Fit long names by shortening the middle of the visible label. Preserve the full attachment name when saving.
- Open home chat search by pulling past the top edge rather than a header icon; keep the search icon inside conversations and render search inputs as autofocused pills with a leading search icon.
- Keep multi-selected chats across category switches, suppress alerts and incoming calls for muted chats, count manual unread in section headers and unread totals, and show a dot when no new messages exist.
- Pulse empty required bot creation fields in red instead of showing an error message.
- Keep `SearchPill` height equal to `tabs_height`. Place `SearchPill` at the top of all three `+` directory tabs (`Direct Chat`, `Group`, `Bot` in a sliding pill), open dedicated full-screen Group/Bot creators from the buttons below it, default groups and bots to private, and have composer `+` offer Group/Bot/File (hiding unavailable items and opening the file picker directly when none exist) to stage share cards in drafts.
- Keep theme color labels aligned with desktop (`Accent`, `Messages`, `Replies`, `Attachments`) and apply `Attachments` (`tertiaryContainer`) to rounded embedded message widgets (files, voice notes, share cards, quotes, code, links, bot cards, collapsible `<details>` blocks and default bot buttons).
- Render structured bot cards (`subtitle`/`category`, `title`, rich `body`, proxied `image_url` or `image_file_id` posters without cropping, hex `color` or adaptive `severity` accent bar, `fields`, `footer`), collapsible `<details><summary>` blocks, `allow_critical_push` toggle in bot profiles, and row-grouped bot buttons supporting direct `http://`/`https://` URL buttons, `done`/`disabled` states, confirmation & text-input modals, `ephemeral_notice` snackbars, and `202 Accepted` busy protection; honor bot push `priority` (`silent`, `critical` high-importance channel bypassing chat mute), `push_title`/`push_body`/`push_image_url` (`BigPictureStyle` via server proxy), and `collapse_key`.

## External Compatibility Constraints

- Use the server-issued LiveKit shared key as bytes at index zero and the same Ogg Opus voice file naming convention as the desktop client.
- Preserve the two-byte LiveKit `seika-audio` flags for microphone mute and silenced output. Use the same camera filter for preview and publication.
- Use independent application IDs and signing identities for development and production. Keep the development certificate stable across test updates.
