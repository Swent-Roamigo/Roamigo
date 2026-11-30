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
 * Fake GitHub API. `issues` maps an issue number to its project items; `labelExists`,
 * `labelCreation` and `labelRemoval` control the label lookup, creation and removal responses.
 * `pulls` lists the open pull requests and `runs` maps a head SHA to its latest check run,
 * or to an HTTP status the run lookup fails with.
 */
function fakeGitHub({
  issues = {},
  labelExists = [true],
  labelCreation = 201,
  labelRemoval = 204,
  pulls = [],
  runs = {},
} = {}) {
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
    if (path.startsWith("/repos/Swent-Roamigo/Roamigo/pulls?")) return json(200, pulls);
    if (path.includes("/actions/workflows/pr-priority.yml/runs?")) {
      const run = runs[new URL(url).searchParams.get("head_sha")];
      return typeof run === "number" ? json(run, {}) : json(200, { workflow_runs: run ? [run] : [] });
    }
    if (path.endsWith("/rerun")) return { status: 201, ok: true, text: async () => "" };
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

const RERUN = "POST /repos/Swent-Roamigo/Roamigo/actions/runs/9/rerun";
const pull = (labels, body = "Closes #12", number = 5) => ({
  number,
  body,
  head: { sha: `sha${number}` },
  labels: labels.map((name) => ({ name })),
});
const run = (conclusion, status = "completed") => ({ id: 9, status, conclusion });

test("hourly run re-runs the check when the board priority changed", async () => {
  const { calls } = await resync({ pulls: [pull(["P2"])], runs: { sha5: run("success") }, priority: "P0" });
  assert.equal(calls.at(-1), RERUN);
});

test("hourly run re-runs a failed check once the priority is set", async () => {
  const { calls } = await resync({ pulls: [pull([])], runs: { sha5: run("failure") }, priority: "P1" });
  assert.equal(calls.at(-1), RERUN);
});

test("hourly run re-runs a passing check whose priority was unset", async () => {
  const { calls } = await resync({ pulls: [pull(["P1"])], runs: { sha5: run("success") }, priority: null });
  assert.equal(calls.at(-1), RERUN);
});

test("hourly run re-runs a cancelled check even when its label is already right", async () => {
  const { calls } = await resync({ pulls: [pull(["P1"])], runs: { sha5: run("cancelled") }, priority: "P1" });
  assert.equal(calls.at(-1), RERUN);
});

const assertNoWrite = (calls) =>
  assert.ok(calls.every((call) => !call.endsWith("/rerun") && !call.includes("/labels")), calls.join("\n"));

test("hourly run leaves a passing check that matches the board alone", async () => {
  assertNoWrite((await resync({ pulls: [pull(["P1"])], runs: { sha5: run("success") }, priority: "P1" })).calls);
});

test("hourly run does not re-run a check still running, even with an outdated label", async () => {
  // The P1 label is outdated (the board says P0), so only the running-status guard skips the re-run.
  const runs = { sha5: run(null, "in_progress") };
  assertNoWrite((await resync({ pulls: [pull(["P1"])], runs, priority: "P0" })).calls);
});

test("hourly run skips a head that has no check run yet", async () => {
  assertNoWrite((await resync({ pulls: [pull(["P1"])], runs: {}, priority: "P0" })).calls);
});

test("hourly run keeps going after one pull request fails and reports the failure", async () => {
  const { calls, failures } = await resync({
    pulls: [pull([], "Closes #12", 4), pull(["P2"])],
    runs: { sha4: 500, sha5: run("success") },
    priority: "P0",
  });
  assert.equal(failures, 1);
  assert.equal(calls.at(-1), RERUN);
});

async function resync({ pulls, runs, priority }) {
  const github = fakeGitHub({ issues: { 12: [item(BOARD, priority)] }, pulls, runs });
  const failures = await github.sync.resyncOpenPullRequests();
  return { calls: github.calls, failures };
}
