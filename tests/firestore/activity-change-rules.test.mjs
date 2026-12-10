// AI assistance was used for implementation support.

import assert from 'node:assert/strict';
import {before, test} from 'node:test';

const project = process.env.GCLOUD_PROJECT ?? 'demo-roamigo';
const firestoreHost = process.env.FIRESTORE_EMULATOR_HOST;
const authHost = process.env.FIREBASE_AUTH_EMULATOR_HOST;
assert.ok(firestoreHost && authHost, 'Run through the Firestore and Auth emulators');

const database = `projects/${project}/databases/(default)`;
const documents = `http://${firestoreHost}/v1/${database}/documents`;

async function account() {
  const response = await fetch(
    `http://${authHost}/identitytoolkit.googleapis.com/v1/accounts:signUp?key=emulator`,
    {
      method: 'POST',
      headers: {'Content-Type': 'application/json'},
      body: JSON.stringify({returnSecureToken: true}),
    },
  );
  assert.equal(response.status, 200, await response.clone().text());
  const {localId: uid, idToken: token} = await response.json();
  return {uid, token};
}

async function request(status, method, url, token, body) {
  const response = await fetch(url, {
    method,
    headers: {
      ...(token && {Authorization: `Bearer ${token}`}),
      'Content-Type': 'application/json',
    },
    ...(body && {body: JSON.stringify(body)}),
  });
  const text = await response.text();
  assert.equal(response.status, status, text);
  return text ? JSON.parse(text) : null;
}

const write = (status, path, token, fields) =>
  request(status, 'PATCH', `${documents}/${path}`, token, {fields});

// Sends the fields of one edit, as the app's transaction does with an update of changed fields.
function patch(status, path, token, fields) {
  const mask = Object.keys(fields)
    .map(field => `updateMask.fieldPaths=${field}`)
    .join('&');
  return request(status, 'PATCH', `${documents}/${path}?${mask}`, token, {fields});
}

// Writes a marker with its creation time set by the server, as the app does, unless stated.
const markerWrite = (path, fields, serverCreatedAt = true) => ({
  update: {name: `${database}/documents/${path}`, fields},
  ...(serverCreatedAt && {
    updateTransforms: [{fieldPath: 'createdAt', setToServerValue: 'REQUEST_TIME'}],
  }),
});

const writeMarker = (status, path, token, fields, serverCreatedAt) =>
  request(status, 'POST', `${documents}:commit`, token, {
    writes: [markerWrite(path, fields, serverCreatedAt)],
  });

// Commits an edit together with the marker of its operation, as one transaction.
function commitEdit(status, token, activityPath, fields, markerPath, markerFields) {
  return request(status, 'POST', `${documents}:commit`, token, {
    writes: [
      {
        update: {name: `${database}/documents/${activityPath}`, fields},
        updateMask: {fieldPaths: Object.keys(fields)},
        currentDocument: {exists: true},
      },
      markerWrite(markerPath, markerFields),
    ],
  });
}

const DAY_MILLIS = 24 * 60 * 60 * 1000;
const string = value => ({stringValue: value});
const inDays = days => ({timestampValue: new Date(Date.now() + days * DAY_MILLIS).toISOString()});
// The app sets the expiry 30 days after the device time, for the TTL policy.
const marker = (activityId, userId, expiresAt = inDays(30)) => ({
  activityId: string(activityId),
  userId: string(userId),
  expiresAt,
});

let member;
let stranger;
let trip;
let activity;

before(async () => {
  [member, stranger] = await Promise.all([account(), account()]);
  trip = `trips/trip-${member.uid}`;
  activity = `${trip}/activities/museum`;
  // The emulator's Admin token seeds the trip independently of client rules.
  await write(200, trip, 'owner', {
    ownerId: string(member.uid),
    memberIds: {arrayValue: {values: [string(member.uid)]}},
  });
  await write(200, activity, 'owner', {
    activityType: string('ACCEPTED'),
    name: string('Museum'),
    description: string('Meet at the entrance'),
    location: {
      mapValue: {
        fields: {
          name: string('Paris'),
          latitude: {doubleValue: 48.86},
          longitude: {doubleValue: 2.34},
        },
      },
    },
    startTime: {timestampValue: '2026-12-10T14:00:00Z'},
    endTime: {nullValue: null},
    createdByUserId: string(member.uid),
    creationTime: {timestampValue: '2026-12-08T14:00:00Z'},
  });
});

