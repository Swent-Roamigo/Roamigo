// AI assistance was used for implementation support.
import { graphqlClient, owner, projectNumber, repo } from "./github-api.mjs";
import { PRIORITIES, highestPriority, labelChanges, linkedIssueNumbers } from "./pr-priority.mjs";

const priorityField = "Priority";
const labelColors = { P0: "b60205", P1: "d93f0b", P2: "fbca04" };
const workflowFile = "pr-priority.yml";

/**
 * Copies the Scrum board priority of linked issues to pull request labels. The App token
 * (`projectToken`) reads the organization board; the workflow token (`repoToken`) edits labels.
 */
export function createPrioritySync({ projectToken, repoToken, fetchImpl = fetch, log = console.log }) {
  const graphql = graphqlClient(projectToken, fetchImpl);

  const rest = async (method, path, body) => {
    const response = await fetchImpl(`https://api.github.com${path}`, {
      method,
      headers: {
        authorization: `Bearer ${repoToken}`,
        accept: "application/vnd.github+json",
        ...(body ? { "content-type": "application/json" } : {}),
      },
      body: body ? JSON.stringify(body) : undefined,
    });
    // A missing resource is an answer for a lookup, and a label already removed by
    // another run is the outcome a removal wanted.
    if (response.status === 404 && (method === "GET" || method === "DELETE")) return null;
    const text = await response.text();
    if (!response.ok) throw new Error(`GitHub REST ${method} ${path} failed: ${response.status} ${text}`);
    return text ? JSON.parse(text) : null;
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
    const labelPath = `/repos/${owner}/${repo}/labels/${name}`;
    if (await rest("GET", labelPath)) return;
    try {
      await rest("POST", `/repos/${owner}/${repo}/labels`, {
        name,
        color: labelColors[name],
        description: `Priority ${name}, copied from the linked issue on the Scrum board`,
      });
    } catch (error) {
      // Another run may create the label between the lookup and the creation.
      if (!(await rest("GET", labelPath))) throw error;
    }
  };

  /** Labels to add to and remove from the pull request so that it carries only `priority`. */
  const labelChangesFor = (pr, priority) => labelChanges(pr.labels.map((label) => label.name), priority);

  /** Priority the pull request should carry, or null with the reason it has none. */
  const expectedPriority = async (pr) => {
    const issues = linkedIssueNumbers(pr.body);
    if (issues.length === 0) {
      return {
        priority: null,
        error: `#${pr.number} links no issue. Add "Closes #<issue>" or "Part of #<issue>" to the description.`,
      };
    }
    const priority = highestPriority(await Promise.all(issues.map(issuePriority)));
    if (priority) return { priority, error: null };
    const list = issues.map((number) => `#${number}`).join(", ");
    return {
      priority: null,
      error: `#${pr.number}: none of ${list} has a ${PRIORITIES.join("/")} ${priorityField} on the Scrum board.`,
    };
  };

  /** Makes the pull request labels match the board; returns why it has no priority, or null. */
  const syncPullRequest = async (pr) => {
    const { priority, error } = await expectedPriority(pr);
    // A pull request without a priority loses its old label so filters never show a stale one.
    const { add, remove } = labelChangesFor(pr, priority);
    for (const name of remove) await rest("DELETE", `/repos/${owner}/${repo}/issues/${pr.number}/labels/${name}`);
    if (add.length > 0) {
      await ensureLabelExists(priority);
      await rest("POST", `/repos/${owner}/${repo}/issues/${pr.number}/labels`, { labels: add });
    }
    log(`#${pr.number}: ${priority ?? "no priority"}${add.length || remove.length ? " (label updated)" : ""}.`);
    return error;
  };

  /** Latest run of this workflow triggered by the pull request's current head, or null. */
  const latestCheckRun = async (pr) => {
    const runs = await rest(
      "GET",
      `/repos/${owner}/${repo}/actions/workflows/${workflowFile}/runs?event=pull_request&head_sha=${pr.head.sha}&per_page=1`,
    );
    return runs?.workflow_runs?.[0] ?? null;
  };

  /**
   * Re-runs the pull request's own check when its labels or result no longer match the board.
   * Only the re-run writes, inside the pull request's concurrency group, so it never races
   * with a run triggered by the pull request itself. Returns whether a re-run was requested.
   */
  const resyncPullRequest = async (pr) => {
    const run = await latestCheckRun(pr);
    // A running check reads the board itself, and a head without a run has no check to fix.
    if (!run || run.status !== "completed") return false;
    const { priority, error } = await expectedPriority(pr);
    const { add, remove } = labelChangesFor(pr, priority);
    const outdatedResult = (run.conclusion === "success") !== (error === null);
    if (add.length === 0 && remove.length === 0 && !outdatedResult) return false;
    await rest("POST", `/repos/${owner}/${repo}/actions/runs/${run.id}/rerun`);
    log(`#${pr.number}: re-running its priority check.`);
    return true;
  };

  /** Resyncs every open pull request, isolating failures; returns how many pull requests failed. */
  const resyncOpenPullRequests = async () => {
    let failures = 0;
    for (const pr of await rest("GET", `/repos/${owner}/${repo}/pulls?state=open&per_page=100`)) {
      // One API failure must not stop the other pull requests from syncing.
      try {
        await resyncPullRequest(pr);
      } catch (error) {
        failures += 1;
        log(`::error::#${pr.number}: ${error.message}`);
      }
    }
    return failures;
  };

  return {
    syncPullRequest,
    resyncOpenPullRequests,
    pullRequest: (number) => rest("GET", `/repos/${owner}/${repo}/pulls/${number}`),
  };
}
