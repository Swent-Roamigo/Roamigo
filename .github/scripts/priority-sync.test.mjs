// AI assistance was used for implementation support.
import assert from "node:assert/strict";
import { test } from "node:test";

process.env.GITHUB_REPOSITORY = "Swent-Roamigo/Roamigo";
const { createPrioritySync } = await import("./priority-sync.mjs");

const BOARD = { number: 1, owner: { login: "Swent-Roamigo" } };
const OTHER_BOARD = { number: 2, owner: { login: "Swent-Roamigo" } };

const json = (status, body) => ({
  status,
  ok: status >= 200 && status < 300,
  json: async () => body,
  text: async () => JSON.stringify(body),
});

/**
 * Fake GitHub API. `issues` maps an issue number to its project items; `labelExists`
 * `labelCreation` and `labelRemoval` control the label lookup, creation and removal responses.
 */
function fakeGitHub({ issues = {}, labelExists = [true], labelCreation = 201, labelRemoval = 204 } = {}) {
  const calls = [];
  const graphqlCalls = [];
  const lookups = [...labelExists];
  const fetchImpl = async (url, { method, body }) => {
    const path = url.replace("https://api.github.com", "");
    if (path === "/graphql") {
      graphqlCalls.push(JSON.parse(body));
      const items = issues[JSON.parse(body).variables.number];
      return json(200, {
        data: {
          repository: {
            issueOrPullRequest: items ? { __typename: "Issue", projectItems: { nodes: items } } : null,
          },
        },
      });
    }
    calls.push(`${method} ${path}${body ? ` ${body}` : ""}`);
    if (method === "GET" && path.includes("/labels/")) return lookups.shift() ? json(200, {}) : json(404, {});
    if (method === "POST" && path === "/repos/Swent-Roamigo/Roamigo/labels") return json(labelCreation, {});
    return json(method === "DELETE" ? labelRemoval : 200, {});
  };
  return { calls, graphqlCalls, sync: createPrioritySync({ projectToken: "p", repoToken: "r", fetchImpl, log: () => {} }) };
}

const item = (project, priority) => ({ project, fieldValueByName: priority ? { name: priority } : null });

test("fails a pull request that links no issue without calling the API", async () => {
  const { calls, graphqlCalls, sync } = fakeGitHub();
  const error = await sync.syncPullRequest({ number: 5, body: "Overlaps with #406", labels: [] });
  assert.match(error, /#5 links no issue/);
  assert.deepEqual(calls, []);
  assert.deepEqual(graphqlCalls, []);
});

test("fails when the only priority is on another project", async () => {
  const { calls, sync } = fakeGitHub({ issues: { 12: [item(OTHER_BOARD, "P0"), item(BOARD, null)] } });
  const error = await sync.syncPullRequest({ number: 5, body: "Closes #12", labels: [] });
  assert.match(error, /none of #12 has a P0\/P1\/P2 Priority/);
  assert.deepEqual(calls, []);
});

test("removes the old label when the issue reference is removed", async () => {
  const { calls, sync } = fakeGitHub();
  const error = await sync.syncPullRequest({ number: 5, body: "No issue anymore", labels: [{ name: "P1" }] });
  assert.match(error, /#5 links no issue/);
  assert.deepEqual(calls, ["DELETE /repos/Swent-Roamigo/Roamigo/issues/5/labels/P1"]);
});

test("removes the old label when the board priority is unset", async () => {
  const { calls, sync } = fakeGitHub({ issues: { 12: [item(BOARD, null)] } });
  const error = await sync.syncPullRequest({ number: 5, body: "Closes #12", labels: [{ name: "P0" }] });
  assert.match(error, /none of #12 has a P0\/P1\/P2 Priority/);
  assert.deepEqual(calls, ["DELETE /repos/Swent-Roamigo/Roamigo/issues/5/labels/P0"]);
});

test("replaces a stale priority label with the most urgent linked priority", async () => {
  const { calls, sync } = fakeGitHub({ issues: { 12: [item(BOARD, "P2")], 40: [item(BOARD, "P0")] } });
  const error = await sync.syncPullRequest({
    number: 5,
    body: "Closes #12\nPart of #40",
    labels: [{ name: "P2" }, { name: "bug" }],
  });
  assert.equal(error, null);
  assert.deepEqual(calls, [
    "DELETE /repos/Swent-Roamigo/Roamigo/issues/5/labels/P2",
    "GET /repos/Swent-Roamigo/Roamigo/labels/P0",
    'POST /repos/Swent-Roamigo/Roamigo/issues/5/labels {"labels":["P0"]}',
  ]);
});

test("keeps going when a concurrent run already removed the old label", async () => {
  const { calls, sync } = fakeGitHub({ issues: { 12: [item(BOARD, "P0")] }, labelRemoval: 404 });
  const error = await sync.syncPullRequest({ number: 5, body: "Closes #12", labels: [{ name: "P2" }] });
  assert.equal(error, null);
  assert.equal(calls.at(-1), 'POST /repos/Swent-Roamigo/Roamigo/issues/5/labels {"labels":["P0"]}');
});

test("keeps going when a concurrent run created the label first", async () => {
  const { calls, sync } = fakeGitHub({
    issues: { 12: [item(BOARD, "P1")] },
    labelExists: [false, true],
    labelCreation: 422,
  });
  const error = await sync.syncPullRequest({ number: 5, body: "Closes #12", labels: [] });
  assert.equal(error, null);
  assert.equal(calls.at(-1), 'POST /repos/Swent-Roamigo/Roamigo/issues/5/labels {"labels":["P1"]}');
});

test("still fails when the label can neither be created nor found", async () => {
  const { sync } = fakeGitHub({
    issues: { 12: [item(BOARD, "P1")] },
    labelExists: [false, false],
    labelCreation: 403,
  });
  await assert.rejects(sync.syncPullRequest({ number: 5, body: "Closes #12", labels: [] }), /failed: 403/);
});
