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
2. **Clients cannot change who is in a trip after it exists.** A signed-in user may create a trip with themselves as its only member and write the matching `OWNER` member document, under strict Firestore rules (the trip's `memberIds` must be exactly `[their uid]`, and `createdAt` and `joinTime` are set by the server). Everything after that is done by Cloud Functions with the Admin SDK: joining through an invitation, the invitations themselves, vote resolution and deleting the trip. Firestore rules deny those client writes, so a modified client cannot add itself to someone else's trip.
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

The New vote route saves its question and ordered options in a `SavedStateHandle` scoped to the
navigation entry, trip and account. New questions are limited to 500 UTF-16 code units and options
to 256 to bound the saved state. Discarding clears the draft. If a creation request was in progress
or failed, the restored form shows the retry message. Retrying the same draft reuses the vote ID,
option IDs and creation timestamp. Editing the draft starts a new request. A confirmed creation
restores the completion event.

### Trip activity observation

The trip navigation entry owns a ViewModel that clears its child store when the entry is removed or the authenticated account or trip changes. This includes account changes while an editor or another destination covers the trip. The Map and Shared Plan use the same activity observer, which starts once the trip loads and continues while the entry is on the back stack. The Plan still owns day selection, photo lookups and vote observation.

`ActivityRepository.observeActivitySnapshots` returns the shared read result with payload provenance. Cached data carries its original cache, pending-write or unknown provenance. An offline cache miss can keep the previous payload visible and immediately revokes server confirmation while the listener stays open. Permission denial and sign-out discard the payload and its map and Plan presentation. A retry or unexpected failure can keep the last usable payload for browsing without confirming it.

The Votes tab reads the same entry-owned activity observer and uses its existing vote and ballot
listeners to derive suggestion state. A verified Yes or No requires current server confirmation
for the linked activity, vote collection and terminal round's final ballots. Independent Firestore
queries do not establish an atomic cross-document snapshot. Conversion must validate current
approval, membership and trip writability on the server.

The Suggestions section displays the derived current round and keeps historical vote IDs available
for read-only notification navigation. Voting and resolution use the existing dialogs. The trip
entry rechecks account, writability and current-round eligibility before submitting, using the
same observations that drive the cards.

Voter avatars use the selected round's existing ballot stream. Live counts continue to update
from the payload, but only a valid, server-confirmed snapshot supplies voter choices. The local
draft never moves an avatar. A voting destination shares one membership observation across
its options and voter lists. The viewer must belong to the confirmed trip. Losing confirmation
or access removes the groups and any open list. The Votes tab reuses the trip's member profiles.
The tab hides avatars until the first successful profile lookup, even if the trip opens offline.
A later failed refresh preserves previously resolved profiles for current members. A successful
lookup can return no profiles. Missing profiles and former members appear as unknown travelers
without changing the tally. Standalone detail loads confirmed members together and still shows
anonymous placeholders if its lookup fails.

The creator's close dialog uses the selected round's ballot listener with metadata changes
enabled. Its ViewModel combines that stream with one temporary listener on the trip document.
Only server-confirmed ballots with unique, valid voter choices and confirmed `memberIds` that
include the creator support a participation count. Former members' ballots still count toward
the result. Only a result calculated from valid ballots exposes voter choices. Aggregate
counts alone cannot establish participation or verify a suggestion outcome.
These reads are independent and advisory. Losing membership confirmation hides
the count without changing write authorization. If the membership listener fails, the count
stays hidden until observation restarts, normally by reopening the dialog. There is no automatic
retry for membership alone. Dismissal releases both listeners.

The offline read results, the activity write queue, the removal Undo window and the trip header's
sync state (`TripSyncRepository`, observed once by the entry-owned `TripSyncViewModel`) are
explained in [offline.md](offline.md).

### Firestore session ownership and sign-out

`RoamigoApplication` owns the `FirestoreSession`, which owns the active `FirebaseFirestore`
instance. Repositories and background workers obtain the current instance through the injected
session provider; they must not capture `Firebase.firestore` in app-scoped objects. A new repository
must receive an injected `FirebaseFirestore` instance or a provider such as
`firestoreSession::requireDatabase`.

Sign-out first stops location sharing and requests cancellation of photo work, then terminates the
current Firestore client, clears its persistent cache and account-scoped query metadata, and finally
signs out. It then opens a fresh Firestore instance for the next account. Firestore cancellation
does not wait for an already-running photo worker to exit, so that worker may still attempt an
upload against the closed client; the photo syncer reports that upload as failed. Clearing
persistence also discards Firestore's own pending offline writes.

Offline activity creation stores drafts and replay outcomes in the app's account-scoped DataStore
file `noBackupFilesDir/activity_creations.preferences_pb`. This file is separate from the
Firestore cache. For this queue, sign-out cancels the departing owner's replay work and leaves
their records on the device. Signing in again as that owner schedules replay through
`ActivityCreationWorker` when the device is connected. Network failures retry with backoff.
Other replay failures are retained as outcomes.

Edits of accepted activities wait in the same file, under a separate key prefix per account, and
replay in the order they were saved. An edit waits behind an earlier creation or edit of the same
activity that still needs a retry. Network failures retry with backoff; an unknown failure, which
can be transient, is retried up to five times and then kept as a failed outcome, so it does not
hold back the later edits of its activity.

Removals of accepted activities wait there too, each with its Undo deadline, so Undo still works
after a restart. `undoRemoval` forgets a removal only before its deadline, and the sync never sends
a removal before its deadline or once it is undone. Otherwise it is replayed like an edit. The
deadline is compared with the device wall clock: moving the clock back delays the removal, and
moving it forward shortens the Undo window offered after a restart. With the app closed, the sync
only learns that a deadline passed on its next attempt, so WorkManager's retry backoff can send a
removal some time after its deadline.

`OfflineActivityRepository` merges waiting drafts into available activity snapshots shared by
the itinerary and map. A matching remote activity takes precedence, and a cache miss still
reports that the itinerary is unavailable offline. Completed records are removed after the
sync feedback is acknowledged or expires. Acknowledged edits and removals wait for a server
snapshot that can replace their local projection, up to the retention limit. The DataStore persists
a separate sequence counter for each account so cleanup and Undo cannot reuse earlier sequence
numbers. See [offline.md](offline.md).

## Where data lives

### Cloud Firestore (persistent data)

Collection layout, as enforced by `firestore.rules`:

| Path | Content |
|---|---|
| `trips/{tripId}` | The trip: name, dates, destinations, owner, `memberIds`, travel mode and traveler count. |
| `trips/{tripId}/members/{userId}` | One document per member. A client may create only the `OWNER` document of the trip it is creating; every other write is done by functions. |
| `trips/{tripId}/activities/{activityId}` | Itinerary activities and points of interest. |
| `trips/{tripId}/activityChanges/{operationId}` | Markers of applied activity edits: `activityId`, `userId` of the editor, `createdAt` (server time) and `expiresAt`. Members can only create them, in the edit's transaction, so a replayed edit is applied once. A TTL policy on `expiresAt` (in `firestore.indexes.json`, deployed with `firebase deploy --only firestore:indexes`) deletes them after the 30-day retention, which outlasts any realistic replay. |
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
| `removeTripMember` | callable | Lets the trip organiser remove a member: drops them from `memberIds` and the members collection, and revokes the trip's pending invitation links and that person's friend invitation so they cannot rejoin. Their live location is cleared by `syncTripMember`. Votes and photos stay. |
| `sendDirectTripInvitation`, `listIncomingDirectTripInvitations`, `listSentDirectTripInvitations`, `acceptDirectTripInvitation`, `declineDirectTripInvitation`, `revokeDirectTripInvitation` | callable | Invitations sent to a friend. |
| `deleteTrip` | callable | Lets the trip owner delete the trip: revokes its pending invitations, removes the trip with all its sub-collections, then its Realtime Database entries. Clients can never delete a trip themselves. |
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

## Where to read next

- [AGENTS.md](../AGENTS.md): conventions every contributor and agent follows.
- [testing.md](testing.md): test layers, commands and the emulator setup.
- [agentic-workflow.md](agentic-workflow.md) and [review-checklist.md](review-checklist.md): how work moves from issue to merge.
- [offline.md](offline.md): the cache, the write queue, sync, conflicts and removal with Undo.
- [trip-invitations.md](trip-invitations.md): the invitation flows in detail.
- [ci-performance.md](ci-performance.md): how CI is organised and timed.
