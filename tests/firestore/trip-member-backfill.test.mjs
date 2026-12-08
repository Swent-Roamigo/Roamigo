// AI assistance was used for implementation support.
// Run with isolated Firestore, Realtime Database and Functions emulators. The syncTripMember
// trigger reacts to the seeded member documents, so a trip that predates it is recreated by waiting
// for its entries and then deleting them. Other test files share the emulators and node --test runs
// the files in parallel, so a plan is narrowed to the trips a test created before it is applied, and
// assertions only look at those trips. Planning alone writes nothing, so it may scan every trip.
import assert from 'node:assert/strict';
import {spawnSync} from 'node:child_process';
import {randomUUID} from 'node:crypto';
import {test} from 'node:test';
import {fileURLToPath} from 'node:url';
import {db, functionsRequire, member, rtdb, syncedTrip, value} from './trip-member-helpers.mjs';

const {applyBackfill, planBackfill} = functionsRequire('./lib/tripMemberBackfill.js');

const position = {latitude: 46.52, longitude: 6.63, updatedAt: 1_700_000_000_000};

// A trip whose members joined before syncTripMember was deployed: member documents, no entries.
async function tripBeforeDeploy(...uids) {
  const tripId = await syncedTrip(...uids);
  await rtdb.ref(`tripMembers/${tripId}`).remove();
  return tripId;
}

// An entry and a location whose member document is gone, e.g. removed while the trigger was down.
async function staleEntry(tripId, uid) {
  await rtdb.ref().update({
    [`tripMembers/${tripId}/${uid}`]: true,
    [`locations/${tripId}/${uid}`]: position,
  });
}

// Keeps only the changes to the given trips, so applying the plan cannot touch other files' trips.
const narrow = (plan, tripIds) => {
  const inTrips = ({tripId}) => tripIds.includes(tripId);
  return {
    members: plan.members.filter(inTrips),
    toAdd: plan.toAdd.filter(inTrips),
    toRemove: plan.toRemove.filter(inTrips),
    unchanged: plan.unchanged.filter(inTrips),
    invalidTripIds: plan.invalidTripIds.filter(tripId => tripIds.includes(tripId)),
    invalidUserIds: plan.invalidUserIds.filter(inTrips),
    memberIdsWithoutDocument: plan.memberIdsWithoutDocument.filter(inTrips),
    documentsNotInMemberIds: plan.documentsNotInMemberIds.filter(inTrips),
  };
};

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

  const plan = narrow(await planBackfill(db, rtdb), trips);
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
  await applyBackfill(db, rtdb, narrow(await planBackfill(db, rtdb), trips));
  const before = await snapshot(trips);

  const plan = narrow(await planBackfill(db, rtdb), trips);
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
  await applyBackfill(db, rtdb, narrow(plan, [badTrip, goodTrip, outside]));

  assert.ok(plan.invalidTripIds.includes(badTrip));
  assert.deepEqual(keys(plan.invalidUserIds, [goodTrip]), [`${goodTrip}/bad#user`]);
  assert.deepEqual(keys(plan.members, [badTrip, goodTrip, outside]), []);
  assert.equal(await value(`tripMembers/${goodTrip}`), null);
  assert.equal(await value(`tripMembers/${outside}`), null);
});

// A trip document listing memberIds, written as by trip creation or by hand.
const tripDoc = (tripId, memberIds) => db.doc(`trips/${tripId}`).set({memberIds});

