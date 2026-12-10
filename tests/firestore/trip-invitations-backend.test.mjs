// Run with isolated Auth, Firestore and Functions emulators. Calls the deployed callable handlers.
import {test, before} from 'node:test';
import assert from 'node:assert/strict';
import {createRequire} from 'node:module';
import {createHash} from 'node:crypto';
const require = createRequire(new URL('../../functions/package.json', import.meta.url));
const {initializeApp} = require('firebase-admin/app');
const {getFirestore, Timestamp} = require('firebase-admin/firestore');
assert.ok(process.env.FIRESTORE_EMULATOR_HOST);
assert.ok(process.env.FIREBASE_AUTH_EMULATOR_HOST);
assert.ok(process.env.VOTE_FUNCTIONS_URL);
initializeApp({projectId: 'demo-roamigo'});
const db = getFirestore();
let owner, guest, other;
async function account(profile = {}) {
  const response = await fetch(`http://${process.env.FIREBASE_AUTH_EMULATOR_HOST}/identitytoolkit.googleapis.com/v1/accounts:signUp?key=emulator`, {
    method: 'POST', headers: {'Content-Type': 'application/json'}, body: JSON.stringify({...profile, returnSecureToken: true}),
  });
  assert.equal(response.status, 200, await response.clone().text());
  const data = await response.json();
  return {uid: data.localId, token: data.idToken};
}
before(async () => { [owner, guest, other] = await Promise.all(Array.from({length: 3}, () => account())); });
async function call(name, data, actor = guest) {
  const response = await fetch(`${process.env.VOTE_FUNCTIONS_URL}/${name}`, {
    method: 'POST', headers: {'Content-Type': 'application/json', ...(actor ? {Authorization: `Bearer ${actor.token}`} : {})},
    body: JSON.stringify({data}),
  });
  return response.json();
}
// A trip the owner is the only member of, with the owner's own member document.
async function trip(extra = {}, organizer = owner) {
  const ref = db.collection('trips').doc();
  await ref.set({name: 'Lisbon', ownerId: organizer.uid, memberIds: [organizer.uid], travelMode: 'GROUP', travelerCount: 3, ...extra});
  await ref.collection('members').doc(organizer.uid).set({userId: organizer.uid, role: 'OWNER', joinTime: Timestamp.now()});
  return ref;
}
async function link(ref, actor = owner) {
  const response = await call('createTripInvitation', {tripId: ref.id}, actor);
  assert.equal(typeof response.result?.token, 'string', JSON.stringify(response));
  return response.result.token;
}
function failed(response, status) { assert.equal(response.error?.status, status, JSON.stringify(response)); }
function succeeded(response) { assert.ok(response.result, JSON.stringify(response)); return response.result; }

function directHash(s) {
  return createHash('sha256').update(s, 'utf8').digest('hex');
}

function directFriendId(a, b) {
  return [directHash(a), directHash(b)].sort().join('_');
}

function directDocId(tripId, userId) {
  return directHash(JSON.stringify([tripId, userId]));
}

async function seedAcceptedFriend(
  recipient,
  requestId = `friend-${recipient.uid}`,
  createdAtMillis = 1000,
) {
  const ref = db.doc(
    `friendships/${directFriendId(owner.uid, recipient.uid)}`
  );

  await ref.set({
    requestId,
    senderUserId: owner.uid,
    recipientUserId: recipient.uid,
    participantIds: [owner.uid, recipient.uid],
    status: 'ACCEPTED',
    createdAt: Timestamp.fromMillis(createdAtMillis),
    respondedAt: Timestamp.fromMillis(createdAtMillis + 1000),
  });
  return ref;
}

async function sendDirect(ref, recipient, sender = owner) {
  return succeeded(await call('sendDirectTripInvitation', {
    tripId: ref.id,
    inviteeUserId: recipient.uid,
  }, sender));
}

async function incomingFor(user, cursor) {
  return succeeded(await call(
    'listIncomingDirectTripInvitations',
    cursor ? {cursor} : {},
    user,
  ));
}

function respondDirect(action, invitation, actor) {
  return call(`${action}DirectTripInvitation`, {
    invitationId: invitation.invitationId,
    requestId: invitation.requestId,
  }, actor);
}

function directInvitationNotification(recipient, invitation) {
  const notificationId = directHash(JSON.stringify([
    'TRIP_INVITATION_RECEIVED', invitation.invitationId, invitation.requestId,
  ]));
  return db.doc(`users/${recipient.uid}/notifications/${notificationId}`);
}

function directInvitationInbox(user) {
  return db.collection(`users/${user.uid}/notifications`)
    .where('type', '==', 'TRIP_INVITATION_RECEIVED');
}

async function directFixture(extra = {}) {
  const ref = await trip(extra);
  const recipient = await account();
  const friendship = await seedAcceptedFriend(recipient);
  const invitation = await sendDirect(ref, recipient);
  const doc = db.doc(`directTripInvitations/${invitation.invitationId}`);

  return {ref, recipient, friendship, invitation, doc};
}

async function assertMembership(ref, recipient, expected) {
  const data = (await ref.get()).data();
  const member = await ref.collection('members').doc(recipient.uid).get();

  assert.equal(
    data.memberIds.filter(id => id === recipient.uid).length,
    expected ? 1 : 0,
  );
  assert.equal(member.exists, expected);

  if (expected) {
    assert.equal(member.get('userId'), recipient.uid);
    assert.equal(member.get('role'), 'EDITOR');
  }
}

async function assertNotListed(ref, recipient, invitation) {
  const incoming = await incomingFor(recipient);
  const outgoing = succeeded(await call('listSentDirectTripInvitations', {
    tripId: ref.id,
  }, owner));

  for (const page of [incoming, outgoing]) {
    assert.ok(!page.invitations.some(i =>
      i.invitationId === invitation.invitationId));
  }
}

test('only the trip owner can create a link, and only when signed in', async () => {
  const ref = await trip();
  failed(await call('createTripInvitation', {tripId: ref.id}, null), 'UNAUTHENTICATED');
  failed(await call('createTripInvitation', {tripId: ref.id}, guest), 'PERMISSION_DENIED');
  failed(await call('createTripInvitation', {tripId: 'missing'}, owner), 'NOT_FOUND');
  assert.ok((await link(ref)).length >= 16);
});

test('asking again returns the same link, even for concurrent calls', async () => {
  const ref = await trip();
  const token = await link(ref);
  assert.equal(await link(ref), token);

  const other = await trip();
  const burst = await Promise.all(Array.from({length: 5}, () => call('createTripInvitation', {tripId: other.id}, owner)));
  const tokens = new Set(burst.map(response => response.result?.token));
  assert.equal(tokens.size, 1, JSON.stringify(burst));
  assert.ok(!tokens.has(undefined), JSON.stringify(burst));
  const pending = await db.collection('tripInvitations').where('tripId', '==', other.id).where('status', '==', 'PENDING').get();
  assert.equal(pending.size, 1);
});

