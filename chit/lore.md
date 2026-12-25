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
- Keep theme color labels aligned with desktop (`Accent`, `Messages`, `Replies`, `Attachments`) and apply `Attachments` (`tertiaryContainer`) to rounded embedded message widgets (files, voice notes, share cards, quotes, code, links, `[spoiler]` blocks and bot link buttons).
- Render bot messages from top-level `title` (with extra bottom spacing before content), `body`, `image_file` (authenticated, prioritized over `image_url`), `image_url` (direct external request honoring the external images preference), and link-only `buttons` (`sign`, `url`) placed outside below the bubble (Telegram-style rounding for 1/2/>2 buttons, 2-per-row grid when >2); strip Markdown and hide `[spoiler]` contents in chat list previews (configurable 1–4 lines, default 1, under Appearance); render Markdown plus `[spoiler]...[/spoiler]` and `[spoiler="Title"]...[/spoiler]` only (no raw HTML, `<details>`, `<spoiler>`, or `||...||`); honor bot push `priority` (`silent`, `high`, `critical` high-importance channel bypassing chat mute when `critical_push` is enabled), `title`/`body`/`image_url` (inline `MessagingStyle` media via `FileProvider` loaded directly without a proxy), and `collapse`.
- Show separate notifications per message for bots and 1-on-1 direct chats while keeping groups overwritten per chat and honoring explicit bot `collapse` keys; render notifications with `MessagingStyle` preserving multi-line text and line breaks, using circular smooth-scaled sender avatars on the left for both users and bots (with monogram fallback) when privacy mode is not `Hidden`, and cancel all active/pending notifications for a chat on read or open; render in-app avatars with exact display pixel sizing and `FilterQuality.High` to prevent downscale aliasing.
- Group chats solely by category (`Groups`, `People`, `Bots`) without separate unread sections: unread chats stay first inside their category ordered by newest `last_message_at`, read chats return below unread chronologically, and each category header shows its total unread count even when collapsed.
- Render copyable single-line plain-text `[box]...[/box]` fields (copy button on the right, value shown in previews) and masked `[box]...[/hide]` fields (dots, eye toggle, and copy button copying the flattened raw value even when masked, shown as `Hidden` in previews and notifications via `plainPreview`): normalize newlines to spaces everywhere, center text vertically, fade overflowing edges softly before the buttons, allow horizontal touch scrolling and partial read-only selection only when plain or revealed (closing the eye resets scroll), and parse no Markdown inside; split fenced code blocks into cards with a top-right copy icon and brief checkmark feedback.
- Persist downloaded chat files, avatars (`AvatarCache` with synchronous RAM `ImageBitmap` + bytes + disk cache and background revalidation), and anonymous external previews (`external_media`) under `filesDir/media_cache` (managed by `Cleanup` and Settings → Storage → Clear cache) so OEM APK updates never wipe cached media; initialize `produceState` from synchronous memory/disk caches and key attachment loaders by string IDs (never `JSONObject` identity) with explicit Coil `memoryCacheKey`s so scrolling, chat navigation, and feed refreshes never flash or re-download media.

## External Compatibility Constraints

- Use the server-issued LiveKit shared key as bytes at index zero and the same Ogg Opus voice file naming convention as the desktop client.
- Preserve the two-byte LiveKit `seika-audio` flags for microphone mute and silenced output. Use the same camera filter for preview and publication.
- Use independent application IDs and signing identities for development and production. Keep the development certificate stable across test updates.
