# Trusted vote resolution

AI assistance was used for implementation support.

`createRevote` and `resolveVoteByOwner` are authenticated callable functions in
`europe-west1`, alongside the existing Functions backend. Android invokes them through
`VoteResolutionServiceFunctions`; no client writes resolution metadata directly.

Both operations read the trip, CLOSED source vote and its ballots in an Admin Firestore
transaction. They calculate tied winners from the actual ballot documents. The owner endpoint
checks authenticated UID against `trip.ownerId` and only accepts a tied option. The revote
endpoint derives the question/options/round/creator/time on the server and atomically creates
the child plus the parent's `nextRoundVoteId`. No ballot counters are persisted. Source content
and ballots are never changed. Repeated requests for the same committed outcome are idempotent;
competing outcomes serialize on the parent document.

Firestore rules deny **all direct client writes** to closed vote resolution/linkage metadata,
and deny linked-round creation by clients. They retain normal vote creation, creator-only
closure and post-close ballot protections. The Admin functions bypass rules, so their membership,
owner, tie and transition checks are the trusted authorization boundary. Rules alone do not
aggregate ballots.

## Trip end policy

There is deliberately **no server calendar cutoff** and no `COMPLETED` status shortcut. Existing
trip/history UI classifies completion using `Trip.isCompletedOn(today, deviceZone)`, independently
of stored status. Android resolution UI honors its read-only argument and that local-date policy;
the repository re-reads the trip from the server and checks the same local-calendar boundary
immediately before invoking the callable. The whole local end date remains writable, including
23/25-hour days. No trip-date migration is needed.

This calendar/read-only policy is client/repository-enforced. An authenticated member calling
an endpoint directly can resolve a *genuine* tie after the app's local end date, subject to the
same owner/tied-option permissions; they cannot resolve a non-tie or replace an existing decision.
Enforcing a shared end boundary on the server would require a separately agreed canonical
exclusive end instant and legacy-trip policy. Do not claim the current backend enforces the
viewer's calendar or navigation read-only state.

## Build, test and release

From the repository root:

```sh
npm ci --prefix functions
npm run build --prefix functions
VOTE_FUNCTIONS_URL=http://127.0.0.1:5001/demo-roamigo/europe-west1 \
  firebase emulators:exec --only auth,firestore,functions,database --project demo-roamigo \
  'node --test tests/firestore/*.test.mjs'
```

The tests use actual callable HTTP requests with Auth-emulator ID tokens, real Admin transactions,
and separate direct-client Firestore rule checks. They require no production service or credentials.
Use an isolated Firebase config/ports if the default emulator ports are occupied.

Deploy the two callable functions and the restrictive Firestore rules before releasing the
Android client. With restrictive rules but missing callables, resolution fails closed; there is
no direct-write fallback. Deployment is not performed by these tests. If any earlier permissive
resolution rules were deployed, audit historical resolution/linkage metadata before trusting it;
tightening rules does not retroactively validate old writes.

# Trip invitations

AI assistance was used for implementation support.

`createTripInvitation`, `previewTripInvitation`, `acceptTripInvitation` and
`revokeTripInvitations` are authenticated callable functions in `europe-west1`
(`functions/src/tripInvitations.ts`). They are the only way to join a trip: clients cannot edit
`memberIds` or create another user's member document, and cannot read `tripInvitations` at all.

- `createTripInvitation({tripId})` requires the trip owner. It returns a link token that expires
  after 7 days. Asking again returns the same token while it is valid.
- `previewTripInvitation({token})` returns the trip name, the inviter's name and whether the caller
  is already a member, so the join screen can be shown before the trip becomes readable.
- `acceptTripInvitation({token})` adds the caller to `memberIds` and creates their `EDITOR` member
  document in one transaction (which also triggers `syncTripMember`). It is idempotent for an
  existing member and refuses a trip that already has 10 members.
- Both `createTripInvitation` and `acceptTripInvitation` create the caller's `users/<uid>` profile
  from their Firebase account when it is missing, so other members never see them as an unknown
  traveller. An existing profile is never changed, an account without a name gets none, and a
  failure there never fails the call.
- `revokeTripInvitations({tripId})` requires the trip owner and revokes every pending link.

An unknown, revoked or expired token gives the same `not-found` answer, so tokens cannot be
probed. The token is the invitation ID: 16 random bytes, URL-safe base64.

The whole feature (flow, data, deploy steps, testing with two emulators) is described in
[`docs/trip-invitations.md`](../docs/trip-invitations.md).

The Android side is `TripInvitationService` (calls these functions) with the invite sheet and the join screen. Run `npm --prefix functions run test:emulator` to exercise the functions on the Auth, Firestore and Functions emulators (`tests/firestore/trip-invitations-backend.test.mjs`, which CI also runs). Push notifications are not covered.

# Location sharing

`syncTripMember` and `purgeStaleLocations` keep the Realtime Database copy of trip membership and
the shared positions up to date. Why they exist, how to deploy them, and how to run the one-off
`backfill:trip-members` script for members who joined before the trigger was deployed are described
in [`docs/location-sharing-backend.md`](../docs/location-sharing-backend.md).

# Trip deletion

`deleteTrip({tripId})` (`functions/src/tripDeletion.ts`) is an authenticated callable in
`europe-west1` that requires the trip owner. In one transaction with the owner check it revokes the
trip's pending link and direct invitations and marks their unread invitation notifications as read,
so nobody can join while the trip is removed. It then deletes the trip with every sub-collection
(`members`, `activities`, `photos`, `votes` and their `ballots`), then removes the trip's
`tripMembers` and `locations` entries in the Realtime Database. Both steps always run, even when the
trip document is already gone: `recursiveDelete` deletes the trip document even when some
sub-collection deletes fail, so a retry must still remove what a part-way failure left behind. A
retry, or a lost answer, therefore succeeds and leaves nothing behind.

The Android side is `TripDeletionService`, used by the Members screen. The emulator test is
`tests/firestore/trip-deletion-backend.test.mjs`. Deploy with
`firebase deploy --only functions:deleteTrip`.