test('an expired link is marked EXPIRED, refused, and replaced by a new one', async () => {
  const ref = await trip();
  const expired = await link(ref);
  await db.doc(`tripInvitations/${expired}`).update({expirationTime: Timestamp.fromMillis(Date.now() - 1000)});
  failed(await call('acceptTripInvitation', {token: expired}, other), 'NOT_FOUND');

  const fresh = await link(ref);
  assert.notEqual(fresh, expired);
  assert.equal((await db.doc(`tripInvitations/${expired}`).get()).data().status, 'EXPIRED');
});

test('the preview shows the trip and the inviter, and says nothing for an unknown token', async () => {
  const ref = await trip();
  await db.doc(`users/${owner.uid}`).set({displayName: 'Olivia'});
  const token = await link(ref);

  const preview = succeeded(await call('previewTripInvitation', {token}));
  assert.deepEqual([preview.tripName, preview.inviterName, preview.alreadyMember], ['Lisbon', 'Olivia', false]);
  failed(await call('previewTripInvitation', {token: 'does-not-exist-123456'}), 'NOT_FOUND');
  assert.equal(succeeded(await call('previewTripInvitation', {token}, owner)).alreadyMember, true);
});

test('joining adds the member once, as an editor', async () => {
  const ref = await trip();
  const token = await link(ref);

  assert.equal(succeeded(await call('acceptTripInvitation', {token})).tripId, ref.id);
  assert.equal(succeeded(await call('acceptTripInvitation', {token})).tripId, ref.id);

  const data = (await ref.get()).data();
  assert.equal(data.memberIds.filter(id => id === guest.uid).length, 1);
  assert.equal((await ref.collection('members').doc(guest.uid).get()).data().role, 'EDITOR');
});

test('a solo trip that gains a member becomes a group trip, and a group trip keeps its planned count', async () => {
  const solo = await trip({travelMode: 'SOLO', travelerCount: 1});
  succeeded(await call('acceptTripInvitation', {token: await link(solo)}));
  const soloData = (await solo.get()).data();
  assert.deepEqual([soloData.travelMode, soloData.travelerCount], ['GROUP', 2]);

  const group = await trip({travelerCount: 5});
  succeeded(await call('acceptTripInvitation', {token: await link(group)}));
  const groupData = (await group.get()).data();
  assert.deepEqual([groupData.travelMode, groupData.travelerCount], ['GROUP', 5]);
});

test('a full trip refuses another member', async () => {
  const ref = await trip();
  const token = await link(ref);
  await ref.update({memberIds: Array.from({length: 10}, (_, index) => `member${index}`)});
  failed(await call('acceptTripInvitation', {token}, other), 'RESOURCE_EXHAUSTED');
});

test('a leftover member document does not block joining', async () => {
  const ref = await trip();
  await ref.collection('members').doc(guest.uid).set({userId: guest.uid, role: 'EDITOR', joinTime: Timestamp.fromMillis(1)});
  const response = await call('acceptTripInvitation', {token: await link(ref)});
  assert.equal(succeeded(response).tripId, ref.id);
  assert.ok((await ref.get()).data().memberIds.includes(guest.uid));
});

test('a link of a former owner is refused and shows no preview', async () => {
  const ref = await trip();
  const token = await link(ref);
  await ref.update({ownerId: other.uid, memberIds: [other.uid]});

  failed(await call('acceptTripInvitation', {token}), 'NOT_FOUND');
  failed(await call('previewTripInvitation', {token}), 'NOT_FOUND');
  assert.ok(!(await ref.get()).data().memberIds.includes(guest.uid));
});

test('only the owner can revoke, and a revoked link stays dead', async () => {
  const ref = await trip();
  const token = await link(ref);
  failed(await call('revokeTripInvitations', {tripId: ref.id}, guest), 'PERMISSION_DENIED');
  assert.equal(succeeded(await call('revokeTripInvitations', {tripId: ref.id}, owner)).revoked, 1);

  failed(await call('previewTripInvitation', {token}), 'NOT_FOUND');
  failed(await call('acceptTripInvitation', {token}, other), 'NOT_FOUND');
  assert.ok(!(await ref.get()).data().memberIds.includes(other.uid));
  assert.notEqual(await link(ref), token);
});

// A trip of the owner with the guest and another person on it.
async function tripWithTwoGuests(extra = {}) {
  const ref = await trip({memberIds: [owner.uid, guest.uid, other.uid], travelerCount: 3, ...extra});
  for (const member of [guest, other]) {
    await ref.collection('members').doc(member.uid).set({userId: member.uid, role: 'EDITOR', joinTime: Timestamp.now()});
  }
  return ref;
}

test('only the owner can remove a member, and nobody else can', async () => {
  const ref = await tripWithTwoGuests();

  failed(await call('removeTripMember', {tripId: ref.id, memberId: other.uid}, guest), 'PERMISSION_DENIED');
  failed(await call('removeTripMember', {tripId: ref.id, memberId: other.uid}, null), 'UNAUTHENTICATED');
  assert.ok((await ref.get()).data().memberIds.includes(other.uid));

  assert.equal(succeeded(await call('removeTripMember', {tripId: ref.id, memberId: other.uid}, owner)).removed, true);
});

test('removing a member drops them from the trip and its members, and keeps the group consistent', async () => {
  const ref = await tripWithTwoGuests();
  succeeded(await call('removeTripMember', {tripId: ref.id, memberId: other.uid}, owner));

  const data = (await ref.get()).data();
  assert.deepEqual(data.memberIds.sort(), [owner.uid, guest.uid].sort());
  assert.deepEqual([data.travelMode, data.travelerCount], ['GROUP', 3]);
  assert.equal((await ref.collection('members').doc(other.uid).get()).exists, false);
  assert.equal((await ref.collection('members').doc(guest.uid).get()).exists, true);
});

test('the last guest leaving keeps the group the organiser planned', async () => {
  const ref = await trip();
  succeeded(await call('acceptTripInvitation', {token: await link(ref)}));
  succeeded(await call('removeTripMember', {tripId: ref.id, memberId: guest.uid}, owner));

  const data = (await ref.get()).data();
  assert.deepEqual(data.memberIds, [owner.uid]);
  assert.deepEqual([data.travelMode, data.travelerCount], ['GROUP', 3]);
});

