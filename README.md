<div align="center">

<img src="assets/logo.webp" alt="Seika" width="96">

# Seika Mobile

[![License](https://img.shields.io/badge/License-GPLv3-blue.svg)](LICENSE)

</div>

---

> [!NOTE]
> The Android client is under active development. Use **Settings → Dev → Reset** to remove experimental size overrides. Back up unsent drafts before clearing application data.

---

Seika Mobile is a Kotlin and Jetpack Compose client for [Seika Server](https://github.com/yrmuq/seika-server). It runs natively on Android and manages separate sessions for accounts on different servers.

<table align="center"><tr><td align="center"><img src="assets/screenshot-dark.webp" alt="Dark Theme"><br>Dark Theme</td><td align="center"><img src="assets/screenshot-light.webp" alt="Light Theme"><br>Light Theme</td></tr></table>

## Features

- Direct chats, groups, bots, replies, attachments and persistent drafts.
- Voice notes with waveform seeking and adjustable speed, encrypted LiveKit calls, camera controls and screen sharing.
- App lock with a PIN, optional Android biometrics and a configurable delay.
- WebSocket delivery by default, optional UnifiedPush and optional Firebase in Full.
- Light, graphite dark and system themes with Material You or custom colors, fixed Rose White and Rose Black palettes, and adjustable interface sizes.

---

<details>
<summary><h2>Controls &amp; Configuration</h2></summary>

Input | Action
--- | ---
Hold the microphone in an empty composer | Record a voice note. Slide up to lock recording or left to cancel.
Release the microphone | Attach the recording for review.
Tap Send | Send the draft including its attachments.
Pull down at the top of the chat list | Open or dismiss search. Use Back to clear and close it.
Tap your name or avatar above the chat list | Edit your profile, switch or add an account, open settings or sign out.
Swipe the chat list | Switch between the available categories.
Scroll toward older messages | History loads automatically near the top. Tap **Earlier messages** to retry if needed.
Tap a section heading | Collapse or expand the section.
Tap or drag across a waveform | Seek in a voice note.
Tap the magnifying glass in a chat | Search in the header. **Search earlier** includes another page. Back closes search.
Tap the name at the top of a chat | Open the profile and notification controls.
Hold a message | Open the context menu.
Tap the speaker in a call | Adjust voice volume. Tap a participant to adjust their individual level.
Tap the monitor with a speaker | Adjust the visible stream's audio from 0% to 200% for this call.
Tap Hide on a stream | Stop watching locally. Use **Resume viewing** to watch again.
Tap More actions in a call | Choose a speaker, share your screen or switch cameras. In a direct call, you can also stop the other person's stream.
Tap the red handset | End the call, including during screen sharing.
Tap the green handset in the active chat or the call strip | Return to a minimized call.
Tap the About logo five times | Show or hide Dev settings.

Wait for file copying to finish before leaving the conversation. To recover a rejected message, send or clear the current draft and tap **Return to draft**. Review the latest text before sending an edit again. If the chat was cleared or the editing period ended, you can send the text as a new message.

The storage limit covers all accounts. Clearing the current account’s cache also clears shared link previews. Draft attachments and pictures in active notifications are protected.

Choose a 4, 6 or 8 digit PIN under **Settings → Security**. Enabling fingerprint unlock requires a PIN for fallback. Incoming calls remain accessible while chats are locked.

If your server domain resolves to a private address at home, choose **Allow local network access** at sign-in or under **Settings → General** on Android 17 and later. Saved accounts also offer this choice when Seika detects a private address. Keep using the same HTTPS domain. After a denial, open **Manage app permissions** to grant access. Seika reconnects when the network changes.

Disable **Settings → General → External images** to require a tap before fetching link previews and remote images. Chat attachments still load from your server.

Allow microphone access before recording. Android requests consent for each new projection. Locking the phone ends local screen sharing. If Seika cannot confirm that the camera or screen sharing has stopped, it ends the call and displays a warning. Update both clients for separate audio when sharing from Android. Older viewers receive video and voice only.

</details>

---

## Installation &amp; Usage

Use Android 14 or newer on ARM64. Stable packages are pending. With draft access, install the signed **Seika dev** APK from [Releases](https://github.com/yrmuq/seika-mobile/releases). Full is the standard test package. The optional FOSS build has its own application ID. Select a gender when registering. Change it under **Settings → General** to update the Russian last-seen wording in direct chats. Sign in with an HTTPS server address and an authenticator code. Configure delivery per account under **Settings → Notifications**.

See the [server configuration notes](https://github.com/yrmuq/seika-server/blob/dev/docs/mobile.md) for push prerequisites.

---

## License &amp; Attribution

[GNU General Public License v3](LICENSE)

Component | Upstream | License | Integration Details
--- | --- | --- | ---
Inter | [rsms/inter](https://github.com/rsms/inter) | OFL-1.1 | Bundled typeface for text and headings.
Manrope | [googlefonts/manrope](https://github.com/googlefonts/manrope) | OFL-1.1 | Bundled typeface for the category selector.
Lucide | [lucide-icons/lucide](https://github.com/lucide-icons/lucide) | ISC and MIT | Vector icons for navigation, messages, profiles and settings.
AndroidX | [androidx/androidx](https://github.com/androidx/androidx) | Apache-2.0 | Compose, Room, WorkManager, Telecom, DataStore and biometrics
Protocol Buffers | [protocolbuffers/protobuf](https://github.com/protocolbuffers/protobuf) | BSD-3-Clause | LiveKit data packets and serialization
LiveKit Android | [livekit/client-sdk-android](https://github.com/livekit/client-sdk-android) | Apache-2.0 | Calls and media
OkHttp | [square/okhttp](https://github.com/square/okhttp) | Apache-2.0 | HTTP and WebSocket transport
Retrofit | [square/retrofit](https://github.com/square/retrofit) | Apache-2.0 | API requests
Coil | [coil-kt/coil](https://github.com/coil-kt/coil) | Apache-2.0 | Image loading
CommonMark | [commonmark/commonmark-java](https://github.com/commonmark/commonmark-java) | BSD-2-Clause | Markdown parsing
jsoup | [jhy/jsoup](https://github.com/jhy/jsoup) | MIT | Inert HTML formatting
Firebase Messaging | [firebase/firebase-android-sdk](https://github.com/firebase/firebase-android-sdk) | Apache-2.0 | Optional delivery in Full
UnifiedPush | [UnifiedPush/android-connector](https://codeberg.org/UnifiedPush/android-connector) | Apache-2.0 | Distributor integration
