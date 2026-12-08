// AI assistance was used for implementation support.
// Shared setup for the trip member tests, which run against isolated Firestore, Realtime Database
// and Functions emulators. node --test runs each test file in its own process, so each file gets
// its own Admin app.
import assert from 'node:assert/strict';
import {randomUUID} from 'node:crypto';
import {createRequire} from 'node:module';
import {after} from 'node:test';
import {setTimeout as delay} from 'node:timers/promises';

assert.ok(process.env.FIRESTORE_EMULATOR_HOST, 'Run through the local Firebase emulators');
assert.ok(process.env.FIREBASE_DATABASE_EMULATOR_HOST, 'Run through the local Firebase emulators');

// Resolves modules from functions/, where firebase-admin and the compiled lib/ are.
export const functionsRequire = createRequire(new URL('../../functions/package.json', import.meta.url));
const {initializeApp, deleteApp} = functionsRequire('firebase-admin/app');
const {getDatabase} = functionsRequire('firebase-admin/database');
const {getFirestore} = functionsRequire('firebase-admin/firestore');

// For a demo- project the Functions emulator gives the Admin SDK https://demo-roamigo.firebaseio.com
// as its database URL, so the trigger writes to the "demo-roamigo" namespace, not to
// "demo-roamigo-default-rtdb".
const app = initializeApp({
  projectId: 'demo-roamigo',
  databaseURL: 'https://demo-roamigo.firebaseio.com',
});
export const db = getFirestore(app);
export const rtdb = getDatabase(app);
after(() => deleteApp(app));

export const member = (tripId, uid) => db.doc(`trips/${tripId}/members/${uid}`);
export const value = async path => (await rtdb.ref(path).get()).val();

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

export const waitForPresent = path => waitFor(path, current => current === true, 'to be true');
export const waitForAbsent = path => waitFor(path, current => current === null, 'to be removed');

// A trip the trigger already synced, so its entries must be left as they are.
export async function syncedTrip(...uids) {
  const tripId = randomUUID();
  await Promise.all(uids.map(uid => member(tripId, uid).set({role: 'EDITOR'})));
  for (const uid of uids) await waitForPresent(`tripMembers/${tripId}/${uid}`);
  return tripId;
}
