# Dominion Ask Screen AI — Meeting Copilot implementation

## Goal

Add a NoteMotion-style meeting assistant inside the existing Android app while preserving the current screen assistant, floating bubble, microphone transcription, and history.

## Implemented on this feature branch

- Added an Android 10+ playback-capture manager that receives eligible app playback as short-lived 16 kHz mono PCM16 chunks.
- Reuses the user's MediaProjection permission flow for playback capture.
- Added a Meeting Copilot start entry from the app home screen, with microphone permission handling and Android's system capture-consent flow.
- Starts the existing microphone-based speech recognizer as the current transcript fallback.
- Adds a stop action for both the playback-capture manager and microphone speech recognizer, plus a foreground-notification action to stop meeting audio.
- Explains in the home-screen UI that microphone transcription and internal playback capture are separate paths, and that playback capture is not yet transcribed.
- Playback PCM is currently discarded in memory by the service callback; it is not saved or uploaded.

## What this currently does — and does not do

The current build is a **capture foundation**, not a complete NoteMotion-style Meeting Copilot.

- The visible transcript comes from the phone microphone through the existing Android SpeechRecognizer integration.
- The separate internal playback stream is captured only when Android and the source app permit it. It is not connected to speech recognition yet.
- Android SpeechRecognizer does not accept arbitrary PCM chunks, so the playback stream cannot simply be passed into the existing microphone recognizer.
- The current flow does not yet provide AI-generated live reply suggestions, meeting Q&A, summaries, decisions, action items, or follow-up drafts.
- No physical Samsung Note 20 compatibility test has been recorded; a successful build is not proof of device-level capture compatibility.

## Android platform limits

- Playback capture requires Android 10+ and a user-approved MediaProjection session.
- The source app must allow playback capture and use an eligible audio usage. Protected/DRM streams and apps that opt out cannot be captured.
- This is not a guaranteed cellular-call or third-party VoIP two-sided recorder.
- The microphone fallback may primarily capture nearby voices and may not reliably capture remote meeting participants.
- Speech recognition is provided by the Android speech-recognition service selected on the device. Its offline availability and whether processing leaves the device depend on that provider and device settings.

## Free-only implementation rule

The project must remain free. Do not add paid APIs, subscriptions, paid transcription providers, credit-card requirements, or paid model downloads.

For the next PCM transcription step, investigate a free/on-device option first. Before adding any model, report its download size, storage needs, supported languages, and device-performance implications. Do not start a large download or introduce any cost without the user's explicit approval. If a genuinely useful feature cannot be delivered free, explain the limitation rather than silently switching to a paid service.

## Privacy requirements

- Do not persist raw PCM by default.
- Do not upload raw audio or transcripts without clear disclosure and an explicit user action.
- Keep capture visibly user-initiated, with clear start/stop state and a working stop path.
- Explain that Android's selected speech-recognition provider may process microphone audio off-device.
- Never promise invisible recording or guaranteed capture of all meeting participants.

## Remaining work

1. Integrate a free PCM-capable speech-to-text engine only after checking model size, language coverage, offline behavior, and device requirements.
2. Build a rolling transcript with timestamps; add speaker labels only if the chosen engine supports them reliably.
3. Add user-triggered questions and context-aware suggested replies using the existing AI path, without sending every partial transcript automatically.
4. Add meeting summary, decisions, action items, and follow-up draft generation.
5. Add explicit pause/resume controls, session history, retention/deletion controls, and clear capture-state UI.
6. Add tests for API-level gating, capture lifecycle, silence, error handling, and physical-device compatibility.

## Verification

- GitHub Actions run #840 completed successfully for commit `8e31739cec1f9ecac15638aa5e80e498ba4309ff`.
- The debug APK artifact was produced successfully.
- Build success verifies compilation and configured automated checks only; it does not verify live audio capture on a physical phone.
- Work remains on `feature/meeting-copilot-foundation`. Do not merge, deploy, or release without the user's explicit approval.
