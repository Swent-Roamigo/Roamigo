// AI assistance was used for implementation support.
import {randomUUID} from "node:crypto";
import {parseArgs} from "node:util";
import {deleteApp, initializeApp} from "firebase-admin/app";
import {getDatabase} from "firebase-admin/database";
import {getFirestore} from "firebase-admin/firestore";
import {
  backfillTripMembers, type TripMemberBackfillReport, type TripMemberKey,
} from "./tripMemberBackfill.js";

// Runs backfillTripMembers against a project by hand; see docs/location-sharing-backend.md.
// Not exported from index.ts, so deploying the functions does not deploy it.

const USAGE = `Usage: npm --prefix functions run backfill:trip-members -- \\
  --project <project-id> --database-url <realtime-database-url> [--apply]

Without --apply, only reports the changes (dry run).`;

export interface CliDependencies {
  log: (line: string) => void;
  error: (line: string) => void;
  backfill: typeof backfillTripMembers;
}

const defaults: CliDependencies = {
  log: (line) => console.log(line),
  error: (line) => console.error(line),
  backfill: backfillTripMembers,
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

function formatReport(report: TripMemberBackfillReport): string[] {
  const list = (title: string, keys: TripMemberKey[]) => [
    `${title}: ${keys.length}`,
    ...keys.map(({tripId, userId}) => `  ${tripId}/${userId}`),
  ];
  const lines = [
    report.applied ? "Applied: the changes below were written." :
      "DRY RUN: nothing was written. Run again with --apply to write these changes.",
    `Member documents: ${report.counts.members}`,
    `Unchanged entries: ${report.counts.unchanged}`,
    ...list(report.applied ? "Added" : "To add", report.added),
    ...list(report.applied ? "Removed (with location)" : "To remove (with location)", report.removed),
  ];
  if (report.skippedConcurrentChange.length > 0) {
    lines.push(...list("Skipped, membership changed during the run", report.skippedConcurrentChange));
  }
  if (report.invalidTripIds.length > 0 || report.invalidUserIds.length > 0) {
    lines.push(`Skipped, trip IDs that are not valid database keys: ${report.invalidTripIds.length}`);
    lines.push(...report.invalidTripIds.map((tripId) => `  ${tripId}`));
    lines.push(...list("Skipped, user IDs that are not valid database keys", report.invalidUserIds));
  }
  return lines;
}

/** Runs the backfill with command-line arguments and returns the process exit code. */
export async function run(
  argv: string[],
  {log, error, backfill}: CliDependencies = defaults,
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
    const report = await backfill(getFirestore(app), getDatabase(app), {apply: options.apply});
    formatReport(report).forEach((line) => log(line));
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
