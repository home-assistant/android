# Cardo Bluetooth Hands-Free Assist: Implementation and Validation

**Status:** Device-validated on the project test phone  
**Repository:** `crashoveride720/HA-android`  
**Validation branch:** `jarvis-speaks`  
**Validated commit before this document:** `e17fe748f8e6cec4dda5a6dbe446535e3449bbbe`  
**CI workflow:** [Pull Request run #38](https://github.com/crashoveride720/HA-android/actions/runs/53218613676)

## 1. Objective

Make Home Assistant Assist usable through a Bluetooth motorcycle headset without manually changing audio routes or stopping music. A Cardo Packtalk Edge button activation should start Assist, use the Cardo microphone, play the spoken Assist response through the Cardo speakers, and return audio to the previous music session.

The target was a practical, repeatable hands-free interaction—not merely successful Bluetooth pairing or a successful build.

## 2. Starting point and problems

The work began with the Home Assistant Android Companion app fork and an existing Cardo Packtalk Edge paired to the test phone.

Initial behavior exposed several gaps:

- A headset-button activation could start the voice-assistant flow, but microphone selection was not reliably using the Cardo microphone.
- Manual Assist activation did not consistently use the headset microphone.
- In early tests, an activation from the Cardo could disconnect or fail to provide a usable recording path.
- Even after microphone capture worked, response audio routing still needed to be verified independently. A successful transcript or on-screen response did not prove that spoken output was reaching the headset.
- Music playback had to coexist with Assist. The desired behavior was temporary ducking during interaction and automatic restoration afterward.

The initial implementation was deliberately scoped around a headset-triggered Assist session. It was not intended to create a permanently open Bluetooth link or implement an independent, always-on wake-word engine inside the app.

## 3. Implementation

The implementation adds a Bluetooth voice-session routing layer and integrates it with the existing Assist recording, focus, and response playback lifecycle.

### Bluetooth voice route

Added `BluetoothVoiceRoute` to coordinate the headset voice session:

1. Arm the route when Assist is launched through the system voice-command path.
2. Answer the headset's Bluetooth HFP voice-recognition request.
3. Wait for the SCO audio link to become ready.
4. Select the Bluetooth device as the communication route when available.
5. Keep a fallback path to the phone when Bluetooth routing cannot be established.
6. Release the temporary route when the Assist interaction ends and restore normal audio behavior.

### Recording and audio focus

Updated the Assist audio-focus and recording path so recording uses communication-oriented audio handling once the Bluetooth route is ready. Audio focus lifecycle hooks coordinate acquisition and release of the route.

### Spoken response playback

Updated response playback so the response is sent through the communication audio route established for the Assist session. The route is held for the reply and released after the interaction completes, rather than relying on a one-time microphone-only route selection.

### Compatibility and test maintenance

- Guarded Bluetooth device address access with the project's `SdkVersion` helper for API compatibility.
- Corrected two stale named constructor arguments in `AssistAudioFocusImplTest` to match the production constructor's `manager` parameter.
- No test assertions or coverage were removed or relaxed.

## 4. Device test method

Testing was performed on the actual phone and Cardo Packtalk Edge—not only an emulator.

For each interaction:

1. Pair and connect the Cardo headset to the phone.
2. Start music playback and leave it running.
3. Trigger Assist using either:
   - the Cardo headset button, or
   - the spoken “OK Google” system-assistant activation.
4. Speak a request from varying distances.
5. Confirm that Assist captures the request from the Cardo microphone.
6. Confirm that the spoken answer is audible through the Cardo headphones.
7. Wait for the Assist interaction/listening window to finish.
8. Confirm that music resumes automatically.

Distance checks were repeated at approximately 10 ft, intermediate distances, and 25 ft.

## 5. Device test results

**Result: Passed in repeated real-world tests.**

| Test | Result |
|---|---|
| Cardo button starts the Assist pipeline | Pass |
| “OK Google” starts the initial pipeline | Pass |
| Cardo microphone is used | Pass |
| Voice pickup at approximately 10 ft | Pass |
| Voice pickup at approximately 25 ft | Pass |
| Music already playing during activation | Pass |
| Music ducks to zero during listening | Pass |
| Assist processes the spoken request | Pass |
| Spoken Assist reply plays through Cardo headphones | Pass, every tested interaction |
| Music resumes after the interaction window | Pass |

Observed interaction sequence:

- Existing music is playing.
- Assist activation starts the voice pipeline.
- Music ducks to zero while the microphone is active.
- The user speaks through the Cardo microphone.
- Assist processes the request and speaks its response through the Cardo headphones.
- After the listening/reply window closes, music returns automatically.

The user reported clean operation from 10–25 ft and confirmed that spoken replies were audible through the headset on every tested interaction. Both Cardo-button and “OK Google” activation paths were tested while music was playing.

## 6. CI and build validation

The latest workflow for commit `e17fe748f8e6cec4dda5a6dbe446535e3449bbbe` completed successfully:

[GitHub Actions — Pull Request run #38](https://github.com/crashoveride720/HA-android/actions/runs/53218613676)

Successful checks included:

- Unit Tests
- Android Lint
- ktlint
- Detekt
- Debug APK build
- Release APK build
- Emulator APK builds
- Instrumentation tests
- Screenshot tests
- YAML validation
- License check
- Lockfile validation

The final unit-test failure encountered during development was a compile error caused by two test calls using the obsolete named argument `audioManager`. Updating those calls to `manager` restored compilation; the test suite then passed. The API lint issue was resolved using `SdkVersion.isAtLeast`, not by suppressing or disabling lint.

## 7. Scope and limitations

Validated:

- A headset-triggered Assist session can establish the Bluetooth communication audio route.
- Both microphone capture and spoken response playback work through the Cardo headset.
- Music ducking and restoration work during the tested interaction lifecycle.
- The implementation has passed the repository CI workflow and real-device testing.

Not claimed or validated:

- A continuously open HFP/SCO connection.
- A custom always-on wake-word detector running independently of Android's system assistant.
- Compatibility with every Android handset, Bluetooth headset, or OEM audio stack.
- Long-duration or multi-hour soak testing across repeated rides.
- Behavior under every possible competing call, navigation prompt, media app, or Bluetooth device combination.

The activation path remains the Android/system-assistant voice-command flow. The work should not be represented as a new always-listening JARVIS wake-word service.

## 8. Promotion readiness

The implementation has passed its current CI checks and the target device workflow. The next repository step is to review and merge the `jarvis-speaks` branch into this fork's `main`.

Before merging:

- Confirm the PR diff contains the intended Bluetooth routing implementation and this validation record.
- Confirm required CI checks remain green on the final PR head.
- Review the changes against the current upstream Home Assistant Android Companion app base.
- Preserve this document as the implementation and test record.

After the fork's `main` is updated, use the fork as the clean, tested reference for preparing an upstream contribution to the creators' repository. Upstream submission should be a separate compatibility/review pass against the creators' current branch; passing CI in this fork does not by itself establish upstream acceptance.

## 9. Key commits

- `cd5581aece420f4fb205e3770687ea523e89efa1` — initial explicit Android API guard for Bluetooth device address access.
- `eeec6a8dcc5af5c273ee070a0487a0a077c149ed` — use the project's `SdkVersion` helper for the API guard.
- `e17fe748f8e6cec4dda5a6dbe446535e3449bbbe` — correct stale audio-focus test constructor arguments; latest fully passing CI commit.

---

**Validation conclusion:** The Cardo hands-free Assist flow is functionally validated on the target device, including microphone capture, spoken response playback through the headset, and music duck/restore behavior. The fork is ready for a final PR review and promotion to its own `main`; upstream submission remains a separate step.
