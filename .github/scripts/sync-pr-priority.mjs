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
      appendFileSync(
        process.env.GITHUB_STEP_SUMMARY,
        `${error}\n\nFix it: this check re-runs within the hour, or re-run it now.\n`,
      );
    }
    process.exit(1);
  }
} else {
  // Scheduled run: board changes trigger no workflow, so re-run the checks that no longer match.
  // API failures on some pull requests still fail the run once the others are done.
  if ((await sync.resyncOpenPullRequests()) > 0) process.exitCode = 1;
}
