// AI assistance was used for implementation support.
import assert from "node:assert/strict";
import { test } from "node:test";
import { highestPriority, labelChanges, linkedIssueNumbers } from "./pr-priority.mjs";

test("finds closing and non-closing issue references", () => {
  const body = "Closes #12\nPart of #40.\nfixes: #7\nRelated to #12";
  assert.deepEqual(linkedIssueNumbers(body), [12, 40, 7]);
});

test("ignores bare mentions and the unfilled template placeholder", () => {
  assert.deepEqual(linkedIssueNumbers("Closes #<issue-number>\nOverlaps with #406"), []);
  assert.deepEqual(linkedIssueNumbers(null), []);
});

test("keeps the most urgent priority among linked issues", () => {
  assert.equal(highestPriority(["P2", "P0", "P1"]), "P0");
  assert.equal(highestPriority(["P2", null]), "P2");
  assert.equal(highestPriority([null, "Urgent"]), null);
});

test("replaces stale priority labels and keeps the others", () => {
  assert.deepEqual(labelChanges(["bug", "P2"], "P0"), { add: ["P0"], remove: ["P2"] });
  assert.deepEqual(labelChanges(["P0"], "P0"), { add: [], remove: [] });
});

test("removes every priority label when there is no priority", () => {
  assert.deepEqual(labelChanges(["P1", "bug"], null), { add: [], remove: ["P1"] });
});
