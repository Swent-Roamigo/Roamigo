// AI assistance was used for implementation support.
import {randomUUID} from "node:crypto";
import {parseArgs} from "node:util";
import {deleteApp, initializeApp} from "firebase-admin/app";
import {getDatabase} from "firebase-admin/database";
import {getFirestore} from "firebase-admin/firestore";
import {
  applyBackfill, planBackfill, type TripMemberBackfillPlan, type TripMemberBackfillResult,
  type TripMemberKey,
} from "./tripMemberBackfill.js";

// Runs planBackfill, and applyBackfill with --apply, against a project by hand; see
// docs/location-sharing-backend.md.
// Not exported from index.ts, so deploying the functions does not deploy it.

const USAGE = `Usage: npm --prefix functions run backfill:trip-members -- \\
  --project <project-id> --database-url <realtime-database-url> [--apply]

Without --apply, only reports the changes (dry run).`;

export interface CliDependencies {
  log: (line: string) => void;
  error: (line: string) => void;
  plan: typeof planBackfill;
  apply: typeof applyBackfill;
}

const defaults: CliDependencies = {
  log: (line) => console.log(line),
  error: (line) => console.error(line),
  plan: planBackfill,
  apply: applyBackfill,
};

interface Options {
  projectId: string;
  databaseURL: string;
  apply: boolean;
}

function parseOptions(argv: string[]): Options | string {
  let values;
  try {
    ({values} = parseArgs({
      args: argv,
      options: {
        "project": {type: "string"},
        "database-url": {type: "string"},
        "apply": {type: "boolean", default: false},
      },
    }));
  } catch (e) {
    return (e as Error).message;
  }
  const projectId = values.project?.trim();
  const databaseURL = values["database-url"]?.trim();
  if (!projectId) return "--project is required.";
  // Never guessed: a wrong URL would compare the members with another database.
  if (!databaseURL) return "--database-url is required.";
  if (!URL.canParse(databaseURL) || new URL(databaseURL).protocol !== "https:") {
    return `--database-url must be an https URL, got "${databaseURL}".`;
  }
  return {projectId, databaseURL, apply: values.apply === true};
}

const list = (title: string, keys: TripMemberKey[]) => [
  `${title}: ${keys.length}`,
  ...keys.map(({tripId, userId}) => `  ${tripId}/${userId}`),
];

function formatPlan(plan: TripMemberBackfillPlan): string[] {
  const lines = [
    `Member documents: ${plan.members.length}`,
    `Unchanged entries: ${plan.unchanged.length}`,
    ...list("To add", plan.toAdd),
    ...list("To remove (with location)", plan.toRemove),
  ];
  if (plan.invalidTripIds.length > 0 || plan.invalidUserIds.length > 0) {
    lines.push(`Skipped, trip IDs that are not valid database keys: ${plan.invalidTripIds.length}`);
    lines.push(...plan.invalidTripIds.map((tripId) => `  ${tripId}`));
    lines.push(...list("Skipped, user IDs that are not valid database keys", plan.invalidUserIds));
  }
  // Always printed, so a clean result is visible too.
  lines.push(...list("Trip memberIds without a member document", plan.memberIdsWithoutDocument));
  lines.push(...list("Member documents not in the trip's memberIds", plan.documentsNotInMemberIds));
  return lines;
}

function formatResult(result: TripMemberBackfillResult): string[] {
  const lines = [
    "Applied: the changes below were written.",
    ...list("Added", result.added),
    ...list("Removed (with location)", result.removed),
  ];
  if (result.skippedConcurrentChange.length > 0) {
    lines.push(...list("Skipped, membership changed during the run", result.skippedConcurrentChange));
  }
  return lines;
}

/** Runs the backfill with command-line arguments and returns the process exit code. */
export async function run(
  argv: string[],
  {log, error, plan, apply}: CliDependencies = defaults,
): Promise<number> {
  const options = parseOptions(argv);
  if (typeof options === "string") {
    error(options);
    error(USAGE);
    return 1;
  }
  // No credential given, so the Admin SDK uses Application Default Credentials, or the emulators
  // when the *_EMULATOR_HOST variables are set. A named app leaves any default app untouched.
  const app = initializeApp(
    {projectId: options.projectId, databaseURL: options.databaseURL},
    `backfill-trip-members-${randomUUID()}`,
  );
  try {
    log(`Project ${options.projectId}, database ${options.databaseURL}`);
    const firestore = getFirestore(app);
    const rtdb = getDatabase(app);
    if (!options.apply) {
      log("DRY RUN: nothing was written. Run again with --apply to write these changes.");
    }
    const planned = await plan(firestore, rtdb);
    formatPlan(planned).forEach((line) => log(line));
    if (options.apply) {
      formatResult(await apply(firestore, rtdb, planned)).forEach((line) => log(line));
    }
    return 0;
  } catch (e) {
    error(`Backfill failed: ${(e as Error).message}`);
    return 1;
  } finally {
    await deleteApp(app);
  }
}

if (require.main === module) {
  run(process.argv.slice(2)).then((code) => {
    process.exitCode = code;
  });
}
