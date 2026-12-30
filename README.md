<div align="center">

<img src="assets/logo.webp" alt="Seika" width="96">

# Seika Mobile

[![Latest release](https://img.shields.io/github/v/release/yrmuq/seika-mobile)](https://github.com/yrmuq/seika-mobile/releases/latest)
[![License](https://img.shields.io/badge/License-GPLv3-blue.svg)](LICENSE)

</div>

---

> [!NOTE]
> Seika is under active development. Bugs and outdated interface settings can affect the layout after an update. Use **Settings → Dev → Reset** to restore the default sizes while keeping your accounts and drafts.

---

Seika Mobile is a native Android client for [Seika Server](https://github.com/yrmuq/seika-server). It uses `Kotlin` and `Jetpack Compose` to bring chats and calls from several servers to one phone. Each account keeps its own session, drafts and outgoing messages.

<table align="center">
  <tr>
    <td align="center"><a href="assets/screenshot-dark.webp"><img src="assets/screenshot-dark.webp" alt="Conversation with an image, a voice message and a draft in the dark theme" width="292"></a><br>Dark Theme</td>
    <td align="center"><a href="assets/screenshot-light.webp"><img src="assets/screenshot-light.webp" alt="Conversation with an image, a voice message and a draft in the light theme" width="292"></a><br>Light Theme</td>
  </tr>
</table>

The screenshots show an offline conversation with sample data.

<details>
<summary>View the chat list in both themes</summary>

<table align="center">
  <tr>
    <td align="center"><a href="assets/chat-list-dark.webp"><img src="assets/chat-list-dark.webp" alt="Chat list with groups, contacts and unread messages in the dark theme" width="292"></a><br>Dark Theme</td>
    <td align="center"><a href="assets/chat-list-light.webp"><img src="assets/chat-list-light.webp" alt="Chat list with groups, contacts and unread messages in the light theme" width="292"></a><br>Light Theme</td>
  </tr>
</table>

</details>

---

## Features

- Direct chats, groups and bots with message history search, replies, file attachments and group and bot cards.
- Local drafts and a persistent outbox that retries interrupted sends when the connection returns.
- Voice notes with waveform seeking and adjustable speed.
- Encrypted `LiveKit` calls, camera controls, screen sharing and separate volume controls for voices and shared audio.
- App lock with a PIN, optional Android biometrics and a configurable delay.
- Direct delivery over WebSocket by default, with optional push notifications.
- Light, graphite dark and system themes with Material You or custom colors, fixed Rose White and Rose Black palettes, and adjustable interface sizes.

---

<details>
<summary><h2>Controls & Shortcuts</h2></summary>

Input | Action
--- | ---
Hold the microphone in an empty composer | Record a voice note. Slide up to lock recording or left to cancel.
Release the microphone | Attach the recording for review.
Tap Send | Send the draft including its attachments.
Pull down firmly at the top of the chat list | Show or hide search. Back clears and closes it.
Tap **New chat** | Find a person, group or bot. Close the directory with the cross or Back.
Hold a chat | Select one or more chats to mute or mark as read.
Tap your name or avatar above the chat list | Edit your profile, switch or add an account, open settings or sign out.
Swipe the chat list | Switch between the available categories.
Scroll toward older messages | Load history near the top. Tap **Earlier messages** to retry if needed.
Tap a section heading | Collapse or expand the section.
Tap or drag across a waveform | Seek in a voice note.
Tap the magnifying glass in a chat | Search in the header. **Search earlier** includes another page. Back closes search.
Tap the name at the top of a chat | Open the profile and notification controls.
Hold a message | Open its actions. You can delete posts from your own bot in a direct chat with it.
Tap the paperclip | Attach a file or share a group or bot.
Tap the speaker in a call | Adjust voice volume. Tap a participant to adjust their individual level.
Tap the monitor with a speaker | Adjust the visible stream's audio from 0% to 200% for this call.
Tap Hide on a stream | Stop watching locally. Use **Resume viewing** to watch again.
Tap More actions in a call | Choose a speaker, share your screen or switch cameras. In a direct call, you can also stop the other person's stream.
Tap the red handset | End the call, including during screen sharing.
Tap the green handset in the active chat or the call strip | Return to a minimized call.
Tap the logo under **Settings → About** five times | Show or hide the **Dev** section.

Wait for file copying to finish before leaving the conversation. To recover a rejected message, send or clear the current draft and tap **Return to draft**. Review the latest text before sending an edit again. If the chat was cleared or the editing period ended, you can send the text as a new message.

The storage limit covers all accounts. Clearing the current account’s cache also clears shared link previews. Draft attachments and pictures in active notifications are protected.

Choose a PIN with 4, 6 or 8 digits under **Settings → Security**. Enabling fingerprint unlock requires a PIN for fallback. Incoming calls remain accessible while chats are locked.

Disable **Settings → General → External images** to require a tap before fetching link previews and remote images. Chat attachments still load from your server.

Allow microphone access before recording. Android requests consent for each new projection. Locking the phone ends local screen sharing. If Seika cannot confirm that the camera or screen sharing has stopped, it ends the call and displays a warning. Update both clients for separate audio when sharing from Android. Older viewers receive video and voice only.

</details>

---

## Installation &amp; Usage

### Architecture & Format Support

Seika requires Android 14 or newer. Both APKs support `arm64-v8a` and `x86_64`.

Package | Notification options
--- | ---
Full | WebSocket, `UnifiedPush` and opt-in `Firebase Cloud Messaging`
FOSS | WebSocket and `UnifiedPush`, built without Firebase

### Release Scheme

[Latest stable release](https://github.com/yrmuq/seika-mobile/releases/latest) · [All releases](https://github.com/yrmuq/seika-mobile/releases)

Manual releases use a major version for breaking changes, a minor version for new features and a patch for fixes. On Fridays at 17:00 UTC, eligible dependency and security updates can receive a patch after the release checks pass.

### Install and connect

1. Download the signed `Seika-<version>.apk` for Full or `Seika-foss-<version>.apk` for FOSS. Open the APK on your device. If Android asks, allow the browser or file manager to install it.
2. Enter the HTTPS address of your server. Sign in with your user name, password and authenticator code. When creating an account, choose a gender and enter an invite code if your server requires one.
3. Allow notifications and configure delivery for the account in **Settings → Notifications**. For push delivery, check the [server configuration notes](https://github.com/yrmuq/seika-server/blob/main/docs/mobile.md).

On Android 17 and later, choose **Allow local network access** at sign-in or in **Settings → General** if your server uses a private address. This also applies when the same domain points to a local address on Wi-Fi and a public address elsewhere. Keep the HTTPS domain. After a denial, choose **Manage app permissions** to restore access. Public addresses remain available.

To update in place, install a newer APK of the same edition. Full, FOSS and their **Seika dev** builds use separate application IDs. Switching editions requires signing in again. Keep the original app installed until you have sent or saved its drafts.

See [Android error codes](docs/errors.md) to identify a connection or delivery problem.

---

## License &amp; Attribution

[GNU General Public License v3](LICENSE)

Component | Upstream | License | Integration Details
--- | --- | --- | ---
`Inter` | [rsms/inter](https://github.com/rsms/inter) | [`OFL-1.1`](app/src/main/res/raw/inter_ofl.txt) | Text and headings
`Manrope` | [googlefonts/manrope](https://github.com/googlefonts/manrope) | [`OFL-1.1`](app/src/main/res/raw/manrope_ofl.txt) | Category tabs
`Lucide` | [lucide-icons/lucide](https://github.com/lucide-icons/lucide) | [`ISC` and `MIT`](app/src/main/res/raw/lucide_license.txt) | Vector icons including Feather derivatives
`AndroidX` | [androidx/androidx](https://github.com/androidx/androidx) | `Apache-2.0` | Compose, Room, WorkManager, Telecom, DataStore, EmojiCompat and biometrics
`JEmoji` | [felldo/JEmoji](https://github.com/felldo/JEmoji) | `Apache-2.0` | Emoji categories and multilingual search
`Protocol Buffers` | [protocolbuffers/protobuf](https://github.com/protocolbuffers/protobuf) | `BSD-3-Clause` | Call data packets
`LiveKit Android` | [livekit/client-sdk-android](https://github.com/livekit/client-sdk-android) | `Apache-2.0` | Calls and media
`OkHttp` | [square/okhttp](https://github.com/square/okhttp) | `Apache-2.0` | HTTP and WebSocket transport
`Retrofit` | [square/retrofit](https://github.com/square/retrofit) | `Apache-2.0` | API requests
`Coil` | [coil-kt/coil](https://github.com/coil-kt/coil) | `Apache-2.0` | Image loading
`CommonMark` | [commonmark/commonmark-java](https://github.com/commonmark/commonmark-java) | `BSD-2-Clause` | Markdown parsing
`jsoup` | [jhy/jsoup](https://github.com/jhy/jsoup) | `MIT` | Link preview metadata
`Firebase Messaging` | [firebase/firebase-android-sdk](https://github.com/firebase/firebase-android-sdk) | `Apache-2.0` | Optional push delivery in Full
`UnifiedPush` | [UnifiedPush/android-connector](https://codeberg.org/UnifiedPush/android-connector) | `Apache-2.0` | Distributor integration
