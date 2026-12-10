// AI assistance was used for implementation support.
import type {Database} from "firebase-admin/database";
import type {Firestore} from "firebase-admin/firestore";
import {memberEntryUpdates, type TripMemberKey} from "./tripMemberEntries.js";

export type {TripMemberKey} from "./tripMemberEntries.js";

// One-off backfill for syncTripMember: members who joined before the trigger was deployed have no
// tripMembers entry, so the location rules deny them. Not exported as a Cloud Function: it is run
// once by hand with Admin credentials, and running it again changes nothing.

export interface TripMemberBackfillPlan {
  members: TripMemberKey[];
  toAdd: TripMemberKey[];
  toRemove: TripMemberKey[];
  unchanged: TripMemberKey[];
  invalidTripIds: string[];
  invalidUserIds: TripMemberKey[];
  // Report only: these never change toAdd, toRemove or what applyBackfill writes.
  memberIdsWithoutDocument: TripMemberKey[];
  documentsNotInMemberIds: TripMemberKey[];
}

export interface TripMemberBackfillResult {
  added: TripMemberKey[];
  removed: TripMemberKey[];
  // Planned changes dropped because the member document appeared or disappeared before the write.
  skippedConcurrentChange: TripMemberKey[];
}

// Realtime Database keys may not be empty, contain . $ # [ ] / or control characters, or exceed
// 768 bytes. Firestore document IDs allow most of these, so a member could have no valid entry.
function isValidRtdbKey(key: string): boolean {
  return key.length > 0 &&
    Buffer.byteLength(key, "utf8") <= 768 &&
    !/[.$#[\]/\u0000-\u001F\u007F]/.test(key);
}

const memberPath = ({tripId, userId}: TripMemberKey) => `trips/${tripId}/members/${userId}`;

/**
 * Compares the trips/{tripId}/members/{userId} documents with /tripMembers and returns the
 * changes that would bring /tripMembers in line, as syncTripMember would have if it had seen every
 * write: `toAdd` lists members without an entry, `toRemove` lists entries without a member
 * document. Members whose trip or user ID is not a valid Realtime Database key are listed apart.
 * Also lists, for the team to check, where a trip's `memberIds` and its member documents disagree.
 * Never writes.
 */
export async function planBackfill(
  firestore: Firestore,
  rtdb: Database,
): Promise<TripMemberBackfillPlan> {
  const members: TripMemberKey[] = [];
  const invalidTripIds = new Set<string>();
  const invalidUserIds: TripMemberKey[] = [];
  // Includes documents with invalid keys: they still exist for the memberIds comparison, and no
  // /tripMembers entry can have their path, so toRemove is unaffected.
  const memberPaths = new Set<string>();
  const memberDocKeys: TripMemberKey[] = [];

  const memberDocs = await firestore.collectionGroup("members").get();
  for (const doc of memberDocs.docs) {
    // The collection group also matches "members" collections elsewhere, which the trigger ignores.
    const segments = doc.ref.path.split("/");
    if (segments.length !== 4 || segments[0] !== "trips") continue;
    const key = {tripId: segments[1], userId: segments[3]};
    memberPaths.add(memberPath(key));
    memberDocKeys.push(key);
    if (!isValidRtdbKey(key.tripId)) {
      invalidTripIds.add(key.tripId);
    } else if (!isValidRtdbKey(key.userId)) {
      invalidUserIds.push(key);
    } else {
      members.push(key);
    }
  }

  const entries = await rtdb.ref("tripMembers").get();
  const hasEntry = ({tripId, userId}: TripMemberKey) => entries.child(tripId).child(userId).exists();
  const toRemove: TripMemberKey[] = [];
  entries.forEach((trip) => {
    trip.forEach((entry) => {
      const key = {tripId: trip.key as string, userId: entry.key as string};
      if (!memberPaths.has(memberPath(key))) toRemove.push(key);
    });
  });

  // The rules decide membership from the trip's memberIds, while the /tripMembers entries follow
  // the member documents, as syncTripMember does. Trip creation and invitations write both, but
  // a hand-edited trip or a leftover member document (see tripInvitations.addTripMember) can make
  // them disagree in either direction, so both are listed and left to the team.
  const trips = await firestore.collection("trips").select("memberIds").get();
  const tripMemberIds = new Map<string, Set<string>>();
  const memberIdsWithoutDocument: TripMemberKey[] = [];
  for (const trip of trips.docs) {
    const ids = trip.get("memberIds");
    const userIds = Array.isArray(ids) ?
      ids.filter((id): id is string => typeof id === "string") :
      [];
    tripMemberIds.set(trip.id, new Set(userIds));
    for (const userId of userIds) {
      const key = {tripId: trip.id, userId};
      if (!memberPaths.has(memberPath(key))) memberIdsWithoutDocument.push(key);
    }
  }
  const documentsNotInMemberIds = memberDocKeys.filter(
    ({tripId, userId}) => !tripMemberIds.get(tripId)?.has(userId),
  );

  return {
    members,
    toAdd: members.filter((key) => !hasEntry(key)),
    toRemove,
    unchanged: members.filter(hasEntry),
    invalidTripIds: [...invalidTripIds],
    invalidUserIds,
    memberIdsWithoutDocument,
    documentsNotInMemberIds,
  };
}

/**
 * Writes the changes of a plan from {@link planBackfill} in one Realtime Database update: adds
 * `true` for each member of `plan.toAdd`, and removes each entry of `plan.toRemove` together with
 * its location. Changes whose member document appeared or disappeared since the scan are skipped
 * and listed in `skippedConcurrentChange`.
 */
export async function applyBackfill(
  firestore: Firestore,
  rtdb: Database,
  plan: TripMemberBackfillPlan,
): Promise<TripMemberBackfillResult> {
  const planned = [
    ...plan.toAdd.map((key) => ({key, exists: true})),
    ...plan.toRemove.map((key) => ({key, exists: false})),
  ];
  if (planned.length === 0) return {added: [], removed: [], skippedConcurrentChange: []};

  // A member may join or leave between the scan and the write. Re-reading just before writing,
  // as the trigger does, skips those changes. A change between this re-read and the write can
  // still be overwritten, as with two racing trigger runs; running the backfill again fixes it.
  const current = await firestore.getAll(...planned.map(({key}) => firestore.doc(memberPath(key))));
  const writes = planned.filter(({exists}, i) => current[i].exists === exists);
  const skipped = planned.filter(({exists}, i) => current[i].exists !== exists);

  const updates = Object.assign(
    {}, ...writes.map(({key, exists}) => memberEntryUpdates(key, exists)),
  );
  if (writes.length > 0) await rtdb.ref().update(updates);

  return {
    added: writes.filter(({exists}) => exists).map(({key}) => key),
    removed: writes.filter(({exists}) => !exists).map(({key}) => key),
    skippedConcurrentChange: skipped.map(({key}) => key),
  };
}
