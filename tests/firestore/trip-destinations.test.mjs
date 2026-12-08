// Run with: firebase emulators:exec --only firestore --project demo-roamigo 'node --test tests/firestore/trip-destinations.test.mjs'
import { test } from 'node:test';
import assert from 'node:assert/strict';

const project = 'demo-roamigo';
const host = process.env.FIRESTORE_EMULATOR_HOST;
assert.ok(host, 'Run this suite through the Firestore emulator');
const root = `projects/${project}/databases/(default)/documents`;
const str = stringValue => ({ stringValue });
const num = doubleValue => ({ doubleValue });
const owner = 'planner';

// Unsigned emulator-only ID tokens; never sent to a production Firebase endpoint.
function token(uid) {
  const encode = value => Buffer.from(JSON.stringify(value)).toString('base64url');
  const now = Math.floor(Date.now() / 1000);
  return `${encode({ alg: 'none', typ: 'JWT' })}.${encode({ sub: uid, user_id: uid, aud: project, iss: `https://securetoken.google.com/${project}`, iat: now, exp: now + 3600, firebase: { sign_in_provider: 'custom', identities: {} } })}.`;
}

function destination(extra = {}, index = 0) {
  return { mapValue: { fields: { name: str(`City ${index}`), latitude: num(41.38), longitude: num(2.17), countryCode: str('ES'), ...extra } } };
}

// Creates a trip the way the app does: createdAt is the server's request time.
async function createTrip(destinations, ids, extraFields = {}) {
  const id = `destinations-${Date.now()}-${Math.random().toString(16).slice(2)}`;
  const fields = {
    name: str('Trip'), description: { nullValue: null },
    destinations: { arrayValue: { values: destinations } },
    startDate: { timestampValue: '2030-01-01T00:00:00Z' }, endDate: { timestampValue: '2030-01-05T00:00:00Z' },
    flexibleDates: { booleanValue: false }, travelMode: str('GROUP'), travelerCount: { integerValue: '3' },
    ...(ids ? { destinationIds: { arrayValue: { values: ids } } } : {}),
    ownerId: str(owner), memberIds: { arrayValue: { values: [str(owner)] } }, status: str('PLANNED'),
    ...extraFields,
  };
  const response = await fetch(`http://${host}/v1/${root}:commit`, {
    method: 'POST', headers: { Authorization: `Bearer ${token(owner)}`, 'Content-Type': 'application/json' },
    body: JSON.stringify({ writes: [{ update: { name: `${root}/trips/${id}`, fields },
      updateTransforms: [{ fieldPath: 'createdAt', setToServerValue: 'REQUEST_TIME' }], currentDocument: { exists: false } }] }),
  });
  return response.status;
}

test('a trip may keep the id of the city of each destination', async () => {
  const ids = ['geonames:1', '', 'geonames:3'].map(str);
  assert.equal(await createTrip([destination({}, 0), destination({}, 1), destination({}, 2)], ids), 200);
});

test('a trip without destination ids, as before, is still accepted', async () => {
  assert.equal(await createTrip([destination()]), 200);
});

test('the ids must be one string per destination and are bounded', async () => {
  const two = [destination({}, 0), destination({}, 1)];
  assert.equal(await createTrip(two, [str('a')]), 403, 'fewer ids than destinations');
  assert.equal(await createTrip(two, [str('a'), str('b'), str('c')]), 403, 'more ids than destinations');
  assert.equal(await createTrip(two, [str('x'.repeat(800)), str('x'.repeat(800))]), 403, 'too large in total');
  // Nine ids of 128 characters, the most a trip can carry through the rules, fit with room to spare.
  const nine = Array.from({ length: 9 }, (_, i) => destination({}, i));
  assert.equal(await createTrip(nine, nine.map(() => str('x'.repeat(128)))), 200, 'nine ids at the app limit');
});

// join() converts numbers, booleans and null to text, so those entries are accepted and ignored by the
// app when it reads (see firestore.rules); the values below are the ones it does refuse.
test('an id that is a map, a list or a timestamp is refused', async () => {
  const two = [destination({}, 0), destination({}, 1)];
  assert.equal(await createTrip(two, [str('a'), { mapValue: { fields: {} } }]), 403, 'a map');
  assert.equal(await createTrip(two, [str('a'), { timestampValue: '2030-01-01T00:00:00Z' }]), 403, 'a timestamp');
});

test('the ids do not cost a destination: nine are still accepted with them', async () => {
  const nine = Array.from({ length: 9 }, (_, i) => destination({}, i));
  assert.equal(await createTrip(nine), 200, 'without ids');
  assert.equal(await createTrip(nine, nine.map((_, i) => str(`geonames:${i}`))), 200, 'with ids');
});

test('an unknown field on a destination or on the trip is still refused', async () => {
  assert.equal(await createTrip([destination({ note: str('hi') })]), 403, 'on a destination');
  assert.equal(await createTrip([destination()], undefined, { note: str('hi') }), 403, 'on the trip');
  assert.equal(await createTrip([destination()], [str('geonames:1')], { note: str('hi') }), 403, 'on a trip that has ids');
});