test('a removed member cannot rejoin through a friend invitation they never answered', async () => {
  const ref = await trip();
  const friend = await account();
  await seedAcceptedFriend(friend);
  const invitation = await sendDirect(ref, friend);
  succeeded(await call('acceptTripInvitation', {token: await link(ref)}, friend));
  succeeded(await call('removeTripMember', {tripId: ref.id, memberId: friend.uid}, owner));

  assert.equal((await db.doc(`directTripInvitations/${invitation.invitationId}`).get()).data().status, 'REVOKED');
  failed(await respondDirect('accept', invitation, friend), 'NOT_FOUND');
  assert.ok(!(await ref.get()).data().memberIds.includes(friend.uid));
});

test('the organiser cannot be removed, not even by themselves', async () => {
  const ref = await tripWithTwoGuests();

  failed(await call('removeTripMember', {tripId: ref.id, memberId: owner.uid}, owner), 'FAILED_PRECONDITION');
  assert.ok((await ref.get()).data().memberIds.includes(owner.uid));
});

test('removing someone who is already gone succeeds, so a retry is safe', async () => {
  const ref = await tripWithTwoGuests();
  succeeded(await call('removeTripMember', {tripId: ref.id, memberId: other.uid}, owner));

  assert.equal(succeeded(await call('removeTripMember', {tripId: ref.id, memberId: other.uid}, owner)).removed, false);
  assert.equal((await ref.get()).data().memberIds.length, 2);
});

test('a removed member stays off the member list, keeps their votes, and cannot rejoin with the old link', async () => {
  const ref = await tripWithTwoGuests();
  const oldToken = await link(ref);
  await ref.collection('votes').doc('v1').set({createdBy: other.uid});
  succeeded(await call('removeTripMember', {tripId: ref.id, memberId: other.uid}, owner));

  assert.equal((await ref.collection('votes').doc('v1').get()).exists, true);
  assert.ok(!(await ref.get()).data().memberIds.includes(other.uid));
  failed(await call('acceptTripInvitation', {token: oldToken}, other), 'NOT_FOUND');
  assert.ok(!(await ref.get()).data().memberIds.includes(other.uid));

  const freshToken = await link(ref);
  assert.notEqual(freshToken, oldToken);
  succeeded(await call('acceptTripInvitation', {token: freshToken}, other));
  assert.ok((await ref.get()).data().memberIds.includes(other.uid));
});

test('a leftover member document is deleted even when the person is not listed any more', async () => {
  const ref = await trip();
  await ref.collection('members').doc(other.uid).set({userId: other.uid, role: 'EDITOR', joinTime: Timestamp.now()});

  assert.equal(succeeded(await call('removeTripMember', {tripId: ref.id, memberId: other.uid}, owner)).removed, false);
  assert.equal((await ref.collection('members').doc(other.uid).get()).exists, false);
});

test('removing a member keeps the planned traveller count the organiser chose', async () => {
  const ref = await tripWithTwoGuests({travelerCount: 6});
  succeeded(await call('removeTripMember', {tripId: ref.id, memberId: other.uid}, owner));

  assert.equal((await ref.get()).data().travelerCount, 6);
});

test('direct creation authorizes only the owner and accepted friends', async () => {
  const ref = await trip();
  const recipient = await account();
  const data = {tripId: ref.id, inviteeUserId: recipient.uid};

  failed(
    await call('sendDirectTripInvitation', data, null),
    'UNAUTHENTICATED',
  );
  failed(
    await call('sendDirectTripInvitation', data, guest),
    'PERMISSION_DENIED',
  );
  failed(
    await call('sendDirectTripInvitation', data, owner),
    'PERMISSION_DENIED',
  );
  failed(
    await call('sendDirectTripInvitation', {
      tripId: ref.id,
      inviteeUserId: owner.uid,
    }, owner),
    'INVALID_ARGUMENT',
  );

  await seedAcceptedFriend(recipient);
  assert.ok((await sendDirect(ref, recipient)).requestId);
});

test('concurrent sends are idempotent and keep expiry unchanged', async () => {
  const ref = await trip();
  const recipient = await account();
  await seedAcceptedFriend(recipient);

  const attempts = await Promise.all(
    Array.from({length: 5}, () =>
      call('sendDirectTripInvitation', {
        tripId: ref.id,
        inviteeUserId: recipient.uid,
      }, owner)
    )
  );

  const results = attempts.map(succeeded);

  assert.equal(
    new Set(results.map(r => r.requestId)).size,
    1,
  );
  assert.equal(
    new Set(results.map(r => r.expirationTime)).size,
    1,
  );
  assert.deepEqual(await sendDirect(ref, recipient), results[0]);

  const docs = await db.collection('directTripInvitations')
    .where('tripId', '==', ref.id)
    .get();

  assert.equal(docs.size, 1);
});

test('direct invitation inbox stays empty when the recipient is not a friend', async () => {
  const ref = await trip();
  const recipient = await account();

  await link(ref);
  failed(await call('sendDirectTripInvitation', {
    tripId: ref.id, inviteeUserId: recipient.uid,
  }, owner), 'PERMISSION_DENIED');
  assert.equal((await directInvitationInbox(recipient).get()).size, 0);
});

test('concurrent direct invitation sends create a single unread inbox entry', async () => {
  const ref = await trip();
  const recipient = await account();

  await seedAcceptedFriend(recipient);
  await db.doc(`users/${owner.uid}`).set({displayName: 'Olivia'});
  const [sent, concurrentSend] = await Promise.all([
    sendDirect(ref, recipient), sendDirect(ref, recipient),
  ]);
  assert.deepEqual(concurrentSend, sent);

  const entries = await directInvitationInbox(recipient).get();
  assert.equal(entries.size, 1);
  const [entry] = entries.docs;
  const createdAt = entry.get('createdAt');
  assert.ok(createdAt instanceof Timestamp);
  assert.deepEqual(entry.data(), {
    type: 'TRIP_INVITATION_RECEIVED',
    invitationId: sent.invitationId,
    requestId: sent.requestId,
    inviterUserId: owner.uid,
    tripName: 'Lisbon',
    inviterName: 'Olivia',
    recipientUserId: recipient.uid,
    createdAt,
    isRead: false,
  });
});

test('only the direct invitation recipient can read the inbox entry', async () => {
  const {recipient, invitation} = await directFixture();
  const outsider = await account();
  const entry = directInvitationNotification(recipient, invitation);

  const notificationUrl = `http://${process.env.FIRESTORE_EMULATOR_HOST}/v1/projects/demo-roamigo/databases/(default)/documents/${entry.path}`;
  for (const [account, status] of [[recipient, 200], [outsider, 403], [owner, 403]]) {
    const response = await fetch(notificationUrl, {
      headers: {Authorization: `Bearer ${account.token}`},
    });
    assert.equal(response.status, status, await response.text());
  }

  for (const user of [owner, outsider]) {
    const inbox = directInvitationInbox(user).where('invitationId', '==', invitation.invitationId);
    assert.equal((await inbox.get()).size, 0);
  }
});

