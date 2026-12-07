// AI assistance was used for implementation support.
// Run with isolated Firestore, Realtime Database and Functions emulators. The syncTripMember
// trigger reacts to the seeded member documents, so a trip that predates it is recreated by waiting
// for its entries and then deleting them. Other test files share the emulators, so assertions only
// look at the trips created here.
import assert from 'node:assert/strict';
import {spawnSync} from 'node:child_process';
import {randomUUID} from 'node:crypto';
import {createRequire} from 'node:module';
import {after, test} from 'node:test';
import {setTimeout as delay} from 'node:timers/promises';
import {fileURLToPath} from 'node:url';

assert.ok(process.env.FIRESTORE_EMULATOR_HOST, 'Run through the local Firebase emulators');
assert.ok(process.env.FIREBASE_DATABASE_EMULATOR_HOST, 'Run through the local Firebase emulators');

const require = createRequire(new URL('../../functions/package.json', import.meta.url));
const {initializeApp, deleteApp} = require('firebase-admin/app');
const {getDatabase} = require('firebase-admin/database');
const {getFirestore} = require('firebase-admin/firestore');
const {applyBackfill, planBackfill} = require('./lib/tripMemberBackfill.js');

// Same namespace as the trigger in the Functions emulator, see trip-member-sync.test.mjs.
const app = initializeApp({
  projectId: 'demo-roamigo',
  databaseURL: 'https://demo-roamigo.firebaseio.com',
}, 'trip-member-backfill');
const db = getFirestore(app);
const rtdb = getDatabase(app);
after(() => deleteApp(app));

const member = (tripId, uid) => db.doc(`trips/${tripId}/members/${uid}`);
const value = async path => (await rtdb.ref(path).get()).val();
const position = {latitude: 46.52, longitude: 6.63, updatedAt: 1_700_000_000_000};

async function waitForEntry(tripId, uid) {
  const deadline = Date.now() + 20_000;
  while (await value(`tripMembers/${tripId}/${uid}`) !== true) {
    assert.ok(Date.now() < deadline, `syncTripMember did not add ${tripId}/${uid} in time`);
    await delay(100);
  }
}

// A trip whose members joined before syncTripMember was deployed: member documents, no entries.
async function tripBeforeDeploy(...uids) {
  const tripId = randomUUID();
  await Promise.all(uids.map(uid => member(tripId, uid).set({role: 'EDITOR'})));
  for (const uid of uids) await waitForEntry(tripId, uid);
  await rtdb.ref(`tripMembers/${tripId}`).remove();
  return tripId;
}

// A trip the trigger already synced, so its entries must be left as they are.
async function syncedTrip(...uids) {
  const tripId = randomUUID();
  await Promise.all(uids.map(uid => member(tripId, uid).set({role: 'EDITOR'})));
  for (const uid of uids) await waitForEntry(tripId, uid);
  return tripId;
}

// An entry and a location whose member document is gone, e.g. removed while the trigger was down.
async function staleEntry(tripId, uid) {
  await rtdb.ref().update({
    [`tripMembers/${tripId}/${uid}`]: true,
    [`locations/${tripId}/${uid}`]: position,
  });
}

const keys = (list, tripIds) => list
  .filter(({tripId}) => tripIds.includes(tripId))
  .map(({tripId, userId}) => `${tripId}/${userId}`)
  .sort();

const snapshot = async tripIds => Object.fromEntries(await Promise.all(tripIds.map(async tripId =>
  [tripId, {members: await value(`tripMembers/${tripId}`), locations: await value(`locations/${tripId}`)}])));

test('an applied backfill adds missing entries, keeps synced ones and removes stale ones', async () => {
  const oldTrip = await tripBeforeDeploy('alice', 'bob');
  const synced = await syncedTrip('carol');
  await rtdb.ref(`locations/${synced}/carol`).set(position);
  const staleTrip = await syncedTrip('dave');
  await staleEntry(staleTrip, 'erin');
  const trips = [oldTrip, synced, staleTrip];

  const plan = await planBackfill(db, rtdb);
  const result = await applyBackfill(db, rtdb, plan);

  assert.deepEqual(keys(plan.unchanged, trips), [`${staleTrip}/dave`, `${synced}/carol`].sort());
  assert.deepEqual(keys(result.added, trips), [`${oldTrip}/alice`, `${oldTrip}/bob`]);
  assert.deepEqual(keys(result.removed, trips), [`${staleTrip}/erin`]);
  assert.deepEqual(keys(result.skippedConcurrentChange, trips), []);
  assert.deepEqual(await snapshot(trips), {
    [oldTrip]: {members: {alice: true, bob: true}, locations: null},
    [synced]: {members: {carol: true}, locations: {carol: position}},
    [staleTrip]: {members: {dave: true}, locations: null},
  });
});

