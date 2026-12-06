// AI assistance was used for implementation support.
import type {Database} from "firebase-admin/database";
import type {DocumentReference, Firestore} from "firebase-admin/firestore";

// One-off backfill for syncTripMember: members who joined before the trigger was deployed have no
// tripMembers entry, so the location rules deny them. Not exported as a Cloud Function: it is run
// once by hand with Admin credentials, and running it again changes nothing.

export interface TripMemberKey {
  tripId: string;
  userId: string;
}

export interface TripMemberBackfillReport {
  applied: boolean;
  counts: {
    members: number;
    added: number;
    removed: number;
    unchanged: number;
    skippedConcurrentChange: number;
  };
  members: TripMemberKey[];
  added: TripMemberKey[];
  removed: TripMemberKey[];
  unchanged: TripMemberKey[];
  // Planned changes dropped because the member document appeared or disappeared before the write.
  skippedConcurrentChange: TripMemberKey[];
  invalidTripIds: string[];
  invalidUserIds: TripMemberKey[];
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
 * Brings /tripMembers in line with the trips/{tripId}/members/{userId} documents, as
 * syncTripMember would have if it had seen every write: adds `true` for each member without an
 * entry, and removes entries without a member document together with their location.
 *
 * With `apply: false` nothing is written and the report shows the planned changes. With
 * `apply: true` the report lists the changes that were written.
 */
export async function backfillTripMembers(
  firestore: Firestore,
  rtdb: Database,
  {apply}: {apply: boolean},
): Promise<TripMemberBackfillReport> {
  const members: TripMemberKey[] = [];
  const invalidTripIds = new Set<string>();
  const invalidUserIds: TripMemberKey[] = [];
  const memberIds = new Set<string>();

  const memberDocs = await firestore.collectionGroup("members").get();
  for (const doc of memberDocs.docs) {
    // The collection group also matches "members" collections elsewhere, which the trigger ignores.
    const segments = doc.ref.path.split("/");
    if (segments.length !== 4 || segments[0] !== "trips") continue;
    const key = {tripId: segments[1], userId: segments[3]};
    if (!isValidRtdbKey(key.tripId)) {
      invalidTripIds.add(key.tripId);
    } else if (!isValidRtdbKey(key.userId)) {
      invalidUserIds.push(key);
    } else {
      members.push(key);
      memberIds.add(memberPath(key));
    }
  }

  const entries = await rtdb.ref("tripMembers").get();
  const added = members.filter(({tripId, userId}) => !entries.child(tripId).child(userId).exists());
  const unchanged = members.filter(({tripId, userId}) => entries.child(tripId).child(userId).exists());
  let removed: TripMemberKey[] = [];
  entries.forEach((trip) => {
    trip.forEach((entry) => {
      const key = {tripId: trip.key as string, userId: entry.key as string};
      if (!memberIds.has(memberPath(key))) removed.push(key);
    });
  });

  let addedNow = added;
  const skippedConcurrentChange: TripMemberKey[] = [];
  if (apply && added.length + removed.length > 0) {
    // A member may join or leave between the scan and the write. Re-reading just before writing,
    // as the trigger does, skips those changes. A change between this re-read and the write can
    // still be overwritten, as with two racing trigger runs; running the backfill again fixes it.
    const planned = [...added, ...removed];
    const refs: DocumentReference[] = planned.map((key) => firestore.doc(memberPath(key)));
    const current = await firestore.getAll(...refs);
    const stillValid = (key: TripMemberKey, index: number, shouldExist: boolean) => {
      if (current[index].exists === shouldExist) return true;
      skippedConcurrentChange.push(key);
      return false;
    };
    addedNow = added.filter((key, i) => stillValid(key, i, true));
    removed = removed.filter((key, i) => stillValid(key, added.length + i, false));

    const updates: Record<string, true | null> = {};
    for (const {tripId, userId} of addedNow) {
      updates[`tripMembers/${tripId}/${userId}`] = true;
    }
    for (const {tripId, userId} of removed) {
      updates[`tripMembers/${tripId}/${userId}`] = null;
      updates[`locations/${tripId}/${userId}`] = null;
    }
    if (Object.keys(updates).length > 0) await rtdb.ref().update(updates);
  }

  return {
    applied: apply,
    counts: {
      members: members.length,
      added: addedNow.length,
      removed: removed.length,
      unchanged: unchanged.length,
      skippedConcurrentChange: skippedConcurrentChange.length,
    },
    members,
    added: addedNow,
    removed,
    unchanged,
    skippedConcurrentChange,
    invalidTripIds: [...invalidTripIds],
    invalidUserIds,
  };
}