test('retrying a direct invitation preserves its read inbox entry', async () => {
  const {ref, recipient, invitation} = await directFixture();
  const entry = directInvitationNotification(recipient, invitation);
  const original = (await entry.get()).data();
  await entry.update({isRead: true});

  assert.deepEqual(await sendDirect(ref, recipient), invitation);
  assert.equal((await directInvitationInbox(recipient).get()).size, 1);
  assert.deepEqual((await entry.get()).data(), {...original, isRead: true});
});

test('replacing an expired direct invitation adds a new unread inbox entry', async () => {
  const {ref, recipient, invitation, doc} = await directFixture();
  const original = directInvitationNotification(recipient, invitation);
  await original.update({isRead: true});
  await doc.update({
    expirationTime: Timestamp.fromMillis(Date.now() - 1000),
  });

  const replacement = await sendDirect(ref, recipient);
  assert.equal(replacement.invitationId, invitation.invitationId);
  assert.notEqual(replacement.requestId, invitation.requestId);
  assert.equal((await directInvitationInbox(recipient).get()).size, 2);
  assert.equal((await original.get()).get('isRead'), true);
  const newEntry = directInvitationNotification(recipient, replacement);
  assert.equal((await newEntry.get()).get('isRead'), false);
});

test('direct invitation previews use the Roamigo profile name and omit the auth name', async () => {
  const authName = 'Private account name';
  const inviter = await account({
    email: 'named-inviter@example.test',
    password: 'emulator-test-password',
    displayName: authName,
  });
  const claims = JSON.parse(Buffer.from(inviter.token.split('.')[1], 'base64url').toString('utf8'));
  assert.equal(claims.name, authName);

  // The existing friend fixture links the new inviter to the original owner, our recipient here.
  await seedAcceptedFriend(inviter);
  const profile = db.doc(`users/${inviter.uid}`);
  assert.equal((await profile.get()).exists, false);
  for (const [displayName, expected] of [
    [null, null],
    ['  ', null],
    ['  Olivia  ', 'Olivia'],
  ]) {
    if (displayName !== null) await profile.set({displayName});
    const ref = await trip({}, inviter);
    const invitation = await sendDirect(ref, owner, inviter);
    const entry = await directInvitationNotification(owner, invitation).get();
    assert.equal(entry.get('inviterName'), expected);
  }
});

test('recipient-only and owner-only listing preserves trip privacy', async () => {
  const ref = await trip();
  const recipient = await account();
  const outsider = await account();

  await seedAcceptedFriend(recipient);
  const sent = await sendDirect(ref, recipient);

  const visible = await incomingFor(recipient);
  assert.equal(
    visible.invitations.find(
      i => i.invitationId === sent.invitationId
    ).tripId,
    ref.id,
  );

  const outsiderRows = await incomingFor(outsider);
  assert.ok(
    !outsiderRows.invitations.some(
      i => i.invitationId === sent.invitationId
    )
  );

  // The backend must ignore a userId supplied by another caller.
  const forged = succeeded(await call(
    'listIncomingDirectTripInvitations',
    {inviteeUserId: recipient.uid},
    outsider,
  ));
  assert.ok(
    !forged.invitations.some(
      i => i.invitationId === sent.invitationId
    )
  );

  failed(
    await call('listIncomingDirectTripInvitations', {}, null),
    'UNAUTHENTICATED',
  );
  failed(
    await call(
      'listSentDirectTripInvitations',
      {tripId: ref.id},
      recipient,
    ),
    'PERMISSION_DENIED',
  );

  const ownerRows = succeeded(await call(
    'listSentDirectTripInvitations',
    {tripId: ref.id},
    owner,
  ));

  assert.equal(
    ownerRows.invitations.find(
      i => i.invitationId === sent.invitationId
    ).inviteeUserId,
    recipient.uid,
  );

  failed(
    await call(
      'listIncomingDirectTripInvitations',
      {cursor: 'bad'},
      recipient,
    ),
    'INVALID_ARGUMENT',
  );
});

test('expiry, decline and revoke create new request generations', async () => {
  const ref = await trip();
  const recipient = await account();
  await seedAcceptedFriend(recipient);

  const first = await sendDirect(ref, recipient);
  const doc = db.doc(`directTripInvitations/${first.invitationId}`);

  await doc.update({
    expirationTime: Timestamp.fromMillis(1),
  });

  const second = await sendDirect(ref, recipient);
  assert.equal(second.invitationId, first.invitationId);
  assert.notEqual(second.requestId, first.requestId);

  succeeded(await respondDirect('decline', second, recipient));
  assert.equal((await doc.get()).get('status'), 'DECLINED');
  await assertNotListed(ref, recipient, second);

  const third = await sendDirect(ref, recipient);
  assert.equal(third.invitationId, second.invitationId);
  assert.notEqual(third.requestId, second.requestId);

  succeeded(await respondDirect('revoke', third, owner));
  assert.equal((await doc.get()).get('status'), 'REVOKED');
  await assertNotListed(ref, recipient, third);

  const fourth = await sendDirect(ref, recipient);
  assert.equal(fourth.invitationId, third.invitationId);
  assert.notEqual(fourth.requestId, third.requestId);

  // None of the previous generations can act on the replacement.
  for (const previous of [first, second, third]) {
    failed(await respondDirect('accept', previous, recipient), 'NOT_FOUND');
    failed(await respondDirect('decline', previous, recipient), 'NOT_FOUND');
    failed(await respondDirect('revoke', previous, owner), 'NOT_FOUND');
  }

  const stored = (await doc.get()).data();
  assert.equal(stored.requestId, fourth.requestId);
  assert.equal(stored.status, 'PENDING');
  assert.equal(stored.respondedAt, null);
  assert.equal((await directInvitationNotification(recipient, fourth).get()).get('isRead'), false);

  await assertMembership(ref, recipient, false);
});

test('removing and restoring a friendship does not revive old invitations', async () => {
  const ref = await trip();
  const recipient = await account();
  const friendship = await seedAcceptedFriend(recipient);
  const original = await sendDirect(ref, recipient);

  await friendship.delete();

  assert.ok(
    !(await incomingFor(recipient)).invitations.some(
      i => i.invitationId === original.invitationId
    )
  );

  failed(
    await call('sendDirectTripInvitation', {
      tripId: ref.id,
      inviteeUserId: recipient.uid,
    }, owner),
    'PERMISSION_DENIED',
  );

  // Same creation time, but a different friendship request ID.
  await seedAcceptedFriend(
    recipient,
    'friend-restored',
    1000,
  );

  assert.ok(
    !(await incomingFor(recipient)).invitations.some(
      i => i.invitationId === original.invitationId
    )
  );

  // Same request ID, but a different friendship creation time.
  await seedAcceptedFriend(
    recipient,
    `friend-${recipient.uid}`,
    3000,
  );

  assert.ok(
    !(await incomingFor(recipient)).invitations.some(
      i => i.invitationId === original.invitationId
    )
  );

  const replacement = await sendDirect(ref, recipient);
  assert.notEqual(replacement.requestId, original.requestId);
});

