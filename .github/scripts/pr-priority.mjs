// AI assistance was used for implementation support.

/** Board priorities, most urgent first. They double as the pull request label names. */
export const PRIORITIES = ["P0", "P1", "P2"];

// Closing keywords recognised by GitHub plus the non-closing forms the team uses
// for partial work and stacked pull requests.
const REFERENCE = /\b(?:close[sd]?|fix(?:e[sd])?|resolve[sd]?|part of|related to|refs?)\s*:?\s+#(\d+)\b/gi;

/** Issue numbers the pull request body references with a closing or non-closing keyword. */
export function linkedIssueNumbers(body) {
  const numbers = new Set();
  for (const match of (body ?? "").matchAll(REFERENCE)) numbers.add(Number(match[1]));
  return [...numbers];
}

/** The most urgent known priority, or null when none of them is set. */
export function highestPriority(priorities) {
  return PRIORITIES.find((priority) => priorities.includes(priority)) ?? null;
}

/** Labels to add and remove so that `priority` is the only priority label left, or none if it is null. */
export function labelChanges(currentLabels, priority) {
  return {
    add: priority && !currentLabels.includes(priority) ? [priority] : [],
    remove: currentLabels.filter((label) => PRIORITIES.includes(label) && label !== priority),
  };
}
