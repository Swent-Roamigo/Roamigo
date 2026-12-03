// AI assistance was used for implementation support and code review.
import {createHash, randomBytes} from "node:crypto";
import {
  onCall, HttpsError, type CallableRequest,
} from "firebase-functions/v2/https";
import {FieldPath, getFirestore, Timestamp} from "firebase-admin/firestore";
import {callableOptions, documentId, isDocumentId} from "./callable.js";
import {createNotification, notificationRef} from "./notifications.js";
import {
  addTripMember, ensureProfile, INVITATION_LIFETIME_MS, MAX_MEMBERS,
  requireOwner, userIdOf,
} from "./tripInvitations.js";

const COLLECTION = "directTripInvitations";
const PAGE_SIZE = 20;

function hash(value: string): string {
  return createHash("sha256").update(value, "utf8").digest("hex");
}

function previewName(value: unknown): string | null {
  return typeof value === "string" ? value.trim() || null : null;
}

function invitationId(tripId: string, inviteeId: string): string {
  return hash(JSON.stringify([tripId, inviteeId]));
}

// Mirrors friendshipDocumentId in FriendFirestoreMapping.kt.
function friendshipId(a: string, b: string): string {
  return [hash(a), hash(b)].sort().join("_");
}


function acceptedFriendship(
  data: FirebaseFirestore.DocumentData | undefined,
  a: string, b: string,
): boolean {
  return data?.status === "ACCEPTED" && isDocumentId(data.requestId) &&
    data.createdAt instanceof Timestamp &&
    Array.isArray(data.participantIds) && data.participantIds.length === 2 &&
    data.participantIds.includes(a) && data.participantIds.includes(b) &&
    ((data.senderUserId === a && data.recipientUserId === b) ||
     (data.senderUserId === b && data.recipientUserId === a));
}
function sameFriendshipGeneration(
  invitation: FirebaseFirestore.DocumentData,
  friendship: FirebaseFirestore.DocumentData,
): boolean {
  return invitation.friendshipRequestId === friendship.requestId &&
    invitation.friendshipCreatedAt instanceof Timestamp &&
    friendship.createdAt instanceof Timestamp &&
    invitation.friendshipCreatedAt.isEqual(friendship.createdAt);
}

/**
 * Shared eligibility check for sending, listing and acceptance.
 * Full trips temporarily hide pending invitations until capacity returns.
 * Acceptance checks capacity separately through addTripMember so that it can
 * return the appropriate resource-exhausted error.
 */
function isStillValid(
  invitation: FirebaseFirestore.DocumentData,
  trip: FirebaseFirestore.DocumentData | undefined,
  friendship: FirebaseFirestore.DocumentData | undefined,
  {checkCapacity = true}: {checkCapacity?: boolean} = {},
): boolean {
  return !!trip &&
    trip.ownerId === invitation.inviterUserId &&
    Array.isArray(trip.memberIds) &&
    trip.memberIds.includes(invitation.inviterUserId) &&
    !trip.memberIds.includes(invitation.inviteeUserId) &&
    (!checkCapacity || trip.memberIds.length < MAX_MEMBERS) &&
    acceptedFriendship(
      friendship,
      invitation.inviterUserId,
      invitation.inviteeUserId,
    ) &&
    sameFriendshipGeneration(invitation, friendship!);
}

/** Validates the identity and stored metadata of an invitation generation. */
function isInvitation(
  id: string,
  data: FirebaseFirestore.DocumentData,
): boolean {
  return isDocumentId(data.tripId) &&
    isDocumentId(data.inviterUserId) &&
    isDocumentId(data.inviteeUserId) &&
    isDocumentId(data.requestId) &&
    isDocumentId(data.friendshipRequestId) &&
    data.friendshipCreatedAt instanceof Timestamp &&
    data.inviterUserId !== data.inviteeUserId &&
    id === invitationId(data.tripId, data.inviteeUserId) &&
    data.expirationTime instanceof Timestamp;
}