test('already-member and full trips reject direct invitations', async () => {
  const recipient = await account();
  await seedAcceptedFriend(recipient);

  const joined = await trip({
    memberIds: [owner.uid, recipient.uid],
  });

  failed(
    await call('sendDirectTripInvitation', {
      tripId: joined.id,
      inviteeUserId: recipient.uid,
    }, owner),
    'FAILED_PRECONDITION',
  );

  const full = await trip({
    memberIds: [
      owner.uid,
      ...Array.from({length: 9}, (_, n) => `m-${n}`),
    ],
  });

  failed(
    await call('sendDirectTripInvitation', {
      tripId: full.id,
      inviteeUserId: recipient.uid,
    }, owner),
    'RESOURCE_EXHAUSTED',
  );
});

test('pending invitation is hidden after recipient joins the trip', async () => {
  const recipient = await account();
  await seedAcceptedFriend(recipient);
  const ref = await trip();
  const invitation = await sendDirect(ref, recipient);

  await ref.update({
    memberIds: [owner.uid, recipient.uid],
  });

  const incoming = await incomingFor(recipient);
  assert.ok(
    !incoming.invitations.some(
      i => i.invitationId === invitation.invitationId
    )
  );

  const outgoing = succeeded(await call(
    'listSentDirectTripInvitations',
    {tripId: ref.id},
    owner,
  ));
  assert.ok(
    !outgoing.invitations.some(
      i => i.invitationId === invitation.invitationId
    )
  );
});

test('direct invitations are independent of other trips and public links', async () => {
  const recipient = await account();
  await seedAcceptedFriend(recipient);

  const paris = await trip({name: 'Paris'});
  const rome = await trip({name: 'Rome'});
  const first = await sendDirect(paris, recipient);
  const second = await sendDirect(rome, recipient);

  assert.notEqual(first.invitationId, second.invitationId);

  const code = await link(paris);

  // A direct invitation ID is not a public-link token.
  failed(
    await call(
      'previewTripInvitation',
      {token: first.invitationId},
    ),
    'NOT_FOUND',
  );

  succeeded(await call(
    'revokeTripInvitations',
    {tripId: paris.id},
    owner,
  ));

  failed(
    await call('previewTripInvitation', {token: code}),
    'NOT_FOUND',
  );

  const stored = await db.doc(
    `directTripInvitations/${first.invitationId}`
  ).get();

  assert.equal(stored.get('status'), 'PENDING');

  const inbox = await incomingFor(recipient);
  assert.equal(
    inbox.invitations.filter(i =>
      i.invitationId === first.invitationId ||
      i.invitationId === second.invitationId
    ).length,
    2,
  );
});

test('former owner cannot list and their invitations become invisible', async () => {
  const recipient = await account();
  await seedAcceptedFriend(recipient);
  const ref = await trip();
  const created = await sendDirect(ref, recipient);

  await ref.update({
    ownerId: recipient.uid,
    memberIds: [recipient.uid],
  });

  const inbox = await incomingFor(recipient);
  assert.ok(
    !inbox.invitations.some(
      i => i.invitationId === created.invitationId
    )
  );

  failed(
    await call(
      'listSentDirectTripInvitations',
      {tripId: ref.id},
      owner,
    ),
    'PERMISSION_DENIED',
  );
});

test('pagination returns all matching invitations without duplicates', async () => {
  const recipient = await account();
  await seedAcceptedFriend(recipient);

  const expires = Timestamp.fromMillis(
    Date.now() + 3600000,
  );

  const seededIds = [];

  for (let i = 0; i < 21; i++) {
    const ref = await trip({name: `Trip ${i}`});

    seededIds.push(directDocId(ref.id, recipient.uid));

    await db.doc(
      `directTripInvitations/${directDocId(ref.id, recipient.uid)}`
    ).set({
      tripId: ref.id,
      inviterUserId: owner.uid,
      inviteeUserId: recipient.uid,
      requestId: `r-${i}`,
      friendshipRequestId: `friend-${recipient.uid}`,
      friendshipCreatedAt: Timestamp.fromMillis(1000),
      status: 'PENDING',
      creationTime: Timestamp.now(),
      expirationTime: expires,
      respondedAt: null,
    });
  }

  // Expire an invitation within the first page by document ID order.
  const expiredId = [...seededIds].sort()[5];

  await db.doc(
    `directTripInvitations/${expiredId}`
  ).update({
    expirationTime: Timestamp.fromMillis(1),
  });

  const first = await incomingFor(recipient);
  assert.equal(first.invitations.length, 19);
  assert.ok(first.nextCursor);

  const second = await incomingFor(
    recipient,
    first.nextCursor,
  );

  assert.equal(second.invitations.length, 1);
  assert.equal(second.nextCursor, null);

  const tripIds = [
    ...first.invitations,
    ...second.invitations,
  ].map(i => i.tripId);

  assert.equal(new Set(tripIds).size, 20);

  const returnedIds = [
    ...first.invitations,
    ...second.invitations,
  ].map(i => i.invitationId);

  assert.ok(!returnedIds.includes(expiredId));
  assert.equal(new Set(returnedIds).size, 20);
});


test('outgoing pagination skips invalid rows without losing later pages', async () => {
  const ref = await trip();
  const createdAt = Timestamp.fromMillis(1000);
  const expires = Timestamp.fromMillis(Date.now() + 3600000);
  const ids = [];

  const batch = db.batch();

  for (let i = 0; i < 21; i++) {
    const recipientId = `outgoing-recipient-${i}`;
    const requestId = `friend-outgoing-${i}`;
    const id = directDocId(ref.id, recipientId);
    ids.push(id);

    batch.set(
      db.doc(`friendships/${directFriendId(owner.uid, recipientId)}`),
      {
        requestId,
        senderUserId: owner.uid,
        recipientUserId: recipientId,
        participantIds: [owner.uid, recipientId],
        status: 'ACCEPTED',
        createdAt,
        respondedAt: Timestamp.fromMillis(2000),
      },
    );

    batch.set(db.doc(`directTripInvitations/${id}`), {
      tripId: ref.id,
      inviterUserId: owner.uid,
      inviteeUserId: recipientId,
      requestId: `invite-${i}`,
      friendshipRequestId: requestId,
      friendshipCreatedAt: createdAt,
      status: 'PENDING',
      creationTime: Timestamp.now(),
      expirationTime: expires,
      respondedAt: null,
    });
  }

  await batch.commit();

  const expiredId = [...ids].sort()[5];
  await db.doc(`directTripInvitations/${expiredId}`).update({
    expirationTime: Timestamp.fromMillis(1),
  });

  const first = succeeded(await call(
    'listSentDirectTripInvitations',
    {tripId: ref.id},
    owner,
  ));

  assert.equal(first.invitations.length, 19);
  assert.ok(first.nextCursor);

  const second = succeeded(await call(
    'listSentDirectTripInvitations',
    {tripId: ref.id, cursor: first.nextCursor},
    owner,
  ));

  assert.equal(second.invitations.length, 1);
  assert.equal(second.nextCursor, null);

  const returned = [
    ...first.invitations,
    ...second.invitations,
  ].map(invitation => invitation.invitationId);

  assert.equal(new Set(returned).size, 20);
  assert.ok(!returned.includes(expiredId));
});

