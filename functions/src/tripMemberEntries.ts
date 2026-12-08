// AI assistance was used for implementation support.

export interface TripMemberKey {
  tripId: string;
  userId: string;
}

// Shared by syncTripMember and the backfill so both write the same per-member nodes: a node added
// here is then created or removed by both.
export function memberEntryUpdates(
  {tripId, userId}: TripMemberKey,
  exists: boolean,
): Record<string, true | null> {
  if (exists) return {[`tripMembers/${tripId}/${userId}`]: true};
  return {
    [`tripMembers/${tripId}/${userId}`]: null,
    [`locations/${tripId}/${userId}`]: null,
  };
}