function isPendingInvitation(
  id: string,
  data: FirebaseFirestore.DocumentData,
  now: Timestamp,
): boolean {
  return isInvitation(id, data) &&
    data.status === "PENDING" &&
    data.respondedAt === null &&
    data.expirationTime.toMillis() > now.toMillis();
}

function isInvitationId(value: unknown): value is string {
  return typeof value === "string" && /^[a-f0-9]{64}$/.test(value);
}

function cursorOf(value: unknown): string | undefined {
  if (value === undefined || value === null) return undefined;

  if (!isInvitationId(value)) {
    throw new HttpsError("invalid-argument", "Invalid page cursor");
  }

  return value;
}

// The cursor follows the last scanned document, not the last visible one.
// Filtered-out invitations must not hide later pages.
async function pendingPage(field: string, value: string, cursor?: string) {
  let query = getFirestore().collection(COLLECTION)
    .where(field, "==", value)
    .where("status", "==", "PENDING")
    .orderBy(FieldPath.documentId())
    .limit(PAGE_SIZE);

  if (cursor) query = query.startAfter(cursor);
  const snapshot = await query.get();

  return {
    docs: snapshot.docs,
    nextCursor: snapshot.size === PAGE_SIZE
      ? snapshot.docs[snapshot.docs.length - 1].id : null,
  };
}

/** Creates one private invitation per trip, recipient and friendship generation. */
export const sendDirectTripInvitation = onCall(callableOptions, async (request) => {
  const senderId = userIdOf(request);
  const tripId = documentId(request.data?.tripId);
  const inviteeId = documentId(request.data?.inviteeUserId);

  if (senderId === inviteeId) {
    throw new HttpsError("invalid-argument", "Cannot invite yourself");
  }

  const db = getFirestore();
  const tripRef = db.doc(`trips/${tripId}`);
  const friendRef = db.doc(`friendships/${friendshipId(senderId, inviteeId)}`);
  const id = invitationId(tripId, inviteeId);
  const inviteRef = db.collection(COLLECTION).doc(id);

  const result = await db.runTransaction(async (tx) => {
    // All reads precede writes; a conflicting change triggers a retry.
    const trip = (await tx.get(tripRef)).data();
    requireOwner(trip, senderId);

    if (trip!.memberIds.includes(inviteeId)) {
      throw new HttpsError("failed-precondition", "Already a trip member");
    }
    if (trip!.memberIds.length >= MAX_MEMBERS) {
      throw new HttpsError("resource-exhausted", "Trip is full");
    }

    const friendship = (await tx.get(friendRef)).data();

    const candidate = {
      inviterUserId: senderId,
      inviteeUserId: inviteeId,
      friendshipRequestId: friendship?.requestId,
      friendshipCreatedAt: friendship?.createdAt,
    };

    if (!isStillValid(candidate, trip, friendship)) {
      throw new HttpsError(
        "permission-denied",
        "Established friendship required",
      );
    }

    const previous = (await tx.get(inviteRef)).data();
    const now = Timestamp.now();

    // Reuse only the current, still-eligible invitation.
    if (previous && isPendingInvitation(id, previous, now) &&
        isStillValid(previous, trip, friendship)) {
      return {
        invitationId: id,
        requestId: previous.requestId,
        expirationTime: previous.expirationTime.toMillis(),
      };
    }

    // A replaced request gets a new generation, so stale responses cannot
    // accidentally act on the replacement in a future accept/decline flow.
    const requestId = randomBytes(16).toString("base64url");
    const expires = Timestamp.fromMillis(
      now.toMillis() + INVITATION_LIFETIME_MS,
    );
    const inviter = (await tx.get(db.doc(`users/${senderId}`))).data();

    tx.set(inviteRef, {
      tripId,
      ...candidate,
      requestId,
      status: "PENDING",
      creationTime: now,
      expirationTime: expires,
      respondedAt: null,
    });
    await createNotification(db, inviteeId, [id, requestId], {
      type: "TRIP_INVITATION_RECEIVED",
      invitationId: id,
      requestId,
      inviterUserId: senderId,
      tripName: previewName(trip!.name),
      inviterName: previewName(inviter?.displayName) ?? previewName(request.auth?.token.name),
    }, tx);

    return {
      invitationId: id,
      requestId,
      expirationTime: expires.toMillis(),
    };
  });

  await ensureProfile(senderId);
  return result;
});