test('a member edit of one field keeps a concurrent edit of another field', async () => {
  await patch(200, activity, member.token, {description: string('Changed by another member')});
  await patch(200, activity, member.token, {name: string('Louvre')});

  const stored = await request(200, 'GET', `${documents}/${activity}`, member.token);
  assert.equal(stored.fields.name.stringValue, 'Louvre');
  assert.equal(stored.fields.description.stringValue, 'Changed by another member');
});

test('an edit and the marker of its operation commit together for a member', async () => {
  await commitEdit(
    200,
    member.token,
    activity,
    {name: string('Orsay')},
    `${trip}/activityChanges/operation-1`,
    marker('museum', member.uid),
  );

  // Markers cannot be rewritten, so a replay of the same operation fails as a whole.
  await commitEdit(
    403,
    member.token,
    activity,
    {name: string('Orsay')},
    `${trip}/activityChanges/operation-1`,
    marker('museum', member.uid),
  );
  await request(200, 'GET', `${documents}/${trip}/activityChanges/operation-1`, member.token);
});

test('an invalid patch and a non-member edit are rejected', async () => {
  await patch(403, activity, member.token, {startTime: {nullValue: null}});
  await patch(403, activity, member.token, {name: string(' ')});
  await patch(403, activity, stranger.token, {name: string('Stranger')});
  await commitEdit(
    403,
    stranger.token,
    activity,
    {name: string('Stranger')},
    `${trip}/activityChanges/operation-stranger`,
    marker('museum', stranger.uid),
  );
});

test('operation markers are created only by members, for themselves and existing activities', async () => {
  const markers = `${trip}/activityChanges`;
  await writeMarker(403, `${markers}/other-user`, member.token, marker('museum', stranger.uid));
  await writeMarker(403, `${markers}/missing`, member.token, marker('missing', member.uid));
  await writeMarker(403, `${markers}/extra`, member.token, {
    ...marker('museum', member.uid),
    extra: string('field'),
  });
  await writeMarker(403, `${markers}/stranger`, stranger.token, marker('museum', stranger.uid));
  await writeMarker(403, `${markers}/number`, member.token, {
    ...marker('museum', member.uid),
    activityId: {integerValue: '1'},
  });
  const {userId, ...noUser} = marker('museum', member.uid);
  await writeMarker(403, `${markers}/no-user`, member.token, noUser);
  await request(403, 'GET', `${documents}/${markers}/operation-1`, stranger.token);

  await writeMarker(200, `${markers}/operation-2`, member.token, marker('museum', member.uid));
  await writeMarker(403, `${markers}/operation-2`, member.token, marker('museum', member.uid));
  await request(403, 'DELETE', `${documents}/${markers}/operation-2`, member.token);
});

test('operation markers carry the server creation time and an expiry about 30 days later', async () => {
  const markers = `${trip}/activityChanges`;
  const fields = marker('museum', member.uid);
  // A device clock off by up to a day is accepted.
  await writeMarker(200, `${markers}/early-clock`, member.token, marker('museum', member.uid, inDays(29.1)));
  await writeMarker(200, `${markers}/late-clock`, member.token, marker('museum', member.uid, inDays(30.9)));

  await writeMarker(403, `${markers}/no-creation`, member.token, fields, false);
  await writeMarker(
    403,
    `${markers}/device-creation`,
    member.token,
    {...fields, createdAt: inDays(0)},
    false,
  );
  const {expiresAt, ...noExpiry} = fields;
  await writeMarker(403, `${markers}/no-expiry`, member.token, noExpiry);
  await writeMarker(403, `${markers}/short`, member.token, marker('museum', member.uid, inDays(1)));
  await writeMarker(403, `${markers}/long`, member.token, marker('museum', member.uid, inDays(365)));
  await writeMarker(
    403,
    `${markers}/string-expiry`,
    member.token,
    marker('museum', member.uid, string(new Date(Date.now() + 30 * DAY_MILLIS).toISOString())),
  );

  const stored = await request(200, 'GET', `${documents}/${markers}/early-clock`, member.token);
  assert.ok(stored.fields.createdAt.timestampValue);
});
