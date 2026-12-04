// AI assistance was used for implementation support.
import {createHash} from "node:crypto";
import {FieldValue, getFirestore, type Firestore, type Transaction} from "firebase-admin/firestore";
import {logger} from "firebase-functions";
import {onDocumentCreated} from "firebase-functions/v2/firestore";

type NotificationEvent =
  | {type: "TRIP_VOTE_CREATED"; tripId: string; voteId: string}
  | {
      type: "TRIP_INVITATION_RECEIVED";
      invitationId: string;
      requestId: string;
      inviterUserId: string;
      tripName: string | null;
      inviterName: string | null;
    };

const ALREADY_EXISTS = 6; // gRPC status for a document that already exists.

/** Returns the stable inbox document for this recipient and source event. */
export function notificationRef(
  db: Firestore,
  recipientUserId: string,
  type: NotificationEvent["type"],
  sourceIds: readonly string[],
) {
  const notificationId = createHash("sha256")
    .update(JSON.stringify([type, ...sourceIds]))
    .digest("hex");
  return db.doc(`users/${recipientUserId}/notifications/${notificationId}`);
}

/**
 * Creates one inbox entry per recipient and event. A deterministic ID and a create-only write
 * preserve existing entries when a trigger retries after partial delivery. Callers creating
 * a new source event can also write its notification in the same transaction.
 */
export async function createNotification(
  db: Firestore,
  recipientUserId: string,
  sourceIds: readonly string[],
  event: NotificationEvent,
  transaction?: Transaction,
): Promise<void> {
  const entry = notificationRef(db, recipientUserId, event.type, sourceIds);
  const data = {
    ...event,
    recipientUserId,
    createdAt: FieldValue.serverTimestamp(),
    isRead: false,
  };
  if (transaction) {
    transaction.create(entry, data);
    return;
  }
  try {
    await entry.create(data);
  } catch (error) {
    if ((error as {code?: number} | null)?.code !== ALREADY_EXISTS) throw error;
  }
}

function isIdentifier(value: unknown): value is string {
  return typeof value === "string" && value.trim().length > 0 &&
    !value.includes("/") && value !== "." && value !== "..";
}

export const notifyTripVoteCreated = onDocumentCreated(
  {document: "trips/{tripId}/votes/{voteId}", region: "europe-west1", retry: true},
  async (event) => {
    const {tripId, voteId} = event.params;
    const vote = event.data?.data();
    if (vote?.status !== "OPEN") return;
    if (vote.uid !== voteId || vote.tripId !== tripId || !isIdentifier(vote.createdByUserId)) {
      logger.warn("Skipping invalid trip vote notification", {tripId, voteId});
      return;
    }

    const db = getFirestore();
    const trip = (await db.doc(`trips/${tripId}`).get()).data();
    if (!trip) return;
    const memberIds: unknown = trip.memberIds;
    if (!Array.isArray(memberIds) || !memberIds.every(isIdentifier)) {
      logger.warn("Skipping vote notifications for invalid trip membership", {tripId, voteId});
      return;
    }

    const recipients = [...new Set(memberIds)].filter((userId) => userId !== vote.createdByUserId);
    await Promise.all(recipients.map((userId) =>
      createNotification(db, userId, [tripId, voteId], {type: "TRIP_VOTE_CREATED", tripId, voteId}),
    ));
  },
);
