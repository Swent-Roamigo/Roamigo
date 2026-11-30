// AI assistance was used for implementation support.
import { appendFileSync } from "node:fs";
import { createPrioritySync } from "./priority-sync.mjs";

const projectToken = process.env.PROJECT_TOKEN;
const repoToken = process.env.GITHUB_TOKEN;
const prNumber = process.env.PR_NUMBER ? Number(process.env.PR_NUMBER) : null;

if (!projectToken || !repoToken || (prNumber !== null && !Number.isInteger(prNumber))) {
  throw new Error("Missing project token, workflow token, or a valid pull request number.");
}

const sync = createPrioritySync({ projectToken, repoToken });

if (prNumber !== null) {
  // Pull request event: a missing issue or priority fails the required check.
  const error = await sync.syncPullRequest(await sync.pullRequest(prNumber));
  if (error) {
    console.log(`::error::${error}`);
    if (process.env.GITHUB_STEP_SUMMARY) {
      appendFileSync(process.env.GITHUB_STEP_SUMMARY, `${error}\n\nFix it, then re-run this check.\n`);
    }
    process.exit(1);
  }
} else {
  // Scheduled run: board changes trigger no workflow, so resync every open pull request.
  let hasFailures = false;
  for (const pr of await sync.openPullRequests()) {
    // One API failure must not stop the other pull requests from syncing, but it still fails the run.
    try {
      const error = await sync.syncPullRequest(pr);
      if (error) console.log(`::warning::${error}`);
    } catch (error) {
      hasFailures = true;
      console.log(`::error::#${pr.number}: ${error.message}`);
    }
  }
  if (hasFailures) process.exitCode = 1;
}