test('full trips temporarily hide pending direct invitations', async () => {
  const ref = await trip();
  const recipient = await account();

  await seedAcceptedFriend(recipient);
  const invitation = await sendDirect(ref, recipient);

  await ref.update({
    memberIds: [
      owner.uid,
      ...Array.from({length: 9}, (_, i) => `member-${i}`),
    ],
  });

  const incoming = await incomingFor(recipient);
  assert.ok(
    !incoming.invitations.some(
      i => i.invitationId === invitation.invitationId
    )
  );

  const outgoing = succeeded(await call(
    'listSentDirectTripInvitations',
    {tripId: ref.id},
    owner,
  ));

  assert.ok(
    !outgoing.invitations.some(
      i => i.invitationId === invitation.invitationId
    )
  );

  // Capacity becomes available again.
  await ref.update({memberIds: [owner.uid]});

  const restored = await incomingFor(recipient);
  assert.ok(
    restored.invitations.some(
      i => i.invitationId === invitation.invitationId
    )
  );
});

test('ordinary Firestore clients cannot access direct invitations', async () => {
  const recipient = await account();
  await seedAcceptedFriend(recipient);
  const ref = await trip();
  const created = await sendDirect(ref, recipient);

  const url =
    `http://${process.env.FIRESTORE_EMULATOR_HOST}` +
    `/v1/projects/demo-roamigo/databases/(default)` +
    `/documents/directTripInvitations/${created.invitationId}`;

  for (const actor of [owner, recipient, null]) {
    const headers = actor
      ? {Authorization: `Bearer ${actor.token}`}
      : {};

    const read = await fetch(url, {headers});
    assert.equal(read.status, 403, await read.text());

    const collectionUrl = url.substring(0, url.lastIndexOf('/'));

    const listing = await fetch(collectionUrl, {headers});

    assert.equal(
      listing.status,
      403,
      await listing.text(),
    );

    const write = await fetch(
      `${url}?updateMask.fieldPaths=status`,
      {
        method: 'PATCH',
        headers: {
          ...headers,
          'Content-Type': 'application/json',
        },
        body: JSON.stringify({
          fields: {status: {stringValue: 'DECLINED'}},
        }),
      },
    );
    assert.equal(write.status, 403, await write.text());

    const deletion = await fetch(url, {
      method: 'DELETE',
      headers,
    });
    assert.equal(deletion.status, 403, await deletion.text());

    const create = await fetch(
      url.replace(`/${created.invitationId}`, '') +
        '?documentId=blocked-' + created.invitationId,
      {
        method: 'POST',
        headers: {
          ...headers,
          'Content-Type': 'application/json',
        },
        body: JSON.stringify({
          fields: {status: {stringValue: 'PENDING'}},
        }),
      },
    );
    assert.equal(create.status, 403, await create.text());
  }

  const stored = await db.doc(
    `directTripInvitations/${created.invitationId}`
  ).get();

  assert.equal(stored.get('status'), 'PENDING');
});

test('direct responses require authentication, the right actor and both IDs', async () => {
  const {ref, recipient, invitation, doc} = await directFixture();

  for (const action of ['accept', 'decline', 'revoke']) {
    const authorized = action === 'revoke' ? owner : recipient;
    const opposite = action === 'revoke' ? recipient : owner;

    failed(await respondDirect(action, invitation, null), 'UNAUTHENTICATED');
    failed(await respondDirect(action, invitation, other), 'PERMISSION_DENIED');
    failed(await respondDirect(action, invitation, opposite), 'PERMISSION_DENIED');

    for (const malformedId of [
      'bad/id',
      'not-a-hash',
      'a'.repeat(63),
      'a'.repeat(1501),
    ]) {
      failed(await respondDirect(action, {
        ...invitation,
        invitationId: malformedId,
      }, authorized), 'INVALID_ARGUMENT');
    }

    failed(await call(`${action}DirectTripInvitation`, {
      invitationId: invitation.invitationId,
    }, authorized), 'INVALID_ARGUMENT');

    failed(await respondDirect(action, {
      ...invitation, invitationId: '0'.repeat(64),
    }, authorized), 'NOT_FOUND');

    // Supplying someone else's identity must not bypass authentication.
    failed(await call(`${action}DirectTripInvitation`, {
      invitationId: invitation.invitationId,
      requestId: invitation.requestId,
      inviteeUserId: recipient.uid,
      inviterUserId: owner.uid,
    }, other), 'PERMISSION_DENIED');
  }

  assert.equal((await doc.get()).get('status'), 'PENDING');
  await assertMembership(ref, recipient, false);
});

for (const [action, status] of [
  ['accept', 'ACCEPTED'],
  ['decline', 'DECLINED'],
  ['revoke', 'REVOKED'],
]) {
  test(`${action} marks the matching direct invitation notification read`, async () => {
    const {ref, recipient, invitation, doc} = await directFixture();
    const entry = directInvitationNotification(recipient, invitation);
    const original = (await entry.get()).data();
    assert.equal(original.isRead, false);

    const actor = action === 'revoke' ? owner : recipient;
    assert.equal(succeeded(await respondDirect(action, invitation, actor)).tripId, ref.id);

    assert.equal((await doc.get()).get('status'), status);
    assert.deepEqual((await entry.get()).data(), {...original, isRead: true});
  });
}

test('accepting a direct invitation without an inbox entry still joins the trip', async () => {
  const {ref, recipient, invitation} = await directFixture();
  const entry = directInvitationNotification(recipient, invitation);
  await entry.delete();

  assert.equal(succeeded(await respondDirect('accept', invitation, recipient)).tripId, ref.id);

  await assertMembership(ref, recipient, true);
  assert.equal((await entry.get()).exists, false);
});

