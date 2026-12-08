---
name: add-callable
description: Use when adding or changing a Roamigo Cloud Function or Firestore/RTDB rule. Covers the function, the rules, the Android service, and the emulator tests that must prove both the allowed and the refused case.
---
<!-- AI assistance was used for implementation support. -->
# Add or change a Cloud Function

Why a function: clients cannot write membership, invitations or vote resolution (see [docs/architecture.md](../../../docs/architecture.md#security-boundaries)). Anything that must change several documents atomically or that a client must not decide is a callable.

1. **Function** in `functions/src` (region `europe-west1`). Check `request.auth`, validate input, authorize against the trip's data (owner, member), use a transaction for multi-document writes, and throw `HttpsError` with a precise code. Export it from `functions/src/index.ts`.
2. **Rules.** Make sure `firestore.rules` and `database.rules.json` deny the direct client write that the function replaces.
3. **Android.** Add a method to the service interface, an implementation that maps `HttpsError` codes to typed exceptions, and a fake with call recording and failure injection. The ViewModel depends on the interface.
4. **Backend tests** in `tests/firestore/*.test.mjs`: the allowed caller, a non-member, a non-owner, a repeated call, and a stale or missing document. Run them in the emulators ([docs/testing.md](../../../docs/testing.md#firebase-emulators)).
5. **App tests**: the service mapping, the ViewModel failure and retry paths, and the screen.
6. **Deploy note.** A function does nothing until deployed: `firebase deploy --only functions:<name>`. Write this in the pull request, and in the PR description say whether older app versions break.
