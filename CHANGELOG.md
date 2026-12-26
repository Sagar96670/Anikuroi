# CineVault CHANGELOG

## 6.1 (versionCode 22)

### Movies
- Added Castle 1080p quality support.
- Improved MovieBox playback reliability.

### YouTube Music
- Improved search with live results, remixes and a YouTube-first option.
- Improved playback stability with direct Opus/AAC and HLS fallback.
- Search results now lead to relevant Up Next radio songs.
- Improved personalized music recommendations and signed-in mixes.
- Improved liked songs synchronization.
- Added optional YouTube Music sign-in.
- Added Smart Download for liked songs.
- Updated Music Settings, source logos and scrollable update notes.

## 6.0

### CineMusic
- Introduced CineMusic with JioSaavn and YouTube Music.
- Added music downloads, lyrics and Auto Queue.
- Added 6-band Equalizer, Extra Bass and Surround.
- Added Crossfade, Sleep Timer and Karaoke.

### Radio & Podcasts
- Introduced Live Radio.
- Added Podcasts with download support.

### UI & Settings
- Refined the Liquid Glass interface.
- Separated Movie and Music settings for easier navigation.

## 5.1 (versionCode 17)

### New startup intro

- New animated startup sequence: the CineVault logo resolves into floating
  Movies, Live TV and Download elements, then settles back into the logo while
  the app finishes initialising behind it.
- Plays once per cold launch. Returning from the background, rotating the screen
  and restoring from PiP or Cast never replay it.
- Responsive layout for portrait, landscape, square and tablet aspect ratios,
  with safe-area insets respected.
- Respects the system animation-scale setting: with animations disabled it shows
  the finished artwork instead of a moving sequence.
- Degrades safely: if the animation asset fails to load, the app opens normally
  rather than blocking.
- Fully offline capable; no network dependency in the intro.

### Startup behaviour

- The app is composed and initialising underneath the intro, so launch time is
  not extended by the animation.
- Removed the previous fixed-minimum in-app splash hold, which delayed the UI
  even after content was ready. The intro now dismisses as soon as the first
  dashboard load settles.
- Starting-window background aligned with the intro background to remove the
  flash between the platform launch window and the first Compose frame.

### Live TV

- Channel resolution now sends the media token in the cookie header for
  playlist-sourced streams. The TG TV CDN rejects token-less requests with an
  empty 403 body.
- Channel ID is authoritative: name-based matches can no longer override the
  numeric channel ID, fixing channels that played the wrong feed.
- Stream candidates are probed before playback; redirect stubs and empty
  responses are discarded and the next candidate is used instead.
- Error handling distinguishes gone channels (404/410) from transient failures,
  so dead channels are not retried and recoverable ones are.
- India and India (Geo-Locked) are merged into a single entry, and Live TV
  search spans both collections.
- Buffering watchdog and reconnection improve recovery from transient stalls.

### Downloads

- Pause and resume are reliable across app restarts.
- Multi-part transfers resume from the correct offset.

### Playback

- Player zoom and fullscreen corrections.
- Improved compatibility across HLS, DASH and ClearKey sources.
- More dependable subtitle and audio track selection, with episode-specific
  subtitles and English preference.
- Seek Lock, double-tap seek, long-press 2x, brightness/volume gestures and
  automatic control hiding preserved.

### Unchanged

- Application ID `app.cinevault.classic` and the production signing certificate.
- MovieBox and AniFam providers, Cast, PiP, watchlist, history, search history,
  favourites, saved preferences and the in-app updater.

## 5.0 (versionCode 16)

- Live TV playback reliability: automatic retries, better buffering and
  reconnection.
- India and India (Geo-Locked) merged into one IN entry loading both
  collections.
- Live TV search covers both Indian collections at once.
- New Home provider switcher and a Virtual 5.1 category.
- Playback sheet splits speed, quality, audio and subtitles into four
  categories; Audio and Subtitles are separate tabs.
- More compact Home spacing and a shorter trending banner.
- Fixed Full Lock.