test('direct acceptance joins atomically and retries preserve membership and timestamps', async () => {
  for (const [extra, expectedCount] of [
    [{travelMode: 'SOLO', travelerCount: 1}, 2],
    [{travelMode: 'GROUP', travelerCount: 5}, 5],
  ]) {
    const {ref, recipient, invitation, doc} = await directFixture(extra);
    const memberRef = ref.collection('members').doc(recipient.uid);

    // Joining must replace an orphaned member document, as with public links.
    await memberRef.set({
      userId: recipient.uid,
      role: 'VIEWER',
      joinTime: Timestamp.fromMillis(1),
    });

    const results = await Promise.all([
      respondDirect('accept', invitation, recipient),
      respondDirect('accept', invitation, recipient),
    ]);

    for (const result of results) {
      assert.equal(succeeded(result).tripId, ref.id);
    }

    await assertMembership(ref, recipient, true);

    const stored = (await doc.get()).data();
    const member = (await memberRef.get()).data();
    const data = (await ref.get()).data();

    assert.equal(stored.status, 'ACCEPTED');
    assert.ok(stored.respondedAt instanceof Timestamp);
    assert.ok(member.joinTime.isEqual(stored.respondedAt));
    assert.ok(member.joinTime.toMillis() > 1);

    assert.equal(data.travelMode, 'GROUP');
    assert.equal(data.travelerCount, expectedCount);
    assert.equal(stored.expirationTime.toMillis(), invitation.expirationTime);
    assert.equal(stored.requestId, invitation.requestId);

    succeeded(await respondDirect('accept', invitation, recipient));

    // A completed invitation remains restricted to its intended recipient.
    failed(
      await respondDirect('accept', invitation, other),
      'PERMISSION_DENIED',
    );

    // An accepted invitation cannot be declined or revoked afterwards.
    failed(
      await respondDirect('decline', invitation, recipient),
      'NOT_FOUND',
    );

    failed(
      await respondDirect('revoke', invitation, owner),
      'NOT_FOUND',
    );

    assert.equal((await doc.get()).get('status'), 'ACCEPTED');
    await assertMembership(ref, recipient, true);

    assert.ok((await doc.get()).get('respondedAt').isEqual(stored.respondedAt));
    assert.ok((await memberRef.get()).get('joinTime').isEqual(member.joinTime));

    await assertNotListed(ref, recipient, invitation);
  }
});

test('expired invitations cannot be accepted, declined or revoked', async () => {
  const {ref, recipient, invitation, doc} = await directFixture();

  await doc.update({
    expirationTime: Timestamp.fromMillis(1),
  });

  for (const action of ['accept', 'decline', 'revoke']) {
    failed(await respondDirect(
      action,
      invitation,
      action === 'revoke' ? owner : recipient,
    ), 'NOT_FOUND');
  }

  assert.equal((await doc.get()).get('status'), 'PENDING');
  await assertMembership(ref, recipient, false);
});

test('acceptance revalidates trip and friendship eligibility', async () => {
  const changes = [
    async ({friendship}) => friendship.delete(),

    async ({friendship}) =>
      friendship.update({status: 'PENDING'}),

    async ({recipient}) =>
      seedAcceptedFriend(recipient, 'restored', 1000),

    async ({recipient}) =>
      seedAcceptedFriend(recipient, `friend-${recipient.uid}`, 3000),

    async ({ref}) =>
      ref.update({ownerId: other.uid, memberIds: [other.uid]}),

    async ({ref}) =>
      ref.update({memberIds: [other.uid]}),

    async ({ref}) =>
      ref.delete(),
  ];

  for (const change of changes) {
    const fixture = await directFixture();
    const {ref, recipient, invitation, doc} = fixture;

    await change(fixture);

    failed(
      await respondDirect('accept', invitation, recipient),
      'NOT_FOUND',
    );

    assert.equal((await doc.get()).get('status'), 'PENDING');
    assert.equal((await doc.get()).get('respondedAt'), null);

    if ((await ref.get()).exists) {
      await assertMembership(ref, recipient, false);
    } else {
      assert.equal(
        (await ref.collection('members').doc(recipient.uid).get()).exists,
        false,
      );
    }
  }
});

test('pending invitations cannot add existing members and accepted invitations cannot restore membership', async () => {
  const joined = await directFixture();
  const token = await link(joined.ref);

  succeeded(await call('acceptTripInvitation', {token}, joined.recipient));

  failed(
    await respondDirect('accept', joined.invitation, joined.recipient),
    'NOT_FOUND',
  );

  assert.equal((await joined.doc.get()).get('status'), 'PENDING');
  await assertMembership(joined.ref, joined.recipient, true);

  const removed = await directFixture();

  succeeded(await respondDirect(
    'accept', removed.invitation, removed.recipient,
  ));

  // Simulate a later membership removal through a trusted path.
  await db.runTransaction(async tx => {
    tx.update(removed.ref, {memberIds: [owner.uid]});
    tx.delete(
      removed.ref.collection('members').doc(removed.recipient.uid),
    );
  });

  failed(
    await respondDirect('accept', removed.invitation, removed.recipient),
    'NOT_FOUND',
  );

  assert.equal((await removed.doc.get()).get('status'), 'ACCEPTED');
  await assertMembership(removed.ref, removed.recipient, false);

  const fresh = await sendDirect(removed.ref, removed.recipient);
  assert.notEqual(fresh.requestId, removed.invitation.requestId);

  failed(
    await respondDirect('accept', removed.invitation, removed.recipient),
    'NOT_FOUND',
  );

  assert.equal((await removed.doc.get()).get('requestId'), fresh.requestId);

  succeeded(await respondDirect('accept', fresh, removed.recipient));
  await assertMembership(removed.ref, removed.recipient, true);
});

test('decline and revoke work on full trips, are retry-safe and never join a member', async () => {
  for (const [action, status] of [
    ['decline', 'DECLINED'],
    ['revoke', 'REVOKED'],
  ]) {
    const {ref, recipient, invitation, doc} = await directFixture();

    const fullMembers = [
      owner.uid,
      ...Array.from({length: 9}, (_, i) => `member-${i}`),
    ];

    await ref.update({
      memberIds: fullMembers,
      travelerCount: 10,
    });

    failed(
      await respondDirect('accept', invitation, recipient),
      'RESOURCE_EXHAUSTED',
    );

    const actor = action === 'revoke' ? owner : recipient;

    assert.equal(
      succeeded(await respondDirect(action, invitation, actor)).tripId,
      ref.id,
    );

    const stored = (await doc.get()).data();

    assert.equal(stored.status, status);
    assert.ok(stored.respondedAt instanceof Timestamp);

    succeeded(await respondDirect(action, invitation, actor));

    assert.ok((await doc.get()).get('respondedAt').isEqual(stored.respondedAt));
    assert.deepEqual((await ref.get()).get('memberIds'), fullMembers);

    await assertMembership(ref, recipient, false);

    // Freeing capacity must not revive a terminal invitation.
    await ref.update({memberIds: [owner.uid]});
    await assertNotListed(ref, recipient, invitation);

    failed(
      await respondDirect('accept', invitation, recipient),
      'NOT_FOUND',
    );

    const conflicting = action === 'decline' ? 'revoke' : 'decline';

    failed(await respondDirect(
      conflicting,
      invitation,
      conflicting === 'revoke' ? owner : recipient,
    ), 'NOT_FOUND');

    assert.equal((await doc.get()).get('status'), status);
  }
});