test('a plan lists memberIds without a member document and member documents not in memberIds', async () => {
  const missingDoc = await tripBeforeDeploy('alice');
  await tripDoc(missingDoc, ['alice', 'bob']);
  const extraDoc = await tripBeforeDeploy('alice', 'carol');
  await tripDoc(extraDoc, ['alice']);
  const noTripDoc = await tripBeforeDeploy('dave');
  const notArray = await tripBeforeDeploy('erin');
  await db.doc(`trips/${notArray}`).set({memberIds: 'erin'});
  const consistent = await tripBeforeDeploy('frank');
  await tripDoc(consistent, ['frank']);
  const trips = [missingDoc, extraDoc, noTripDoc, notArray, consistent];

  const plan = narrow(await planBackfill(db, rtdb), trips);

  assert.deepEqual(keys(plan.memberIdsWithoutDocument, trips), [`${missingDoc}/bob`]);
  assert.deepEqual(keys(plan.documentsNotInMemberIds, trips),
    [`${extraDoc}/carol`, `${noTripDoc}/dave`, `${notArray}/erin`].sort());
  assert.deepEqual(keys(plan.memberIdsWithoutDocument, [consistent]), []);
  assert.deepEqual(keys(plan.documentsNotInMemberIds, [consistent]), []);
});

test('memberIds disagreements do not change what the backfill adds or removes', async () => {
  const trip = await tripBeforeDeploy('alice', 'carol');
  await tripDoc(trip, ['alice', 'bob']);
  await staleEntry(trip, 'dave');
  const trips = [trip];

  const plan = narrow(await planBackfill(db, rtdb), trips);
  const result = await applyBackfill(db, rtdb, plan);

  assert.deepEqual(keys(plan.memberIdsWithoutDocument, trips), [`${trip}/bob`]);
  assert.deepEqual(keys(plan.documentsNotInMemberIds, trips), [`${trip}/carol`]);
  assert.deepEqual(keys(plan.toAdd, trips), [`${trip}/alice`, `${trip}/carol`]);
  assert.deepEqual(keys(plan.toRemove, trips), [`${trip}/dave`]);
  assert.deepEqual(keys(result.added, trips), [`${trip}/alice`, `${trip}/carol`]);
  assert.deepEqual(keys(result.removed, trips), [`${trip}/dave`]);
  assert.deepEqual(await snapshot(trips), {
    [trip]: {members: {alice: true, carol: true}, locations: null},
  });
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

  const plan = narrow(await planBackfill(db, rtdb), trips);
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

// The CLI scans every trip, so an applying CLI test injects a plan narrowed to its own trips; the
// real CLI output and applyBackfill still run.
const {run} = functionsRequire('./lib/backfillTripMembersCli.js');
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

  const result = await runCli([...cliTarget, '--apply'], {
    plan: async (firestore, database) => narrow(await planBackfill(firestore, database), [oldTrip, staleTrip]),
  });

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
    memberIdsWithoutDocument: [{tripId: 'trip', userId: 'bob'}],
    documentsNotInMemberIds: [{tripId: 'trip', userId: 'carol'}],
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
  assert.match(listed.out, /^Trip memberIds without a member document: 1\n  trip\/bob$/m);
  assert.match(listed.out, /^Member documents not in the trip's memberIds: 1\n  trip\/carol$/m);
  for (const failed of [planFailed, applyFailed]) {
    assert.equal(failed.code, 1);
    assert.match(failed.err, /^Backfill failed: PERMISSION_DENIED$/m);
  }
});

test('the CLI prints both memberIds counts when they are zero', async () => {
  const clean = {
    members: [], toAdd: [], toRemove: [], unchanged: [], invalidTripIds: [], invalidUserIds: [],
    memberIdsWithoutDocument: [], documentsNotInMemberIds: [],
  };

  const result = await runCli(cliTarget, {
    plan: async () => clean,
    apply: () => assert.fail('A dry run must not apply'),
  });

  assert.equal(result.code, 0, result.err);
  assert.match(result.out, /^Trip memberIds without a member document: 0$/m);
  assert.match(result.out, /^Member documents not in the trip's memberIds: 0$/m);
});

test('the compiled CLI exits with 1 when started without arguments', () => {
  const cli = new URL('../../functions/lib/backfillTripMembersCli.js', import.meta.url);
  const result = spawnSync(process.execPath, [fileURLToPath(cli)], {encoding: 'utf8'});

  assert.equal(result.status, 1);
  assert.match(result.stderr, /--project is required/);
});
