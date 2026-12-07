# Location sharing backend

AI assistance was used for implementation support.

Members of a trip can share their live position with each other. Positions are stored in the
Realtime Database, which cannot read Firestore. This page explains how the backend keeps the
Realtime Database rules in step with trip membership, how to redeploy it, and how to backfill trips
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
`functions/src/tripMemberBackfill.ts` gives them one: `planBackfill` compares the member documents
with `/tripMembers` and lists the changes, and `applyBackfill` writes them. It is not a Cloud
Function: it is run by hand with `backfill:trip-members`.

## Deployment

`roamigo-c6cb2` is already on the Blaze (pay as you go) plan, which Cloud Functions and Cloud
Scheduler need. `syncTripMember` and `purgeStaleLocations` are already deployed in `europe-west1`.

To redeploy after changing these functions or `database.rules.json`:

```sh
firebase deploy --only functions:syncTripMember,functions:purgeStaleLocations,database --project roamigo-c6cb2
firebase functions:list --project roamigo-c6cb2
```

`functions:list` must show both functions in `europe-west1`: `syncTripMember` with a Firestore
event trigger, `purgeStaleLocations` with a scheduled trigger. `database` deploys
`database.rules.json`. A 2nd-gen Firestore trigger must be in the same location as the Firestore
database, so do not change the region in `functions/src/index.ts` without checking that first.

## Backfill

The trigger is already deployed, so a member who joins while the backfill runs is synced by the
trigger. Before writing, `applyBackfill` re-reads each member document of the plan and skips
those that changed since the scan. A join or removal in the short gap between that re-read and the
write can still be overwritten, which is why step 3 below runs the backfill again.

The backfill needs Application Default Credentials for an account that can read Firestore and
write the Realtime Database of the project, for example after `gcloud auth application-default
login`. Run it from the repository root. It builds the functions first.

It also needs the Realtime Database URL. Open the Firebase console, then Realtime Database. The URL
is shown above the data, for example `https://<instance>.<region>.firebasedatabase.app` or
`https://<instance>.firebaseio.com`. It is also `firebase_url` in the app's
`google-services.json`. Copy it exactly; the backfill never guesses it.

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
   - **Trip memberIds without a member document** and **Member documents not in the trip's
     memberIds**: trips where the `memberIds` array, which the rules use, and the member
     documents, which the entries follow, disagree. A member document of a missing trip, or of a
     trip whose `memberIds` is not an array, is in the second list. The backfill never changes
     these. Both counts are always printed; if either is not 0, stop and report the lists to the
     team before running `--apply`.

2. Apply. Add `--apply`. The command prints the plan as in step 1, then what was written after
   `Applied: the changes below were written.`. Members whose document appeared or disappeared
   during the run are listed as skipped, and the trigger has handled them.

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
  location, writes nothing when only planning, changes nothing on a second run, skips members
  whose document changed between the plan and the write, skips invalid keys, and reports
  disagreements between `memberIds` and the member documents without acting on them
  (`tests/firestore/trip-member-backfill.test.mjs`, which also runs the command line).

**Live project** (`roamigo-c6cb2`). The first two items are done; the others follow the backfill:

- [x] `roamigo-c6cb2` is on the Blaze plan.
- [x] `firebase functions:list` shows `syncTripMember` and `purgeStaleLocations` in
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
