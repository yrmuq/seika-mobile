# Module Map

- `app/src/main/res/mipmap-anydpi/ic_launcher.xml` combines the circular flower in `drawable-nodpi/seika.png` with a gradient behind the full adaptive icon. The manifest uses it for both launcher icon shapes.

- `app/src/main/java/io/github/yrmuq/seika/Main.kt` handles startup, navigation, permission requests, lifecycle and PiP.
- `LocalNetwork.kt` handles Android 17 local network consent. `Network.kt` observes route changes and classifies connection errors. `Hub.kt` restores active sockets, queued sends and pending read receipts.
- `Conversation.kt` saves scroll positions and requests earlier pages. `Wave.kt` separates vertical scrolling from seeking.
- `Theme.kt` and `Colors.kt` combine Inter for text and Manrope for tabs, light and graphite dark palettes, fixed Rose themes, system colors and manual overrides. `ConversationStyle.kt` resolves authors, bot post deletion rights, local day boundaries, receipt status and foreground contrast.
- `LineIcons.kt` contains Lucide paths converted to Compose vectors. Font and icon licenses are in `res/raw`.
- `TouchUi.kt` contains bottom sheets, anchored animated menus, settings cards, switches and sliders. `CallPage.kt` renders live video, voice and share controls, the call dock and the minimized call strip.
- `Home.kt` hosts My account and sorts muted chats within each category. `Conversation.kt` lays out bubbles, sender details and bot actions. `Preferences.kt` and `Emoji.kt` contain the settings pages and emoji picker (`Emoji.kt` implements the `jemoji`-backed categorized RU/EN emoji picker with feline filtering). `ChatActions.kt` implements the `tabs_height` pill search bar, reusable sliding `SegmentedPill`, pulsing bot fields, `ShareCard` message cards, multi-select action bar, mute clock, and chat action sync. `Stretch.kt` handles vertical edge pulls, top-pull search toggling, velocity-scaled fling bounce, and smooth scroll-to-bottom across scrollable lists.
- `Security.kt` implements PIN and biometric setup, unlock and delay selection. `Colors.kt` handles custom colors and Material You.
- `History.kt` formats local dates for calls and last-seen status and renders call cards, `Profiles.kt` manages avatars, groups and bots, and `Links.kt` and `LinkMedia.kt` render Markdown + `[spoiler]` messages (with raw HTML escaped) and load external images.
- `Camera.kt` processes local camera frames. `Cues.kt` plays call actions and `Wave.kt` decodes voice notes for the seek bar.
- `Data.kt` implements per-account Retrofit and OkHttp access, Room storage, the Android Keystore session vault, persistent `filesDir/media_cache` file storage, and `AvatarCache` (RAM `ImageBitmap`/bytes + disk cache).
- `Hub.kt` connects chat state, WebSocket events including incremental presence updates and WorkManager delivery and cleanup. It also coalesces history refreshes, reconciles paged history and coordinates outbox retries with chat deletion.
- `Alerts.kt` handles notification channels, the foreground service and UnifiedPush. The full and foss source sets provide separate FirebaseMode implementations.
- `CallConnection.kt` prepares LiveKit URLs and retries attendance confirmation. `Calls.kt` manages Android Telecom, LiveKit, track subscriptions and MediaProjection. `StreamAudio.kt` handles separate encrypted Android playback capture, Opus packets and per-share playout. `Voice.kt` connects audio processing, MediaCodec, Ogg muxing, playback and proximity.
- `Settings.kt` uses DataStore, imports and exports Dev overrides and loads the bundled language catalogs.
- The debug-only `SampleReference.kt` feeds the production list, conversation, profile, preferences and login screens in `SampleActivity.kt`. `packaging/smoke.sh` records 390 dp screenshots in `login-reference-*.png` and checks the editable composer, the path from My account to Appearance and the call volume panel in an offline fixture. To supply images locally, set `SEIKA_REFERENCE_HTML` to the trusted mockup containing the portraits and landscape. CI uses initials, an original illustration and a synthesized Opus sample.
- `packaging/` builds the ARM64 APKs, checks each development application ID, label and version before signing and runs the x86_64 emulator check with offline fixtures from the debug-only `SampleActivity.kt`.
- The scheduled Android release readiness check tests both release flavors without signing or publishing them.
- Pull requests run the shared Trivy file and configuration check alongside package and emulator tests. Resolved dependency scanning needs shared support for Full and FOSS configurations.
