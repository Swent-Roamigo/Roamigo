// AI assistance was used for implementation support.
// Run with isolated Firestore, Realtime Database and Functions emulators. Exercises the deployed
// syncTripMember trigger, which is the only writer of the tripMembers entries that the location
// rules require.
import assert from 'node:assert/strict';
import {randomUUID} from 'node:crypto';
import {test} from 'node:test';
import {setTimeout as delay} from 'node:timers/promises';
import {db, member, rtdb, value, waitForAbsent, waitForPresent} from './trip-member-helpers.mjs';

test('adding a member document grants the member a tripMembers entry', async () => {
  const tripId = randomUUID();
  await member(tripId, 'alice').set({role: 'EDITOR'});

  await waitForPresent(`tripMembers/${tripId}/alice`);
});

test('removing a member deletes only their tripMembers and location entries', async () => {
  const tripId = randomUUID();
  await Promise.all([
    member(tripId, 'alice').set({role: 'EDITOR'}),
    member(tripId, 'bob').set({role: 'EDITOR'}),
  ]);
  await waitForPresent(`tripMembers/${tripId}/alice`);
  await waitForPresent(`tripMembers/${tripId}/bob`);
  const position = {latitude: 38.72, longitude: -9.14, updatedAt: Date.now()};
  await rtdb.ref(`locations/${tripId}`).set({alice: position, bob: position});

  await member(tripId, 'alice').delete();

  await waitForAbsent(`tripMembers/${tripId}/alice`);
  assert.equal(await value(`locations/${tripId}/alice`), null);
  assert.equal(await value(`tripMembers/${tripId}/bob`), true);
  assert.deepEqual(await value(`locations/${tripId}/bob`), position);
});

test('removing and quickly re-adding a member keeps their tripMembers entry', async () => {
  const tripId = randomUUID();
  await member(tripId, 'alice').set({role: 'EDITOR'});
  await waitForPresent(`tripMembers/${tripId}/alice`);
  // Cleared so that seeing the entry again proves a trigger ran after the removal.
  await rtdb.ref(`tripMembers/${tripId}/alice`).remove();

  await member(tripId, 'alice').delete();
  await member(tripId, 'alice').set({role: 'EDITOR'});

  await waitForPresent(`tripMembers/${tripId}/alice`);
  // Both triggers run, in either order; a late removal would clear the entry again.
  const settled = Date.now() + 3_000;
  while (Date.now() < settled) {
    assert.equal(await value(`tripMembers/${tripId}/alice`), true);
    await delay(100);
  }
});

test('writing another trip subcollection creates no tripMembers entry', async () => {
  const tripId = randomUUID();
  await db.doc(`trips/${tripId}/activities/museum`).set({name: 'Museum'});
  // A member added afterwards gives a write to wait for instead of a fixed sleep.
  await member(tripId, 'alice').set({role: 'EDITOR'});

  await waitForPresent(`tripMembers/${tripId}/alice`);
  assert.deepEqual(await value(`tripMembers/${tripId}`), {alice: true});
});
