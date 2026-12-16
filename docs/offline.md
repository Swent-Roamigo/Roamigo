<!-- AI assistance was used for implementation support. -->
# Offline mode

This page explains how Roamigo works without a connection: what is stored on the phone, how a
change made offline reaches the server, and what happens when two people disagree. It is written
for developers and agents who change the activity, trip or photo code. The user-facing summary is in
the [README](../README.md#offline-mode); the design problems behind it are in the wiki's
[Architecture](https://github.com/Swent-Roamigo/Roamigo/wiki/Architecture) page.

## What works offline

| Feature | Offline behaviour |
| --- | --- |
| Trips, members, itinerary | Read from the Firestore cache. The screen says whether the data is confirmed or cached. |
| Create an activity | Saved in a durable queue and sent when the device is back online. |
| Edit an activity | Saved in the same queue as a change, sent after the earlier changes of that activity. |
| Remove an activity | Hidden at once, restorable with Undo for a few seconds, then stored in the queue. |
| Photos | Stored in an on-device queue and uploaded by a background worker. |
| Weather forecast, country codes | Cached on the phone. |
| Live locations, new votes, invitations | Need a connection. The screen shows the last data it has and says it is offline. |

Nothing the user did offline is shown as confirmed. The activity snapshots tell whether their data
is **server confirmed**, **cached** (possibly stale) or includes **writes still waiting to be
sent**. The sync chip in the trip header sums this up for the whole trip: how many changes and
photos wait, and whether they are being sent (see [What the user sees](#what-the-user-sees)).

## Reading: `TripReadResult`

Repositories that read trip data return a `TripReadResult<T>` instead of a bare value, so the UI can
tell where the data comes from:

| Result | Meaning |
| --- | --- |
| `ServerConfirmed(value)` | The server answered. A missing trip or an empty list is a valid confirmed answer. |
| `Cached(value)` | The value comes from the local cache. It may be stale or include unconfirmed writes. |
| `UnavailableOffline` | The server could not be reached and nothing usable is stored. |
| `PermissionDenied` | The account is not a member. The payload and everything derived from it is discarded. |
| `SignedOut` | The account is absent or changed while the read ran. |

`TripQueryCache` stores the small amount of metadata Firestore does not keep: which queries the
server confirmed as empty (so an empty cache is not mistaken for "never loaded") and the time of the
last confirmed refresh of each plan, which the trip screen shows as "Last: 14:05". Both are keyed by
user, and `TripQueryCache.clear()` runs on sign-out, so a second account on the same phone never
sees the first account's data.

## Writing: the activity queue

`OfflineActivityRepository` wraps the Firestore repository. It is the only implementation the
production app uses for activities, and it decorates `ActivityRepository`:

1. **Online and nothing queued for this activity:** the call goes to Firestore directly.
2. **Offline, or the network failed during the call:** the change is validated and stored in
   `ActivityCreationQueue` (DataStore), then `scheduleSync` is called. The queue is independent of the
   download cache so that it survives a cache reset.
3. **Sync:** `ActivityCreationSync.replay(userId)` runs in a WorkManager job
   (`ActivityCreationWorker`, scheduled as unique work per account) with exponential backoff starting at 30 seconds. It replays the
   queue in order and returns whether another attempt is needed.

The rules that keep this correct:

- **Same ID on every retry.** A creation keeps its `activityId`; a change keeps its `operationId`.
  If the server committed just before the phone lost the response, the replay finds the work done
  instead of creating a duplicate.
- **Order per activity.** If an earlier operation on an activity needs another attempt (the network
  failed, a removal is still undoable, or an unexpected failure is being retried), the later
  changes of that activity wait too (`blocked`). Different activities do not block each other.
- **Stop when the account changes.** `replay` checks `stillOwnedBy(userId)` before and after every
  request and stops quietly if the user signed out or switched account. Sign-out also cancels the
  work for that account.
- **Unexpected failures of an edit or a removal are counted.** The fifth one
  (`MAX_CHANGE_FAILURES`) makes the change `ReplayFailed`, so a change that keeps failing cannot
  hold back the later changes of its activity forever. An unexpected failure of a *creation* is
  final at once.

### Conflict resolution

The server is the judge. When a replay is refused for good, the entry keeps a terminal status and
is not retried. That does not block the later changes of the same activity: they are still
attempted, and the server validates each of them on its own, so a later edit may be applied after
an earlier one was refused.

| Status | Cause | Example |
| --- | --- | --- |
| `Confirmed` | The server applied it. | The normal case. |
| `AccessRejected` | The user is no longer allowed to write. | Removed from the trip while offline. |
| `DraftRejected` | The server refused the content. | A field that fails validation. |
| `Conflict` | The activity is not in the state the operation needs. | An edit of an activity that is no longer accepted, or a creation whose ID already belongs to an activity of another type. |
| `NotFound` | The activity was deleted meanwhile. | Someone removed it while this edit waited. |
| `ReplayFailed` | Unexpected failures. | A creation fails unexpectedly, or an edit or removal does so five times. |

An edit stores both the draft and the **original** the user started from. It sends only the fields
that differ from the original, so two people who edit different fields of one activity do not
overwrite each other. Two edits of the *same* field resolve to the one the server applies last.

`ConfirmedEditTracker` keeps a confirmed edit visible until the read shows the server's copy. Without
it the activity would flash back to its old values between the confirmation and the next snapshot.

## Removing with Undo

`ActivityRemovalViewModel` holds a removed activity for `UNDO_WINDOW_MILLIS` (5 seconds, longer when
an accessibility service asks for more time, see `activityRemovalUndoWindowMillis`). During that
window the plan hides the activity and a snackbar offers **Undo**.

- The ViewModel is created once for the whole app, so leaving the trip during the window still
  removes the activity.
- The removal is saved in the queue **with its deadline**. If the app is closed first, the removal is
  restored after a restart and still undoable until the deadline, and the background sync completes
  it once the deadline has passed.
- When the window ends, the removal is `storing`: it can no longer be undone, because the delete may
  already be committed. The plan keeps hiding the activity until the live update arrives, so it does
  not reappear for a moment.
- If storing fails, the activity is shown again with an error. If an **Undo** fails, the activity
  stays removed and the failure is reported, never the other way round.

Accepted limitations: the deadline uses the device clock, so a clock set far back extends the window;
a user who signs in after the deadline sees the removal completed rather than undoable; the retry
backoff (30 seconds, doubling) means a removal made offline can reach the server some time after the
network returns.

## Photos

A photo is compressed, stored in `DataStorePhotoQueue` and uploaded by `PhotoSyncWorker`, scheduled
by `PhotoSchedulerWorkManager` as unique work that waits for a network connection. A photo saved
during an upload is appended after it, never dropped. A refusal by the server (for example the user
left the trip) is not retried. See the wiki's *Hard part 3* for why photos live in Firestore.

## What the user sees

The trip header shows a sync chip (a live region, so a screen reader announces the change) next to
the time of the last confirmed refresh. The map shows an offline banner, driven by
`ConnectivityRepository.isOnline`.

The chip comes from `TripSyncRepository.observe(tripId)`. `DefaultTripSyncRepository` combines, for
the signed-in user only:

- the trip's creations and changes still `Waiting` in `ActivityCreationQueue`,
- the trip's photos still in `PhotoQueue`, whatever their status (a failed photo is retried),
- `ConnectivityRepository.isOnline`,
- `SyncWorkMonitor`, which reads WorkManager's state of the user's activity sync work and of the
  photo work, each on its own. A job that is enqueued, blocked or running counts as active.

A job only counts for the trip when it sends what the trip is waiting for: the activity job when a
change of the trip waits, the photo job when a photo of the trip waits. An activity job busy with
another trip's change does not turn this trip's failed photo into *Syncing…*. A photo job does count
for it, whichever photo it was scheduled for: each round tries every photo of the user, failed ones
included.

| Chip | When |
| --- | --- |
| **Offline** | Offline and nothing of the trip waits. |
| **Offline · N waiting** | Offline with N changes and photos waiting. |
| **Syncing…** | Online and something waits, while a job that sends it is scheduled or running, or before its job is scheduled. |
| **N not sent** | Online, N changes and photos wait, no job that sends them is left and a photo upload failed. |
| **Synced** | Online and nothing of the trip waits. |

WorkManager is the source of "running" rather than a flag in `ActivityCreationSync`: the jobs may
run in a process with no screen, and between two attempts of a retry with backoff a flag would say
idle. A photo job that gives up ends as succeeded, so the photo stays on the device as failed while
no job is active. The chip then says *N not sent* rather than *Synced*, which would hide unsent
work, or *Syncing…* forever. The photo is tried again by the next sync: at the next sign-in or app
start, when uploads are resumed, or when a new photo is taken. Without a failed upload, waiting work
with no job counts as *Syncing…*: the change is saved before its job is scheduled, and *Synced*
would flash in between.

An activity change the server refused is no longer waiting and does not hold the chip back. A removal
held for its Undo window is waiting, so the chip shows *Syncing…* online, and counts it offline, until
the window ends. Showing failed changes next to the activity, the Plan tab banner and a confirmation
after reconnect are the second part of #275.

## Testing it

- Unit tests use fakes for the queue's dependencies and control the clock and the dispatcher, so
  the tests of the sync, the tracker and the undo window run without WorkManager.
- `OfflineActivityChangeTest` and `ConfirmedEditTrackerTest` cover the order, the retries and the
  provenance of the displayed data.
- `OfflineActivityRepositoryTest` and `ActivityChangeQueueTest` cover the queue and the repository
  decorator. `OfflineActivityCreationFlowTest` in `app/src/androidTest` runs the creation flow
  end to end on the emulator.
- When you add a new offline write, add (1) a test for the replay after a lost response, (2) a test
  for the refused case, and (3) a test that sign-out stops it.