test('a plan lists the changes but writes nothing', async () => {
  const oldTrip = await tripBeforeDeploy('alice');
  const staleTrip = await syncedTrip('bob');
  await staleEntry(staleTrip, 'carol');
  const trips = [oldTrip, staleTrip];
  const before = await snapshot(trips);

  const plan = await planBackfill(db, rtdb);

  assert.deepEqual(keys(plan.members, trips), [`${oldTrip}/alice`, `${staleTrip}/bob`].sort());
  assert.deepEqual(keys(plan.toAdd, trips), [`${oldTrip}/alice`]);
  assert.deepEqual(keys(plan.toRemove, trips), [`${staleTrip}/carol`]);
  assert.deepEqual(keys(plan.unchanged, trips), [`${staleTrip}/bob`]);
  assert.deepEqual(await snapshot(trips), before);
});

test('a second applied backfill changes nothing', async () => {
  const oldTrip = await tripBeforeDeploy('alice');
  const staleTrip = await syncedTrip('bob');
  await staleEntry(staleTrip, 'carol');
  const trips = [oldTrip, staleTrip];
  await applyBackfill(db, rtdb, await planBackfill(db, rtdb));
  const before = await snapshot(trips);

  const plan = await planBackfill(db, rtdb);
  const result = await applyBackfill(db, rtdb, plan);

  assert.deepEqual(keys(plan.toAdd, trips), []);
  assert.deepEqual(keys(plan.toRemove, trips), []);
  assert.deepEqual(keys(plan.unchanged, trips), [`${oldTrip}/alice`, `${staleTrip}/bob`].sort());
  assert.deepEqual(keys(result.added, trips), []);
  assert.deepEqual(keys(result.removed, trips), []);
  assert.deepEqual(await snapshot(trips), before);
});

test('ids that are not valid database keys and members outside trips are skipped', async () => {
  const badTrip = `${randomUUID()}.old`;
  const goodTrip = randomUUID();
  const outside = randomUUID();
  // The trigger cannot write these entries either; it only logs an error.
  await Promise.all([
    member(badTrip, 'alice').set({role: 'EDITOR'}),
    member(goodTrip, 'bad#user').set({role: 'EDITOR'}),
    db.doc(`groups/${outside}/members/alice`).set({role: 'EDITOR'}),
    db.doc(`trips/${outside}/activities/museum/members/alice`).set({role: 'EDITOR'}),
  ]);

  const plan = await planBackfill(db, rtdb);
  await applyBackfill(db, rtdb, plan);

  assert.ok(plan.invalidTripIds.includes(badTrip));
  assert.deepEqual(keys(plan.invalidUserIds, [goodTrip]), [`${goodTrip}/bad#user`]);
  assert.deepEqual(keys(plan.members, [badTrip, goodTrip, outside]), []);
  assert.equal(await value(`tripMembers/${goodTrip}`), null);
  assert.equal(await value(`tripMembers/${outside}`), null);
});

// Runs `change` between the scan and the re-read, as a concurrent join or removal would.
function racingFirestore(change) {
  return {
    doc: path => db.doc(path),
    getAll: async (...refs) => {
      await change();
      return db.getAll(...refs);
    },
  };
}

test('changes made between the scan and the write are not undone', async () => {
  const leaving = await tripBeforeDeploy('alice');
  const joining = randomUUID();
  await staleEntry(joining, 'bob');
  const trips = [leaving, joining];
  const firestore = racingFirestore(() => Promise.all([
    member(leaving, 'alice').delete(),
    member(joining, 'bob').set({role: 'EDITOR'}),
  ]));

  const plan = await planBackfill(db, rtdb);
  const result = await applyBackfill(firestore, rtdb, plan);

  assert.deepEqual(keys(plan.toAdd, trips), [`${leaving}/alice`]);
  assert.deepEqual(keys(plan.toRemove, trips), [`${joining}/bob`]);
  assert.deepEqual(keys(result.skippedConcurrentChange, trips), [`${joining}/bob`, `${leaving}/alice`].sort());
  assert.deepEqual(keys(result.added, trips), []);
  assert.deepEqual(keys(result.removed, trips), []);
  assert.equal(await value(`tripMembers/${leaving}/alice`), null);
  assert.equal(await value(`tripMembers/${joining}/bob`), true);
  assert.deepEqual(await value(`locations/${joining}/bob`), position);
});

// The CLI tests live here: a CLI run applies to every trip, so it must not overlap the tests above,
// and tests within one file run one after another.
const {run} = require('./lib/backfillTripMembersCli.js');
const cliTarget = ['--project', 'demo-roamigo', '--database-url', 'https://demo-roamigo.firebaseio.com'];

