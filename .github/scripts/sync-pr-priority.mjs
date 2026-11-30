// AI assistance was used for implementation support.
import { appendFileSync } from "node:fs";
import { PRIORITIES, highestPriority, labelChanges, linkedIssueNumbers } from "./pr-priority.mjs";

const owner = "Swent-Roamigo";
const repo = "Roamigo";
const projectNumber = 1;
const priorityField = "Priority";
const labelColors = { P0: "b60205", P1: "d93f0b", P2: "fbca04" };

// The App token can read the organization board; the workflow token edits labels.
const projectToken = process.env.PROJECT_TOKEN;
const repoToken = process.env.GITHUB_TOKEN;
const prNumber = process.env.PR_NUMBER ? Number(process.env.PR_NUMBER) : null;

if (!projectToken || !repoToken || (prNumber !== null && !Number.isInteger(prNumber))) {
  throw new Error("Missing project token, workflow token, or a valid pull request number.");
}

const rest = async (method, path, body) => {
  const response = await fetch(`https://api.github.com${path}`, {
    method,
    headers: {
      authorization: `Bearer ${repoToken}`,
      accept: "application/vnd.github+json",
      ...(body ? { "content-type": "application/json" } : {}),
    },
    body: body ? JSON.stringify(body) : undefined,
  });
  if (response.status === 404 && method === "GET") return null;
  if (!response.ok) throw new Error(`GitHub REST ${method} ${path} failed: ${response.status} ${await response.text()}`);
  return response.status === 204 ? null : response.json();
};

const graphql = async (query, variables) => {
  const response = await fetch("https://api.github.com/graphql", {
    method: "POST",
    headers: { authorization: `Bearer ${projectToken}`, "content-type": "application/json" },
    body: JSON.stringify({ query, variables }),
  });
  const body = await response.json();
  if (!response.ok || body.errors?.length) {
    throw new Error(`GitHub GraphQL request failed: ${JSON.stringify(body.errors ?? body)}`);
  }
  return body.data;
};

/** Board priority of an issue, or null if it is a pull request, off the board, or unset. */
const issuePriority = async (number) => {
  const data = await graphql(`
    query($owner: String!, $repo: String!, $number: Int!, $field: String!) {
      repository(owner: $owner, name: $repo) {
        issueOrPullRequest(number: $number) {
          __typename
          ... on Issue {
            projectItems(first: 20) {
              nodes {
                project { number owner { ... on Organization { login } } }
                fieldValueByName(name: $field) {
                  ... on ProjectV2ItemFieldSingleSelectValue { name }
                }
              }
            }
          }
        }
      }
    }
  `, { owner, repo, number, field: priorityField });
  const node = data.repository?.issueOrPullRequest;
  if (node?.__typename !== "Issue") return null;
  const item = node.projectItems.nodes.find(
    (candidate) => candidate.project.number === projectNumber && candidate.project.owner?.login === owner,
  );
  return item?.fieldValueByName?.name ?? null;
};

const ensureLabelExists = async (name) => {
  if (await rest("GET", `/repos/${owner}/${repo}/labels/${name}`)) return;
  await rest("POST", `/repos/${owner}/${repo}/labels`, {
    name,
    color: labelColors[name],
    description: `Priority ${name}, copied from the linked issue on the Scrum board`,
  });
};

/** Applies the linked issues' priority to one pull request; returns an error message or null. */
const syncPullRequest = async (pr) => {
  const issues = linkedIssueNumbers(pr.body);
  if (issues.length === 0) {
    return `#${pr.number} links no issue. Add "Closes #<issue>" or "Part of #<issue>" to the description.`;
  }
  const priority = highestPriority(await Promise.all(issues.map(issuePriority)));
  if (!priority) {
    const list = issues.map((number) => `#${number}`).join(", ");
    return `#${pr.number}: none of ${list} has a ${PRIORITIES.join("/")} ${priorityField} on the Scrum board.`;
  }
  const { add, remove } = labelChanges(pr.labels.map((label) => label.name), priority);
  for (const name of remove) await rest("DELETE", `/repos/${owner}/${repo}/issues/${pr.number}/labels/${name}`);
  if (add.length > 0) {
    await ensureLabelExists(priority);
    await rest("POST", `/repos/${owner}/${repo}/issues/${pr.number}/labels`, { labels: add });
  }
  console.log(`#${pr.number}: ${priority}${add.length || remove.length ? " (label updated)" : ""}.`);
  return null;
};

if (prNumber !== null) {
  // Pull request event: a missing issue or priority fails the required check.
  const error = await syncPullRequest(await rest("GET", `/repos/${owner}/${repo}/pulls/${prNumber}`));
  if (error) {
    console.log(`::error::${error}`);
    if (process.env.GITHUB_STEP_SUMMARY) {
      appendFileSync(process.env.GITHUB_STEP_SUMMARY, `${error}\n\nFix it, then re-run this check.\n`);
    }
    process.exit(1);
  }
} else {
  // Scheduled run: board changes trigger no workflow, so resync every open pull request.
  const prs = await rest("GET", `/repos/${owner}/${repo}/pulls?state=open&per_page=100`);
  for (const pr of prs) {
    const error = await syncPullRequest(pr);
    if (error) console.log(`::warning::${error}`);
  }
}