/**
 * Lists usable invitations for the authenticated recipient.
 * A page may be empty while nextCursor is non-null because invalid
 * invitations are filtered after querying. Clients must continue
 * until nextCursor is null.
 */
export const listIncomingDirectTripInvitations = onCall(
  callableOptions,
  async (request) => {
    const recipientId = userIdOf(request);
    const {docs, nextCursor} = await pendingPage(
      "inviteeUserId", recipientId, cursorOf(request.data?.cursor),
    );
    const db = getFirestore();
    const now = Timestamp.now();

    const rows = await Promise.all(docs.map(async (doc) => {
      const data = doc.data();

      if (!isPendingInvitation(doc.id, data, now) ||
          data.inviteeUserId !== recipientId) {
        return null;
      }

      const [trip, friendship] = await Promise.all([
        db.doc(`trips/${data.tripId}`).get(),
        db.doc(`friendships/${friendshipId(data.inviterUserId, recipientId)}`).get(),
      ]);

      const tripData = trip.data();
      const friendData = friendship.data();

      if (!tripData ||
          !isStillValid(data, tripData, friendData) ||
          typeof tripData.name !== "string" ||
          !tripData.name.trim()) {
        return null;
      }

      const profile = (
        await db.doc(`users/${data.inviterUserId}`).get()
      ).data();

      return {
        invitationId: doc.id,
        requestId: data.requestId,
        tripId: data.tripId,
        tripName: tripData.name,
        inviterUserId: data.inviterUserId,
        inviterName: typeof profile?.displayName === "string"
          ? profile.displayName : null,
        expirationTime: data.expirationTime.toMillis(),
      };
    }));

    return {
      invitations: rows.filter((value) => value !== null),
      nextCursor,
    };
  },
);

/**
 * Lists usable invitations sent by the current trip organizer.
 * A page may be empty with a non-null nextCursor; clients must
 * continue pagination until the cursor is null.
 */
export const listSentDirectTripInvitations = onCall(
  callableOptions,
  async (request) => {
    const senderId = userIdOf(request);
    const tripId = documentId(request.data?.tripId);
    const db = getFirestore();

    const trip = (await db.doc(`trips/${tripId}`).get()).data();
    requireOwner(trip, senderId);

    const {docs, nextCursor} = await pendingPage(
      "tripId", tripId, cursorOf(request.data?.cursor),
    );
    const now = Timestamp.now();

    const rows = await Promise.all(docs.map(async (doc) => {
      const data = doc.data();

      if (!isPendingInvitation(doc.id, data, now) ||
          data.tripId !== tripId ||
          data.inviterUserId !== senderId) {
        return null;
      }

      const friend = (
        await db.doc(
          `friendships/${friendshipId(senderId, data.inviteeUserId)}`,
        ).get()
      ).data();

      if (!isStillValid(data, trip, friend)) {
        return null;
      }

      return {
        invitationId: doc.id,
        requestId: data.requestId,
        inviteeUserId: data.inviteeUserId,
        expirationTime: data.expirationTime.toMillis(),
      };
    }));

    return {
      invitations: rows.filter((value) => value !== null),
      nextCursor,
    };
  },
);

type InvitationResponse = "ACCEPTED" | "DECLINED" | "REVOKED";

function invalidInvitation(): HttpsError {
  return new HttpsError("not-found", "This invitation is no longer valid");
}

