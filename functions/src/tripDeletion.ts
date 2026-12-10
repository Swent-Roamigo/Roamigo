// AI assistance was used for implementation support.
import {onCall} from "firebase-functions/v2/https";
import {getDatabase} from "firebase-admin/database";
import {getFirestore, Timestamp} from "firebase-admin/firestore";
import {callableOptions, documentId} from "./callable.js";
import {notificationRef} from "./notifications.js";
import {requireOwner, userIdOf} from "./tripInvitations.js";

// Clients can never delete a trip (see firestore.rules): only the owner may, and a client cannot
// remove the trip's sub-collections and invitations in one step.
export const deleteTrip = onCall(callableOptions, async (request) => {
  const userId = userIdOf(request);
  const tripId = documentId(request.data?.tripId);
  const db = getFirestore();
  const tripRef = db.doc(`trips/${tripId}`);

  // Invitations are stopped first, in one transaction with the owner check, so nobody can join
  // the trip while it is being removed.
  await db.runTransaction(async (transaction) => {
    const trip = (await transaction.get(tripRef)).data();
    // Without a trip document there is no owner left to protect: this is a retry, and only what
    // a previous attempt left behind remains to clean up.
    if (!trip) return;
    requireOwner(trip, userId);

    const links = await transaction.get(db.collection("tripInvitations")
      .where("tripId", "==", tripId)
      .where("status", "==", "PENDING"));
    const direct = await transaction.get(db.collection("directTripInvitations")
      .where("tripId", "==", tripId)
      .where("status", "==", "PENDING"));
    const notifications = await Promise.all(direct.docs.map((invitation) =>
      transaction.get(notificationRef(db, invitation.get("inviteeUserId"),
        "TRIP_INVITATION_RECEIVED", [invitation.id, invitation.get("requestId")]))));

    const now = Timestamp.now();
    links.docs.forEach((doc) => transaction.update(doc.ref, {status: "REVOKED"}));
    direct.docs.forEach((doc) =>
      transaction.update(doc.ref, {status: "REVOKED", respondedAt: now}));
    notifications
      .filter((notification) => notification.exists && notification.get("isRead") !== true)
      .forEach((notification) => transaction.update(notification.ref, {isRead: true}));
  });

  // Both steps are idempotent, so they always run: a retry also removes what a part-way failure
  // left behind, since recursiveDelete deletes the trip document even when some of its
  // sub-collection documents could not be deleted.
  await db.recursiveDelete(tripRef);
  await getDatabase().ref().update({
    [`tripMembers/${tripId}`]: null,
    [`locations/${tripId}`]: null,
  });
  return {};
});
