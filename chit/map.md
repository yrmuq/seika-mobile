# Module Map

- `app/src/main/java/io/github/yrmuq/seika/Main.kt` handles startup, navigation, permission requests, PIN and biometric unlock, lifecycle and PiP.
- `Home.kt`, `Conversation.kt`, `Preferences.kt` and `CallPage.kt` contain the Compose screens.
- `Data.kt` implements per-account Retrofit and OkHttp access, Room storage and the Android Keystore session vault.
- `Hub.kt` connects chat state, WebSocket events and WorkManager delivery and cleanup.
- `Alerts.kt` handles notification channels, the foreground service and UnifiedPush. The full and foss source sets provide separate FirebaseMode implementations.
- `Calls.kt` manages Android Telecom, LiveKit, track subscriptions and MediaProjection. `Voice.kt` connects audio processing, MediaCodec, Ogg muxing, playback and proximity.
- `Settings.kt` uses DataStore, imports and exports Dev overrides and loads the bundled language catalogs.
- `packaging/` builds the ARM64 APKs and runs the x86_64 emulator check.
