# Location sharing backend

AI assistance was used for implementation support.

Members of a trip can share their live position with each other. Positions are stored in the
Realtime Database, which cannot read Firestore. This page explains how the backend keeps the
Realtime Database rules in step with trip membership, how to deploy it, and how to backfill trips
that existed before it was deployed (issue #276).

## Why `/tripMembers` exists

Trip membership lives in Firestore, in `trips/{tripId}/members/{userId}`. Realtime Database rules
cannot read Firestore, so `database.rules.json` checks a copy instead:
`/tripMembers/{tripId}/{userId}: true`. A user may read `locations/{tripId}` and write
`locations/{tripId}/{their uid}` only while that entry exists. Clients can neither read nor write
`/tripMembers`.

Two functions in `functions/src/index.ts`, in `europe-west1`, maintain this data:

- `syncTripMember` runs on every write of a member document. It sets the member's entry, or
  removes the entry and the member's location when the member document is gone.
- `purgeStaleLocations` runs every 15 minutes with Cloud Scheduler. It removes positions that
  were not updated for an hour, for example from a client that signed out while sharing.

`syncTripMember` only sees member documents written after it was deployed. Members who joined
before have no entry, and the rules deny them. The one-off backfill in
`functions/src/tripMemberBackfill.ts` gives them one. It is not a Cloud Function: it is run by
hand with `backfill:trip-members`.

## Before deploying

**Billing.** Cloud Functions and Cloud Scheduler need the Blaze (pay as you go) plan on
`roamigo-c6cb2`.

> TODO (team): decide who approves the Blaze plan and who runs the deploy and the backfill, and
> write their names here.

**Firestore location.** A 2nd-gen Firestore trigger is delivered by Eventarc, which must be in the
same location as the Firestore database. Check the location of the `(default)` database in the
Firebase console (Firestore Database, then the database settings), or with:

```sh
gcloud firestore databases describe --database='(default)' --project roamigo-c6cb2 \
  --format='value(locationId)'
```

- `europe-west1`, or the `eur3` multi-region, which includes `europe-west1`: continue.
- Anything else: stop. The trigger region in `functions/src/index.ts` must change first, which is a
  decision for the team.

See [Cloud Functions locations](https://firebase.google.com/docs/functions/locations) and
[Eventarc locations](https://docs.cloud.google.com/eventarc/docs/locations). If the deploy still
reports a location error, do not run the backfill: without the trigger, new joins are not synced.

**Realtime Database URL.** Open the Firebase console, then Realtime Database. The URL is shown
above the data, for example `https://<instance>.<region>.firebasedatabase.app` or
`https://<instance>.firebaseio.com`. It is also `firebase_url` in the app's
`google-services.json`. Copy it exactly; the backfill never guesses it.

## Deploy

Deploy the trigger **before** running the backfill. A member who joins while the backfill runs is
then synced by the trigger. The backfill re-reads each member document just before writing and
skips those that changed since its scan. A join or removal in the short gap between that re-read
and the write can still be overwritten, which is why step 3 below runs the backfill again.

```sh
firebase deploy --only functions:syncTripMember,functions:purgeStaleLocations,database --project roamigo-c6cb2
firebase functions:list --project roamigo-c6cb2
```

`functions:list` must show both functions in `europe-west1`: `syncTripMember` with a Firestore
event trigger, `purgeStaleLocations` with a scheduled trigger. `database` deploys
`database.rules.json`.

## Backfill

The backfill needs Application Default Credentials for an account that can read Firestore and
write the Realtime Database of the project, for example after `gcloud auth application-default
login`. Run it from the repository root. It builds the functions first.

1. Dry run. Nothing is written. Check the lists before going on:

   ```sh
   npm --prefix functions run backfill:trip-members -- \
     --project roamigo-c6cb2 --database-url <database URL>
   ```

   - **To add**: members without an entry. They get `true`.
   - **To remove (with location)**: entries without a member document. The entry and the
     member's `locations/{tripId}/{userId}` are removed, as `syncTripMember` does.
   - **Skipped**: trip or user IDs that cannot be Realtime Database keys. Those members cannot
     share their location either way; report them to the team.

2. Apply. Add `--apply`. The report lists what was written. Members whose document appeared or
   disappeared during the run are listed as skipped, and the trigger has handled them.

   ```sh
   npm --prefix functions run backfill:trip-members -- \
     --project roamigo-c6cb2 --database-url <database URL> --apply
   ```

3. Run step 2 again. It must report `Added: 0` and `Removed (with location): 0`. Anything else
   corrects a membership change made during the previous run: repeat step 2 until it reports zero.

The command exits with 1 and prints its usage when an argument is missing or invalid, and exits
with 1 when the backfill fails.

## Acceptance checklist

**Emulators** (`firebase emulators:exec`, see `functions/README.md`). CI runs these:

- [ ] Adding a member document creates their `/tripMembers` entry
  (`tests/firestore/trip-member-sync.test.mjs`).
- [ ] Removing a member document removes only their entry and their location (same file).
- [ ] The backfill adds missing entries, keeps existing ones, removes stale entries with their
  location, writes nothing in a dry run, changes nothing on a second run, and skips invalid keys
  (`tests/firestore/trip-member-backfill.test.mjs`, which also runs the command line).

**Live project** (`roamigo-c6cb2`), after the deploy and the backfill:

- [ ] `firebase functions:list` shows `syncTripMember` and `purgeStaleLocations` in
  `europe-west1`.
- [ ] The second `--apply` run reported zero changes.
- [ ] A member who joined before the deploy can share their location, and the other members see
  it on the trip map.
- [ ] A new member who joins through an invitation gets an entry in `/tripMembers` (Realtime
  Database console) and can share their location.
- [ ] Removing a member deletes their entry and their location. Clients cannot remove members yet,
  so delete the member document `trips/{tripId}/members/{userId}` in the Firestore console, then
  check the Realtime Database console. Use a test trip.
- [ ] A position not updated for an hour disappears within 15 minutes.