async function runCli(argv, {plan = planBackfill, apply = applyBackfill} = {}) {
  const out = [];
  const err = [];
  const code = await run(argv, {
    log: line => out.push(line),
    error: line => err.push(line),
    plan,
    apply,
  });
  return {code, out: out.join('\n'), err: err.join('\n')};
}

test('the CLI prints usage and fails on missing or invalid arguments', async () => {
  const invalid = [
    [],
    ['--project', 'demo-roamigo'],
    ['--database-url', 'https://demo-roamigo.firebaseio.com'],
    ['--project', ' ', '--database-url', 'https://demo-roamigo.firebaseio.com'],
    ['--project', 'demo-roamigo', '--database-url', 'demo-roamigo'],
    ['--project', 'demo-roamigo', '--database-url', 'http://demo-roamigo.firebaseio.com'],
    [...cliTarget, '--force'],
    [...cliTarget, 'extra'],
  ];
  for (const argv of invalid) {
    const result = await runCli(argv, {
      plan: () => assert.fail('The backfill must not plan'),
      apply: () => assert.fail('The backfill must not apply'),
    });
    assert.equal(result.code, 1, argv.join(' '));
    assert.match(result.err, /Usage: npm --prefix functions run backfill:trip-members/);
  }
});

test('the CLI does a dry run without --apply and writes nothing', async () => {
  const oldTrip = await tripBeforeDeploy('alice');

  const result = await runCli(cliTarget, {apply: () => assert.fail('A dry run must not apply')});

  assert.equal(result.code, 0, result.err);
  assert.match(result.out, /^DRY RUN: nothing was written/m);
  assert.doesNotMatch(result.out, /^Applied:/m);
  assert.match(result.out, new RegExp(`^To add: \\d+$[\\s\\S]*^  ${oldTrip}/alice$`, 'm'));
  assert.equal(await value(`tripMembers/${oldTrip}`), null);
});

test('the CLI writes the changes with --apply', async () => {
  const oldTrip = await tripBeforeDeploy('alice');
  const staleTrip = randomUUID();
  await staleEntry(staleTrip, 'bob');

  const result = await runCli([...cliTarget, '--apply']);

  assert.equal(result.code, 0, result.err);
  assert.doesNotMatch(result.out, /^DRY RUN/m);
  const [planned, applied] = result.out.split(/^Applied: the changes below were written\.$/m);
  assert.ok(applied, result.out);
  assert.match(planned, new RegExp(`^To add: \\d+$[\\s\\S]*^  ${oldTrip}/alice$`, 'm'));
  assert.match(applied, new RegExp(`^Added: \\d+$[\\s\\S]*^  ${oldTrip}/alice$`, 'm'));
  assert.match(applied, new RegExp(`^Removed \\(with location\\): \\d+$[\\s\\S]*^  ${staleTrip}/bob$`, 'm'));
  assert.equal(await value(`tripMembers/${oldTrip}/alice`), true);
  assert.equal(await value(`tripMembers/${staleTrip}`), null);
  assert.equal(await value(`locations/${staleTrip}`), null);
});

test('the CLI lists skipped members and reports failures', async () => {
  const skipped = {tripId: 'trip', userId: 'alice'};
  const plan = {
    members: [], toAdd: [skipped], toRemove: [], unchanged: [],
    invalidTripIds: ['bad.trip'],
    invalidUserIds: [{tripId: 'trip', userId: 'bad#user'}],
  };
  const fail = async () => { throw new Error('PERMISSION_DENIED'); };

  const listed = await runCli([...cliTarget, '--apply'], {
    plan: async () => plan,
    apply: async (firestore, rtdb, received) => {
      assert.equal(received, plan);
      return {added: [], removed: [], skippedConcurrentChange: [skipped]};
    },
  });
  const planFailed = await runCli(cliTarget, {plan: fail});
  const applyFailed = await runCli([...cliTarget, '--apply'], {plan: async () => plan, apply: fail});

  assert.equal(listed.code, 0, listed.err);
  assert.match(listed.out, /^Skipped, membership changed during the run: 1\n  trip\/alice$/m);
  assert.match(listed.out, /^Skipped, trip IDs that are not valid database keys: 1\n  bad\.trip$/m);
  assert.match(listed.out, /^Skipped, user IDs that are not valid database keys: 1\n  trip\/bad#user$/m);
  for (const failed of [planFailed, applyFailed]) {
    assert.equal(failed.code, 1);
    assert.match(failed.err, /^Backfill failed: PERMISSION_DENIED$/m);
  }
});

test('the compiled CLI exits with 1 when started without arguments', () => {
  const cli = new URL('../../functions/lib/backfillTripMembersCli.js', import.meta.url);
  const result = spawnSync(process.execPath, [fileURLToPath(cli)], {encoding: 'utf8'});

  assert.equal(result.status, 1);
  assert.match(result.stderr, /--project is required/);
});
