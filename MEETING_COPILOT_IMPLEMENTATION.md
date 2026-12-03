# Dominion Ask Screen AI — Meeting Copilot implementation

## Goal

Add a NoteMotion-style meeting assistant to the existing Android app without replacing the current screen assistant, floating bubble, microphone transcription, or history.

## Current repository baseline

The existing app already has:
- A floating overlay service and resizable answer window.
- Continuous Android speech recognition through the microphone.
- Transcript-only and spoken-question modes.
- Screen capture and combined screen-plus-microphone mode.

The existing AudioCaptureManager uses Android speech recognition through the microphone. It does not accept arbitrary PCM input, so it cannot directly transcribe audio captured from another app.

## Foundation added on this branch

- AudioPlaybackCaptureManager captures eligible Android app playback as in-memory 16 kHz mono PCM16 chunks on Android 10+.
- ScreenCaptureManager.mediaProjectionForPlaybackCapture() exposes the existing user-approved MediaProjection token to the service layer.
- The capture manager does not save, upload, or transcribe audio. The callback consumer owns the next processing step.
- The Android build workflow includes this feature branch in its push filter.

## Platform constraints

- Playback capture requires Android 10+ and a user-approved MediaProjection session, plus RECORD_AUDIO permission.
- Only eligible playback usages are captured. The source app can opt out; protected/DRM streams are unavailable.
- Android playback capture is not a general-purpose phone-call recorder. Do not advertise guaranteed capture of both sides of cellular or third-party VoIP calls.
- Older Android versions must use the existing microphone mode.
- A successful AudioRecord start does not prove the source app is sending capturable audio; the app must handle silence and capture-policy failures.

## Remaining work before calling this a usable Meeting Copilot

1. Add an explicit Meeting Copilot start/stop flow in the existing overlay service and UI.
2. Select and integrate a speech-to-text engine that accepts PCM chunks. Prefer an offline/on-device option to avoid mandatory paid APIs and transmitting private meeting audio. Confirm model size, supported languages, device performance, and data-download cost before bundling or downloading any model.
3. Build a rolling transcript with timestamps and speaker labels only where the selected engine can support them reliably.
4. Add user-triggered AI questions and suggested replies using the existing repository/model path, without sending every partial transcript to the model.
5. Add meeting summary, decisions, action items, and follow-up draft generation.
6. Add explicit session consent, visible recording status, pause/stop controls, retention/deletion controls, and clear disclosure when audio is processed off-device.
7. Add tests for API-level gating, capture lifecycle, error handling, no-audio/silence behavior, and physical-device compatibility.

## Privacy and cost requirements

- Do not persist raw PCM by default.
- Do not upload audio or transcripts without clear user-facing disclosure and an explicit session action.
- Do not add a paid provider, API key requirement, or large model download without the user's approval.
- Never promise invisibility from meeting hosts, screen-share recording, or device monitoring.
- Keep the existing screen-assistant features intact.

## Verification status

This branch contains the playback-capture foundation only. An Android APK build and physical-device test are still required. The capture foundation is not yet wired into a complete transcription or meeting-assistant experience.