test('revocation requires the original inviter to still own the trip', async () => {
  const {ref, recipient, invitation, doc} = await directFixture();

  await ref.update({
    ownerId: other.uid,
    memberIds: [other.uid],
  });

  failed(
    await respondDirect('revoke', invitation, owner),
    'PERMISSION_DENIED',
  );

  failed(
    await respondDirect('revoke', invitation, other),
    'PERMISSION_DENIED',
  );

  assert.equal((await doc.get()).get('status'), 'PENDING');
  await assertMembership(ref, recipient, false);

  // The recipient can still dismiss their own pending invitation.
  succeeded(await respondDirect('decline', invitation, recipient));

  assert.equal((await doc.get()).get('status'), 'DECLINED');
});

test('conflicting concurrent responses produce exactly one terminal state', async () => {
  const statuses = {
    accept: 'ACCEPTED',
    decline: 'DECLINED',
    revoke: 'REVOKED',
  };

  for (const actions of [
    ['accept', 'decline'],
    ['accept', 'revoke'],
    ['decline', 'revoke'],
  ]) {
    const {ref, recipient, invitation, doc} = await directFixture();

    const results = await Promise.all(
      actions.map(action =>
        respondDirect(
          action,
          invitation,
          action === 'revoke' ? owner : recipient,
        )
      ),
    );

    assert.equal(
      results.filter(r => r.result).length,
      1,
      JSON.stringify(results),
    );

    const winner = results.findIndex(r => r.result);

    failed(results[1 - winner], 'NOT_FOUND');

    const stored = (await doc.get()).data();

    assert.equal(stored.status, statuses[actions[winner]]);
    assert.ok(stored.respondedAt instanceof Timestamp);

    await assertMembership(
      ref,
      recipient,
      actions[winner] === 'accept',
    );
  }
});

test('concurrent joins respect the last available place for direct and public invitations', async () => {
  for (const usePublicLink of [false, true]) {
    const {ref, recipient, invitation, doc} = await directFixture({
      memberIds: [
        owner.uid,
        ...Array.from({length: 8}, (_, i) => `member-${i}`),
      ],
      travelerCount: 9,
    });

    const secondRecipient = await account();

    let secondJoin;
    let secondDoc;

    if (usePublicLink) {
      const token = await link(ref);

      secondJoin = () =>
        call('acceptTripInvitation', {token}, secondRecipient);
    } else {
      await seedAcceptedFriend(secondRecipient);

      const second = await sendDirect(ref, secondRecipient);

      secondDoc = db.doc(
        `directTripInvitations/${second.invitationId}`,
      );

      secondJoin = () =>
        respondDirect('accept', second, secondRecipient);
    }

    const results = await Promise.all([
      respondDirect('accept', invitation, recipient),
      secondJoin(),
    ]);

    assert.equal(
      results.filter(r => r.result).length,
      1,
      JSON.stringify(results),
    );

    const firstWon = !!results[0].result;

    failed(
      results[firstWon ? 1 : 0],
      'RESOURCE_EXHAUSTED',
    );

    await assertMembership(ref, recipient, firstWon);
    await assertMembership(ref, secondRecipient, !firstWon);

    const data = (await ref.get()).data();

    assert.equal(data.memberIds.length, 10);
    assert.equal(data.travelerCount, 10);

    assert.equal(
      (await doc.get()).get('status'),
      firstWon ? 'ACCEPTED' : 'PENDING',
    );

    if (secondDoc) {
      assert.equal(
        (await secondDoc.get()).get('status'),
        firstWon ? 'PENDING' : 'ACCEPTED',
      );
    }
  }
});

test('revoking one direct invitation leaves public links and other trips unaffected', async () => {
  const {ref, recipient, invitation, doc} = await directFixture();

  const anotherTrip = await trip();
  const another = await sendDirect(anotherTrip, recipient);
  const token = await link(ref);

  succeeded(await respondDirect('revoke', invitation, owner));

  assert.equal((await doc.get()).get('status'), 'REVOKED');

  assert.equal(
    succeeded(await call('previewTripInvitation', {token}, recipient)).tripId,
    ref.id,
  );

  succeeded(await call('acceptTripInvitation', {token}, recipient));
  await assertMembership(ref, recipient, true);

  assert.ok(
    (await incomingFor(recipient)).invitations.some(i =>
      i.invitationId === another.invitationId),
  );

  succeeded(await respondDirect('accept', another, recipient));
  await assertMembership(anotherTrip, recipient, true);
});

test('retrying an accepted invitation after expiry does not recreate membership', async () => {
  const {ref, recipient, friendship, invitation, doc} =
    await directFixture();

  succeeded(await respondDirect('accept', invitation, recipient));

  const respondedAt = (await doc.get()).get('respondedAt');
  const memberRef = ref.collection('members').doc(recipient.uid);
  const joinTime = (await memberRef.get()).get('joinTime');

  await friendship.delete();
  await doc.update({
    expirationTime: Timestamp.fromMillis(1),
  });

  assert.equal(
    succeeded(await respondDirect('accept', invitation, recipient)).tripId,
    ref.id,
  );

  await assertMembership(ref, recipient, true);

  assert.ok((await doc.get()).get('respondedAt').isEqual(respondedAt));
  assert.ok((await memberRef.get()).get('joinTime').isEqual(joinTime));
});

test('acceptance can be retried when trip capacity becomes available', async () => {
  const {ref, recipient, invitation, doc} = await directFixture();

  await ref.update({
    memberIds: [
      owner.uid,
      ...Array.from({length: 9}, (_, i) => `member-${i}`),
    ],
    travelerCount: 10,
  });

  failed(
    await respondDirect('accept', invitation, recipient),
    'RESOURCE_EXHAUSTED',
  );

  const pending = (await doc.get()).data();

  assert.equal(pending.status, 'PENDING');
  assert.equal(pending.respondedAt, null);
  assert.equal(pending.requestId, invitation.requestId);

  await assertMembership(ref, recipient, false);

  // A place becomes available without replacing the invitation.
  await ref.update({
    memberIds: [owner.uid],
  });

  succeeded(await respondDirect('accept', invitation, recipient));

  assert.equal((await doc.get()).get('status'), 'ACCEPTED');
  assert.equal((await doc.get()).get('requestId'), invitation.requestId);

  await assertMembership(ref, recipient, true);
});
