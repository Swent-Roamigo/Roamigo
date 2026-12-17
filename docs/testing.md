<!-- AI assistance was used for implementation support. -->
# Testing

Roamigo has four layers of tests. Each protects something the others cannot, and CI runs all of them. The rules every change must follow are in [AGENTS.md](../AGENTS.md#testing); this page explains where tests live and how to run them.

| Layer | Where | Runs on | What it proves |
|---|---|---|---|
| Unit and Compose UI tests | `app/src/test` | JVM, with Robolectric for Compose | ViewModel logic, repositories against fakes, screens rendering a state and emitting callbacks |
| Instrumented and emulator tests | `app/src/androidTest` | Android emulator, next to the Firebase emulators | Repositories against real Firestore, Auth, Realtime Database and Functions emulators, Mapbox rendering, end-to-end flows |
| Backend tests | `tests/firestore/*.test.mjs` | Node, against the Firebase emulators | Security rules and the Cloud Functions |
| Script tests | `.github/scripts/*.test.mjs`, `.github/scripts/*.test.sh`, `.claude/hooks/test_guard.py` | Node, bash, Python | The workflows' helper scripts (priority label, sprint sync, milestone wiki), the review gate `pr-gate.sh` (against a fake `gh`) and the agent guard hook |

Shared fakes and sample data live in `app/src/testShared` and are used by both `test` and `androidTest`. Fakes record the calls they receive and can be told to fail (for example `FakeTripInvitationService`), so a test can cover failures and slow responses without a network.

For vote closing, JVM tests drive ballot and membership confirmation independently, including
metadata-only changes and listener failure. The linked-vote case in
`ActivityRepositoryFirestoreEmulatorTest` checks the real trip and ballot document paths
before closing a suggestion vote. It also checks that outsiders cannot read live or final ballots.

For voter attribution, `VotesViewModelTest` and `VoteViewModelTest` exercise persisted choices,
drafts, separate rounds and confirmation loss. `VoterAvatarsTest` and `TripRouteTest` check
overflow, list interaction, suggestion votes and removal of visible identities on access loss.

## Commands

Run everything CI runs for a pull request:

```
./gradlew check
```

This runs ktfmt, lint, the JVM unit tests and the coverage inputs. CI adds `assembleDebug` and the connected tests.

| Goal | Command |
|---|---|
| Format the code | `./gradlew ktfmtFormat` |
| Check formatting only | `./gradlew ktfmtCheck` |
| Run one test class | `./gradlew :app:testDebugUnitTest --tests '*TripMembersViewModelTest'` |
| Run the instrumented tests | start an Android emulator, then `./gradlew connectedCheck` inside `firebase emulators:exec` (see below) |
| Backend tests with the emulators | `npm --prefix functions run test:emulator` (invitation suite), or the `firebase emulators:exec` command below for the whole `tests/firestore` folder |
| Agent guard tests | `python3 -m unittest discover -s .claude/hooks` |
| Workflow script tests | `node --test .github/scripts/*.test.mjs` and `bash .github/scripts/update-milestone-apk-wiki.test.sh` (needs GNU `date`, so Linux) |
| Review gate tests | `bash .github/scripts/pr-gate.test.sh` (needs only `bash` and `python3`; runs on macOS too) |

### Android emulator

`connectedCheck` needs a running Android emulator or a device. In Android Studio's Device Manager create a virtual device with **API 34, Google APIs, x86_64** (the image CI uses), start it, then run the `connectedCheck` command from the Firebase emulator section below. Without a device the task fails with "No connected devices".

### Firebase emulators

Instrumented tests and backend tests use `demo-roamigo`, a project that never touches the real Firebase project. `firebase.json` defines the ports (Auth 9099, Firestore 8080, Realtime Database 9000, Functions 5001, UI 4000).

Backend tests (security rules and Cloud Functions), from the repository root. On a fresh checkout the first two lines install and build the functions the emulator runs, and `VOTE_FUNCTIONS_URL` tells the tests where the Functions emulator listens (CI sets the same value):

```
npm ci --prefix functions
npm --prefix functions run build

export VOTE_FUNCTIONS_URL=http://127.0.0.1:5001/demo-roamigo/europe-west1

firebase emulators:exec --only auth,database,firestore,functions --project demo-roamigo \
  'node --test tests/firestore/*.test.mjs'
```

Instrumented and end-to-end tests run inside the same emulators, with an Android emulator or device already running (see above). Rebuild Functions before starting the emulators because they load the compiled JavaScript in `functions/lib`. A stale build can allow sending an invitation without creating its inbox entry. CI builds Functions before running the connected tests:

```
npm --prefix functions run build
firebase emulators:exec --only auth,database,firestore,functions --project demo-roamigo \
  --non-interactive 'sh gradlew connectedCheck --build-cache'
```

If another program already holds a port (Docker commonly holds 9000), do not stop it. Copy `firebase.json` to `firebase.local.json`, change the port there and pass `--config firebase.local.json`. Keep that copy out of git.

CI runs the connected tests in three shards; shard 0 also runs the backend tests. A shard that fails is retried once, and its first-attempt logs are uploaded. See [ci-performance.md](ci-performance.md) for how to read a run.

## What a good test looks like

- **Observable behaviour, not implementation.** Assert what the user sees or what the repository returns, not which private function ran.
- **Failure and recovery, not only the happy path.** A removal that fails keeps the member and says so; a retry succeeds; a second tap while one request runs sends one request.
- **Boundaries and time.** Day, month and year edges and time zones for dates (inject a `Clock`); empty, one and many for lists.
- **Concurrency and ambiguity.** For writes, a duplicate submission and a response lost after the server applied the request.
- **Authorization at the backend.** A rule or callable that refuses a non-member or non-organiser gets a test with a user who is refused, not only one who is allowed.
- **Controlled dependencies.** Inject fakes or emulators. Never make a live, billable network call in a test by default.

Compose tests find nodes by the tags in `C.kt` (`C.Tag.*`), and also check accessible labels and content descriptions, because a tag does not replace one. Reuse an existing tag before adding one.

## End-to-end tests

End-to-end tests drive the real app through a whole user journey against the emulators:

- `TripCreationEndToEndTest`: one user signs in, creates a trip, checks the profile and signs out.
- `VotingEndToEndTest`: a created vote persists, and changing a ballot updates the counts without duplicates.
- `SuggestionEndToEndTest`: two trip members use the sign-in and sign-out screens with Auth emulator credentials. One suggests a place, both vote and see the approved outcome, and one manually schedules a separate activity in the Shared Plan. The original suggestion and its closed vote remain linked. Each UI sign-in uses a new Auth and Firestore client with an empty in-memory cache. A separate authenticated teammate client confirms vote closure from the server. The journey exercises UI sign-out with the test harness and leaves production cache-reset coverage to dedicated tests.

- `DirectInvitationEndToEndTest`: two authenticated users exercise sending, accepting, declining and revoking direct invitations, including recipient Trips refresh and organiser membership refresh. Membership is checked against the emulator backend.

Add a journey here when a feature spans several screens and the backend, and a failure in the middle would leave the user stuck.

## Coverage and the quality gate

JaCoCo measures coverage from the JVM and the connected tests; the `report` job merges them and SonarCloud analyses the result. Merge queue runs still build the report but skip the SonarCloud upload, since the pull request was already analysed. **A pull request that changes measurable production code (Kotlin in `app/src/main`) must keep at least 95% coverage on new code** and pass the quality gate. A pull request that only changes documentation, workflows or non-Kotlin tooling still passes the quality gate and carries tests where they apply (for example the script tests below), but Sonar reports 0.0% new-code coverage for it and no percentage is required. Sonar reports the uncovered new lines for each file on the pull request page, which is the quickest way to see what a missing test should cover.

Backend code in `functions/` is covered by the emulator tests above and is not part of Sonar's number, so a change there needs its own tests.

## Before asking for review

1. `./gradlew check` passes locally.
2. Backend or rules changes: the emulator tests pass, and you say which emulator ports you used.
3. The pull request lists the commands you actually ran and anything you could not run (for example a deploy or a real device).
