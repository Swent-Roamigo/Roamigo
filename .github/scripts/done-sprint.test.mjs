// AI assistance was used for implementation support.
import assert from "node:assert/strict";
import { test } from "node:test";
import { iterationEndExclusive, sprintNumber, sprintsOn, teamDate } from "./done-sprint.mjs";

test("sprintNumber reads the supported sprint title formats", () => {
  assert.equal(sprintNumber("Sprint 3"), "3");
  assert.equal(sprintNumber("sprint12"), "12");
  assert.equal(sprintNumber("S7"), "7");
  assert.equal(sprintNumber("4"), "4");
});

test("sprintNumber rejects titles that are not sprints", () => {
  assert.equal(sprintNumber("Holidays"), null);
  assert.equal(sprintNumber("Sprint 3 bis"), null);
  assert.equal(sprintNumber("Sprint"), null);
});

test("teamDate uses the Zurich calendar day in winter and summer", () => {
  assert.equal(teamDate("2026-12-03T22:59:59Z"), "2026-12-03");
  assert.equal(teamDate("2026-12-03T23:00:00Z"), "2026-12-04");
  assert.equal(teamDate("2026-06-30T21:59:59Z"), "2026-06-30");
  assert.equal(teamDate("2026-06-30T22:00:00Z"), "2026-07-01");
});

test("iterationEndExclusive returns the first day after the iteration", () => {
  assert.equal(iterationEndExclusive({ startDate: "2026-11-23", duration: 14 }), "2026-12-07");
  assert.equal(iterationEndExclusive({ startDate: "2026-12-28", duration: 7 }), "2027-01-04");
});

test("iterationEndExclusive is not shifted by daylight saving changes", () => {
  assert.equal(iterationEndExclusive({ startDate: "2026-03-23", duration: 14 }), "2026-04-06");
});

test("sprintsOn includes the start day and excludes the day after the end", () => {
  const sprint = { title: "Sprint 5", startDate: "2026-11-23", duration: 14 };

  assert.deepEqual(sprintsOn([sprint], "2026-11-23"), [sprint]);
  assert.deepEqual(sprintsOn([sprint], "2026-12-06"), [sprint]);
  assert.deepEqual(sprintsOn([sprint], "2026-11-22"), []);
  assert.deepEqual(sprintsOn([sprint], "2026-12-07"), []);
});

test("sprintsOn ignores iterations whose title is not a sprint", () => {
  const sprint = { title: "S6", startDate: "2026-12-07", duration: 7 };
  const holidays = { title: "Holidays", startDate: "2026-12-07", duration: 7 };

  assert.deepEqual(sprintsOn([holidays, sprint], "2026-12-10"), [sprint]);
});

test("sprintsOn returns every overlapping sprint so the caller can reject ambiguity", () => {
  const first = { title: "Sprint 1", startDate: "2026-12-01", duration: 7 };
  const second = { title: "Sprint 2", startDate: "2026-12-05", duration: 7 };

  assert.deepEqual(sprintsOn([first, second], "2026-12-06"), [first, second]);
});
