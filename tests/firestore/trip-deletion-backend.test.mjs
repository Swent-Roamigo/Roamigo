// AI assistance was used for implementation support.
// Run with isolated Auth, Firestore, Realtime Database and Functions emulators. Calls the deployed
// deleteTrip callable.
import {test, before} from 'node:test';
import assert from 'node:assert/strict';
import {createHash} from 'node:crypto';
import {db, functionsRequire, rtdb, value, waitForPresent} from './trip-member-helpers.mjs';

const {Timestamp} = functionsRequire('firebase-admin/firestore');
assert.ok(process.env.FIREBASE_AUTH_EMULATOR_HOST);
assert.ok(process.env.VOTE_FUNCTIONS_URL);

let owner, traveller, stranger;
async function account() {
  const response = await fetch(`http://${process.env.FIREBASE_AUTH_EMULATOR_HOST}/identitytoolkit.googleapis.com/v1/accounts:signUp?key=emulator`, {
    method: 'POST', headers: {'Content-Type': 'application/json'}, body: JSON.stringify({returnSecureToken: true}),
  });
  assert.equal(response.status, 200, await response.clone().text());
  const data = await response.json();
  return {uid: data.localId, token: data.idToken};
}
before(async () => { [owner, traveller, stranger] = await Promise.all([account(), account(), account()]); });

async function deleteTrip(tripId, actor) {
  const response = await fetch(`${process.env.VOTE_FUNCTIONS_URL}/deleteTrip`, {
    method: 'POST',
    headers: {'Content-Type': 'application/json', ...(actor ? {Authorization: `Bearer ${actor.token}`} : {})},
    body: JSON.stringify({data: {tripId}}),
  });
  return response.json();
}
function failed(response, status) { assert.equal(response.error?.status, status, JSON.stringify(response)); }

const notificationId = (invitationId, requestId) => createHash('sha256')
  .update(JSON.stringify(['TRIP_INVITATION_RECEIVED', invitationId, requestId])).digest('hex');

// A trip shared by the owner and a traveller, with something in every sub-collection, a pending
// link and direct invitation, and the traveller's shared position.
async function fullTrip() {
  const trip = db.collection('trips').doc();
  const members = [owner.uid, traveller.uid];
  await trip.set({name: 'Lisbon', ownerId: owner.uid, memberIds: members, travelMode: 'GROUP', travelerCount: 3});
  await Promise.all([
    trip.collection('members').doc(owner.uid).set({userId: owner.uid, role: 'OWNER', joinTime: Timestamp.now()}),
    trip.collection('members').doc(traveller.uid).set({userId: traveller.uid, role: 'EDITOR', joinTime: Timestamp.now()}),
    trip.collection('activities').doc('a1').set({name: 'Tram 28'}),
    trip.collection('photos').doc('p1').set({uploadedBy: traveller.uid}),
    trip.collection('votes').doc('v1').collection('ballots').doc(traveller.uid).set({optionId: 'yes'}),
    trip.collection('votes').doc('v1').set({status: 'OPEN'}),
  ]);
  for (const uid of members) await waitForPresent(`tripMembers/${trip.id}/${uid}`);
  await rtdb.ref(`locations/${trip.id}/${traveller.uid}`).set({latitude: 38.7, longitude: -9.1, updatedAt: Date.now()});

  const link = db.collection('tripInvitations').doc();
  await link.set({tripId: trip.id, inviterUserId: owner.uid, status: 'PENDING'});
  const direct = db.collection('directTripInvitations').doc(`direct-${trip.id}`);
  await direct.set({tripId: trip.id, inviterUserId: owner.uid, inviteeUserId: stranger.uid,
    requestId: 'r1', status: 'PENDING', respondedAt: null});
  const notification = db.doc(`users/${stranger.uid}/notifications/${notificationId(direct.id, 'r1')}`);
  await notification.set({type: 'TRIP_INVITATION_RECEIVED', isRead: false});
  return {trip, link, direct, notification};
}

test('the owner deletes the trip, its sub-collections, invitations and live entries', async () => {
  const {trip, link, direct, notification} = await fullTrip();

  const response = await deleteTrip(trip.id, owner);

  assert.deepEqual(response.result, {}, JSON.stringify(response));
  assert.equal((await trip.get()).exists, false);
  assert.deepEqual((await trip.listCollections()).map((collection) => collection.id), []);
  assert.equal((await trip.collection('votes').doc('v1').collection('ballots').get()).size, 0);
  assert.equal((await link.get()).get('status'), 'REVOKED');
  assert.equal((await direct.get()).get('status'), 'REVOKED');
  assert.ok((await direct.get()).get('respondedAt') instanceof Timestamp);
  assert.equal((await notification.get()).get('isRead'), true);
  assert.equal(await value(`tripMembers/${trip.id}`), null);
  assert.equal(await value(`locations/${trip.id}`), null);
});

test('deleting an already deleted trip succeeds', async () => {
  const {trip} = await fullTrip();
  await deleteTrip(trip.id, owner);

  const response = await deleteTrip(trip.id, owner);

  assert.deepEqual(response.result, {}, JSON.stringify(response));
});

// recursiveDelete removes the trip document even when some sub-collection deletes fail, so a
// part-way failure leaves data without a trip. The owner's retry must remove it.
test('a retry removes what a part-way deletion left behind', async () => {
  const trip = db.collection('trips').doc();
  await trip.collection('activities').doc('a1').set({name: 'Tram 28'});
  await trip.collection('votes').doc('v1').collection('ballots').doc(owner.uid).set({optionId: 'yes'});
  await rtdb.ref(`locations/${trip.id}/${owner.uid}`).set({latitude: 38.7, longitude: -9.1, updatedAt: Date.now()});

  const response = await deleteTrip(trip.id, owner);

  assert.deepEqual(response.result, {}, JSON.stringify(response));
  assert.deepEqual((await trip.listCollections()).map((collection) => collection.id), []);
  assert.equal((await trip.collection('votes').doc('v1').collection('ballots').get()).size, 0);
  assert.equal(await value(`locations/${trip.id}`), null);
});

for (const [who, actor, status] of [
  ['a member who is not the owner', () => traveller, 'PERMISSION_DENIED'],
  ['a non-member', () => stranger, 'PERMISSION_DENIED'],
  ['a signed-out caller', () => null, 'UNAUTHENTICATED'],
]) {
  test(`${who} cannot delete the trip, and nothing is removed`, async () => {
    const {trip, link} = await fullTrip();

    failed(await deleteTrip(trip.id, actor()), status);

    assert.equal((await trip.get()).exists, true);
    assert.equal((await trip.collection('activities').get()).size, 1);
    assert.equal((await link.get()).get('status'), 'PENDING');
    assert.equal(await value(`tripMembers/${trip.id}/${traveller.uid}`), true);
  });
}

test('an invalid trip ID is refused', async () => {
  failed(await deleteTrip('a/b', owner), 'INVALID_ARGUMENT');
});