/**
 * Responds to a specific invitation generation.
 *
 * Acceptance and membership updates are atomic. Declining and revoking
 * never modify membership. Each response marks the corresponding inbox
 * entry read. Repeating a completed action keeps its original response
 * timestamp and cannot affect a replacement invitation.
 */
async function respondToDirectInvitation(
  request: CallableRequest,
  response: InvitationResponse,
): Promise<{tripId: string}> {
  const actorId = userIdOf(request);
  const id = request.data?.invitationId;

  if (!isInvitationId(id)) {
    throw new HttpsError("invalid-argument", "Invalid invitation ID");
  }

  const requestId = documentId(request.data?.requestId);

  const db = getFirestore();
  const inviteRef = db.collection(COLLECTION).doc(id);

  const result = await db.runTransaction(async (tx) => {
    const invitation = (await tx.get(inviteRef)).data();

    if (!invitation ||
        !isInvitation(id, invitation) ||
        invitation.requestId !== requestId) {
      throw invalidInvitation();
    }

    const expectedActor = response === "REVOKED"
      ? invitation.inviterUserId
      : invitation.inviteeUserId;

    if (actorId !== expectedActor) {
      throw new HttpsError(
        "permission-denied",
        "Not allowed to respond to this invitation",
      );
    }

    const tripId: string = invitation.tripId;
    const tripRef = db.doc(`trips/${tripId}`);

    // Declining only dismisses the recipient's own invitation.
    // Acceptance and revocation depend on the current trip state.
    const trip = response === "DECLINED"
      ? undefined
      : (await tx.get(tripRef)).data();

    if (response === "REVOKED") {
      requireOwner(trip, actorId);
    }

    // A completed action may be retried after a lost server response.
    if (invitation.status === response &&
        invitation.respondedAt instanceof Timestamp) {
      if (response === "ACCEPTED" &&
          (!trip ||
            !Array.isArray(trip.memberIds) ||
            !trip.memberIds.includes(actorId))) {
        // A previously accepted invitation must never restore membership.
        throw invalidInvitation();
      }

      return {tripId};
    }

    if (invitation.status !== "PENDING") {
      throw invalidInvitation();
    }

    const friendship = response === "ACCEPTED"
      ? (await tx.get(db.doc(
        `friendships/${friendshipId(
          invitation.inviterUserId,
          invitation.inviteeUserId,
        )}`,
      ))).data()
      : undefined;
    const notification = await tx.get(notificationRef(
      db, invitation.inviteeUserId, "TRIP_INVITATION_RECEIVED", [id, requestId],
    ));

    const now = Timestamp.now();

    if (!isPendingInvitation(id, invitation, now)) {
      throw invalidInvitation();
    }

    if (response === "ACCEPTED") {
      if (!trip ||
          !isStillValid(invitation, trip, friendship, {
            checkCapacity: false,
          })) {
        throw invalidInvitation();
      }

      // Capacity is checked here before any membership writes.
      addTripMember(tx, tripRef, trip, actorId, now);
    }

    tx.update(inviteRef, {
      status: response,
      respondedAt: now,
    });
    if (notification.exists && notification.get("isRead") !== true) {
      tx.update(notification.ref, {isRead: true});
    }

    return {tripId};
  });

  // Profile creation is best-effort, as in the existing public-link flow.
  if (response === "ACCEPTED") {
    await ensureProfile(actorId);
  }

  return result;
}

/** Accepts a current invitation and joins the trip exactly once. */
export const acceptDirectTripInvitation = onCall(
  callableOptions,
  (request) => respondToDirectInvitation(request, "ACCEPTED"),
);

/** Declines a targeted invitation without changing trip membership. */
export const declineDirectTripInvitation = onCall(
  callableOptions,
  (request) => respondToDirectInvitation(request, "DECLINED"),
);

/** Withdraws an invitation issued by the current trip organizer. */
export const revokeDirectTripInvitation = onCall(
  callableOptions,
  (request) => respondToDirectInvitation(request, "REVOKED"),
);
