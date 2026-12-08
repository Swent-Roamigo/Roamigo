<!-- AI assistance was used for implementation support. -->
# Architecture

This page explains how Roamigo is put together: the layers of the Android app, where each kind of data lives, what the Cloud Functions are for, and which rules keep trip data private. The conventions that govern new code are in [AGENTS.md](../AGENTS.md); this page describes the result.

## Overview

```mermaid
flowchart LR
  subgraph App["Android app (Kotlin, Jetpack Compose)"]
    UI["ui/<feature><br/>Route, Screen, ViewModel"]
    Model["model/<domain><br/>repository interfaces + implementations"]
    UI --> Model
  end

  Model -->|"read / write"| FS[("Cloud Firestore<br/>trips, votes, photos, users")]
  Model -->|"live locations"| RTDB[("Realtime Database<br/>locations/{tripId}/{uid}")]
  Model -->|"callables"| CF["Cloud Functions<br/>(europe-west1)"]
  Model --> Auth["Firebase Authentication<br/>Google Sign-In"]
  Model --> Ext["Mapbox, Wikipedia,<br/>weather"]

  CF -->|"Admin SDK: membership,<br/>invitations, vote resolution"| FS
  FS -->|"trips/{id}/members trigger"| CF
  CF -->|"tripMembers mirror"| RTDB
```

Three rules explain most of the design:

