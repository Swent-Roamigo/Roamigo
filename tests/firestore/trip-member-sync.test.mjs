// AI assistance was used for implementation support.
// Run with isolated Firestore, Realtime Database and Functions emulators. Exercises the deployed
// syncTripMember trigger, which is the only writer of the tripMembers entries that the location
// rules require.
import assert from 'node:assert/strict';
import {randomUUID} from 'node:crypto';
import {createRequire} from 'node:module';
import {after, test} from 'node:test';
import {setTimeout as delay} from 'node:timers/promises';

assert.ok(process.env.FIRESTORE_EMULATOR_HOST, 'Run through the local Firebase emulators');
assert.ok(process.env.FIREBASE_DATABASE_EMULATOR_HOST, 'Run through the local Firebase emulators');

const require = createRequire(new URL('../../functions/package.json', import.meta.url));
const {initializeApp, deleteApp} = require('firebase-admin/app');
const {getDatabase} = require('firebase-admin/database');
const {getFirestore} = require('firebase-admin/firestore');

// For a demo- project the Functions emulator gives the Admin SDK https://demo-roamigo.firebaseio.com
// as its database URL, so the trigger writes to the "demo-roamigo" namespace, not to
// "demo-roamigo-default-rtdb".
const app = initializeApp({
  projectId: 'demo-roamigo',
  databaseURL: 'https://demo-roamigo.firebaseio.com',
});
const db = getFirestore(app);
const rtdb = getDatabase(app);
after(() => deleteApp(app));

const member = (tripId, uid) => db.doc(`trips/${tripId}/members/${uid}`);
const value = async path => (await rtdb.ref(path).get()).val();

async function waitFor(path, matches, description) {
  const deadline = Date.now() + 20_000;
  let current;
  do {
    current = await value(path);
    if (matches(current)) return current;
    await delay(100);
  } while (Date.now() < deadline);
  assert.fail(`Expected ${path} ${description} before the trigger timed out, got ${JSON.stringify(current)}`);
}

const waitForPresent = path => waitFor(path, current => current === true, 'to be true');
const waitForAbsent = path => waitFor(path, current => current === null, 'to be removed');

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