1. **The UI never talks to Firebase or Mapbox.** Screens render state, ViewModels hold presentation logic, and repositories hide every data source behind an interface. This keeps ViewModels testable with fakes.
2. **Clients cannot change who is in a trip after it exists.** A signed-in user may create a trip with themselves as its only member and write the matching `OWNER` member document, under strict Firestore rules (the trip's `memberIds` must be exactly `[their uid]`, and `createdAt` and `joinTime` are set by the server). Everything after that is done by Cloud Functions with the Admin SDK: joining through an invitation, the invitations themselves and vote resolution. Firestore rules deny those client writes, so a modified client cannot add itself to someone else's trip.
3. **Private trip data is readable only by trip members**, in Firestore and in the Realtime Database alike.

## Layers of the app

Everything lives under `app/src/main/java/com/swent/roamigo`.

| Package | Responsibility |
|---|---|
| `ui/<feature>` | One folder per feature (`trip`, `trips`, `map`, `photos`, `friends`, `profile`, `heatmap`, `placepicker`, `notifications`, `weather`, `authentication`, ...). Compose screens, routes and ViewModels. |
| `ui/components`, `ui/theme` | Shared Compose components and the design system (colours, spacing, typography). |
| `ui/navigation` | The route names used by the navigation graph; the graph itself is wired in `ui/RoamigoApp.kt`. |
| `model/<domain>` | Repository interfaces, their Firestore, Realtime Database or HTTP implementations, domain types and exceptions. Examples: `model/trip` (with `activity`, `voting` and `inviting`), `model/photo`, `model/location`, `model/friends`, `model/place`, `model/destination`, `model/weather`, `model/notification`, `model/authentication`. |
| `resources` | `C.kt`, the single place for UI test tags. |
| `RoamigoApplication.kt` | Creates the long-lived repositories that several screens share (location, places, destinations, weather, photos). |

### Route, Screen and ViewModel

Each feature follows the same shape, described in detail in [AGENTS.md](../AGENTS.md#compose-routes-and-screens):

```
FeatureRoute      obtains the ViewModel, collects its state with collectAsStateWithLifecycle(),
                  wires navigation callbacks
  FeatureScreen   renders a UI state and emits callbacks; knows nothing about ViewModels,
                  repositories or the navigation controller
FeatureViewModel  turns repository results into a UI state; created through a feature-owned factory
```

Production code gets real repositories. Fakes (`Fake*Repository`) are for tests, Compose previews and an explicitly selected demo mode.

## Where data lives

### Cloud Firestore (persistent data)

Collection layout, as enforced by `firestore.rules`:

| Path | Content |
|---|---|
| `trips/{tripId}` | The trip: name, dates, destinations, owner, `memberIds`, travel mode and traveler count. |
| `trips/{tripId}/members/{userId}` | One document per member. A client may create only the `OWNER` document of the trip it is creating; every other write is done by functions. |
| `trips/{tripId}/activities/{activityId}` | Itinerary activities and points of interest. |
| `trips/{tripId}/photos/{photoId}` | Shared photos, stored as compressed JPEG bytes (see below). |
| `trips/{tripId}/votes/{voteId}` and `.../ballots/{userId}` | Votes and one ballot per member. Live results come from Firestore snapshot listeners. |
| `users/{userId}` and `users/{userId}/notifications/{id}` | Profiles and the in-app notification inbox. |
| `friendships/{id}`, `userSearchMetadata`, `userEmailLookups` | Friends and the lookups behind friend search. |

**Photos are stored in Firestore, not in Cloud Storage**, because Cloud Storage needs a paid plan. The client compresses to at most 700,000 bytes (`BitmapPhotoCompressor`); the rules accept up to 800,000 bytes, which leaves room for metadata inside Firestore's 1 MiB document limit. If photos ever move to Cloud Storage, `storage.rules` must keep them member-only.

### Realtime Database (frequently changing data)

| Path | Content |
|---|---|
| `locations/{tripId}/{uid}` | A member's shared position: `latitude`, `longitude`, `updatedAt` (must equal the server time). Only that member can write it, and only members of the trip can read the trip's locations. |
| `tripMembers/{tripId}/{uid}` | A server-only mirror of trip membership that the location rules check. Clients can neither read nor write it. |

Sharing a location is optional and per trip. The app refreshes a shared position every 20 seconds.

### External services

- **Firebase Authentication**: Google Sign-In.
- **Mapbox**: maps and place search (`MapboxPlaceRepository`). Needs an access token, see [Getting started](../README.md#getting-started).
- **Wikipedia**: place photos and popular places.
- **Open-Meteo**: the forecast shown on the Plan tab (`OpenMeteoWeatherRepository`), cached on the phone by `CachingWeatherRepository`.

## Cloud Functions

Source in `functions/src`, region `europe-west1`, Node 24. Deploy with `firebase deploy --only functions`.

| Function | Kind | Purpose |
|---|---|---|
| `createTripInvitation`, `previewTripInvitation`, `acceptTripInvitation`, `revokeTripInvitations` | callable | Invitation links: create, preview, join, revoke. Joining is the only way a user becomes a member through a link. |
| `sendDirectTripInvitation`, `listIncomingDirectTripInvitations`, `listSentDirectTripInvitations`, `acceptDirectTripInvitation`, `declineDirectTripInvitation`, `revokeDirectTripInvitation` | callable | Invitations sent to a friend. |
| `reclaimEmailLookup` | callable | Lets a user with a verified email take over the lookup entry that friend search uses to find them by email. |
| `createRevote`, `resolveVoteByOwner` | callable | Trusted resolution of tied votes. See [functions/README.md](../functions/README.md). |
| `syncTripMember` | Firestore trigger | When `trips/{id}/members/{uid}` changes, updates the `tripMembers` mirror in the Realtime Database. |
| `purgeStaleLocations` | scheduled, every 15 minutes | Removes shared positions older than one hour, left by clients that could not remove them. |
| `notifyTripVoteCreated` | Firestore trigger | Writes a notification to each member's inbox when a vote is created. |

The Android side calls callables through a service interface (for example `TripInvitationService` with its `...Functions` implementation) so ViewModels can be tested with a fake. A callable's `HttpsError` codes are mapped to typed exceptions there.

`functions/src/backfillTripMembersCli.ts` is a one-off tool (`npm --prefix functions run backfill:trip-members`) that repairs the `members` documents of trips created before membership was mirrored.

## Security boundaries

- `firestore.rules` and `database.rules.json` are the authorization layer. Anything the UI hides (for example a Remove button) must also be refused by the backend.
- Rules cannot count or aggregate, and cannot read other documents cheaply, so operations that must look at several documents atomically are callables that use a transaction.
- Backend behaviour is covered by emulator tests, see [testing.md](testing.md).

## Testing and structure

Every layer of the app depends on the one below it through an interface, so each layer is tested alone with a fake of the layer beneath, and a few end-to-end tests then run the layers together. The commands are in [testing.md](testing.md). The examples below follow one feature, the trips list.

| Layer | Example | Its tests | What those tests prove |
|---|---|---|---|
| Route and Screen | `TripsRoute`, `TripsScreen` in `ui/trips/TripsScreen.kt` | `app/src/test/.../ui/trips/TripsScreenTest.kt`, and navigation tests such as `ui/NavigationFlowTest.kt` | The screen renders a given UI state and emits callbacks. They are Compose tests that run on the JVM, find elements by the tags in `resources/C.kt`, and never need a ViewModel or Firebase. |
| ViewModel | `TripsViewModel` | `ui/trips/TripsViewModelTest.kt` | Presentation logic: repository results become a UI state, including the case where a repository call fails. The repositories are fakes. |
| Repository interface | `TripRepository` in `model/trip` | `FakeTripRepository` (in `src/main`, used by tests, previews and demo mode) has its own `FakeTripRepositoryTest`; more fakes are in `app/src/testShared` | The fake returns what it is configured with and applies the same membership checks, so a ViewModel test is not built on a broken fake. |
| Firebase implementation | `TripRepositoryFirestore` | JVM: `TripFirestoreMappingTest` and `TripRepositoryFirestoreTest` (mocked Firestore). Emulator: `app/src/androidTest/.../model/trip/TripRepositoryFirestoreEmulatorTest.kt` | The mapping between documents and domain types, and that the real Firestore SDK, against the Firestore emulator, stores and returns what the app expects. |
| Rules and Cloud Functions | `firestore.rules`, `database.rules.json`, `functions/src` | `tests/firestore/*.test.mjs` | Who may read and write what, and what each function does, whatever the client sends. |

`app/src/testShared` holds fakes and `TestRoamigoApp`, which is `RoamigoApp` with in-memory data sources. It lives in the test sources so that production code can never fall back to sample data.

### End-to-end tests

An end-to-end test drives the real navigation graph through the screens and checks the data the real repositories wrote. `TripCreationEndToEndTest` follows one user from sign-in through trip creation and the profile to sign-out, with the real `AuthRepositoryFirebase` and `TripRepositoryFirestore`. `VotingEndToEndTest` creates a vote, changes a ballot and checks the stored ballot and counts with the real `VoteRepositoryFirestore`. Both run in `app/src/androidTest` against the Auth and Firestore emulators of the `demo-roamigo` project (`FirebaseEmulators.kt`), never against the real Firebase project. Only what is outside the app is faked: Google's account picker, which the emulator replaces with an unsigned token, and the data sources the test is not about.

A new feature is finished when its logic is covered at the lowest layer that can prove it (usually the ViewModel), its screen is covered with a UI state, and anything that depends on the backend has an emulator or rules test. An end-to-end test is for a journey that crosses layers, not for logic that a ViewModel test can show.

## Where to read next

- [AGENTS.md](../AGENTS.md): conventions every contributor and agent follows.
- [testing.md](testing.md): test layers, commands and the emulator setup.
- [agentic-workflow.md](agentic-workflow.md) and [review-checklist.md](review-checklist.md): how work moves from issue to merge.
- [trip-invitations.md](trip-invitations.md): the invitation flows in detail.
- [ci-performance.md](ci-performance.md): how CI is organised and timed.
