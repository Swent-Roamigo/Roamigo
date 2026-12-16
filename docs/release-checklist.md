<!-- AI assistance was used for implementation support. -->
# Release checklist

Use one copy per release. Record the evidence beside each check. For Sprint 10, the coach
asked for a permanent GitHub release at sprint end. Keep the original [M3](https://github.com/swent-epfl/public/blob/main/project/M3.md)
deadline build, its run and wiki links intact. The [M1](https://github.com/swent-epfl/public/blob/main/project/M1.md)
Actions artifact handoff alone does not publish a release.

## 1. Select the build

- [ ] Agree with the team on the publisher, backend operator, unused version (for example
  `v1.0.0`), approved full commit SHA on `main` and previous known-good release. Confirm GitHub
  access to Actions, tags and Releases. Run commands from a clean repository root in Bash.
  Never use `latest` as the version. It is reserved for the automatic pre-release workflow.
  Replace placeholders with confirmed values. Stop on errors or unexpected output.

  ```sh
  SHA='<approved full SHA>'
  VERSION='<agreed tag>'
  git fetch origin main --tags
  git status --short
  git merge-base --is-ancestor "$SHA" origin/main
  git tag --list "$VERSION"
  ```

  Status and tag list must be empty. The ancestry check must exit successfully.
- [ ] On that SHA, check [CI - Test Runner](../.github/workflows/ci.yml) on `main` including
  Checks, all connected test shards and Coverage report. Verify the SonarCloud analysis
  matches the SHA, passes the quality gate and has no outstanding quality issues. Check M3's
  ≥95% overall line coverage and at least four meaningful end-to-end tests. Covering both epics is
  a Blue belt criterion.
  The [PR new-code coverage rule](testing.md#coverage-and-the-quality-gate) is a separate check.
- [ ] Find the successful [Build Sprint APK](https://github.com/Swent-Roamigo/Roamigo/actions/workflows/sprint-apk.yml)
  run for that exact SHA. Save both run URLs. The [workflow](../.github/workflows/sprint-apk.yml)
  builds `assembleDebug` with the Firebase-registered team debug keystore
  (`ANDROID_DEBUG_KEYSTORE`), `GOOGLE_SERVICES` and `MAPBOX_ACCESS_TOKEN`. Confirm the Firebase
  app and signing certificate with the maintainer. Never publish secrets or substitute a local build.
- [ ] Sign in to GitHub, download the run's artifact under **Artifacts** (90-day retention)
  and extract the ZIP. A push produces `roamigo-<first 7 SHA characters>.apk`. If needed, use
  **Run workflow** on `main` with label `S10` while it points to the approved SHA. Recheck the
  run SHA. Manual artifact `Roamigo-S10-<run number>` contains `app-debug.apk`.
  Manual runs leave the pre-release and wiki unchanged. Set `APK` to the extracted file
  and save its digest. On macOS, use `shasum -a 256 "$APK"` instead of `sha256sum "$APK"`.

  ```sh
  APK='<absolute path to extracted APK>'
  sha256sum "$APK"
  ```

## 2. Verify the backend before distributing the APK

Every release needs a readiness check. **Deploy only required updates.**
Push builds automatically move the `latest` tag and replace its pre-release APK independently
of CI and Firebase deployment. Plan prerequisites before merging dependent changes. If an
incompatible build is already available, warn the team immediately and pause promotion.

- [ ] Compare each component's last confirmed deployment with the selected SHA. Check merged
  PRs for data changes and manual steps. If the baseline is unknown, verify it with the
  operator. Check out the approved revision and repeat the comparison for each baseline.

  ```sh
  git switch --detach "$SHA"
  BASE='<last deployed SHA for this component>'
  git diff "$BASE" "$SHA" -- firebase.json firestore.rules firestore.indexes.json database.rules.json functions
  ```
  A diff alone does not justify deployment. If a deployed component is newer than the APK
  revision, keep it and verify compatibility. Stop if deploying from this checkout would
  downgrade any component.

- [ ] Confirm the target with the team and the APK configuration. [The default](../.firebaserc)
  is `roamigo-c6cb2`. Set `PROJECT='<confirmed project ID>'`, run `firebase projects:list`
  and verify the account, database instance, billing and permissions for each planned change.
  Check [first-time callable IAM requirements](trip-invitations.md#deploy) where applicable.
- [ ] Check that existing clients, queued offline writes and the candidate work at **each**
  deployment stage, including while indexes build or a trigger is missing. Keep old fields
  and callable contracts until older clients can retire.
  If a step would break access, weaken authorization or require destructive migration, stop
  and agree on a staged rollout, data protection and recovery plan first. Check for pending
  migrations and backups before any writes or TTL activation.
- [ ] For compatible changes, use the recommended sequence below.
  [firebase.json](../firebase.json) defines the targets without imposing this order.
  Verify each step before continuing. Stop on unexpected deletion prompts.

  1. **Firestore.** For [#608](https://github.com/Swent-Roamigo/Roamigo/pull/608), both
     rules and indexes must be in place before shipping activity edits with operation IDs.
     Older rules deny writes to `trips/{tripId}/activityChanges/{operationId}`.

     ```sh
     firebase deploy --only firestore:rules,firestore:indexes --project "$PROJECT"
     ```

     Wait for required composite indexes to be ready and check that the Firestore
     [TTL policy](https://firebase.google.com/docs/firestore/ttl) is active on
     `activityChanges.expiresAt` as configured in [firestore.indexes.json](../firestore.indexes.json).
     Markers prevent replaying an edit twice. They expire after about 30 days, with asynchronous
     deletion. No marker backfill is required.
  2. **Realtime Database.** Deploy changed [rules](../database.rules.json) with
     `firebase deploy --only database --project "$PROJECT"`. Verify location access is
     limited to mirrored trip members and each member can write only their own position.
  3. **Cloud Functions.** With Node 24, run `npm ci --prefix functions`. For a reviewed full
     Functions deployment use `firebase deploy --only functions --project "$PROJECT"`
     (predeploy builds TypeScript). For a single change scope the target, for example
     `--only functions:deleteTrip`. Check `firebase functions:list --project "$PROJECT"`
     against the [exports](../functions/src/index.ts) in `europe-west1`. Verify triggers,
     schedules and callable access. [Tie resolution](../functions/README.md) requires both
     restrictive rules and working `createRevote` and `resolveVoteByOwner` callables.
     If earlier permissive vote-resolution rules were deployed, audit historical resolution
     and round linkage metadata before trusting it.
- [ ] **If legacy memberships need syncing**, verify `syncTripMember` is running first.
  Use Node 24 and run `npm ci --prefix functions` even if no Functions deployment is needed.
  Follow the [backfill procedure](location-sharing-backend.md#backfill) with Application Default
  Credentials and the confirmed database URL. Review the dry run, including location removals.
  Stop on membership discrepancies. Only apply an approved plan and repeat until zero changes.
  This repairs the Realtime Database mirror. It does not fix Firestore membership discrepancies.
- [ ] Record deployed versions and verification results. For other migrations, follow the
  approved instructions for that revision and verify the resulting data before proceeding.

## 3. Smoke-test the candidate

Use a physical Android 9+ phone (API 28), a second device, two test accounts and a disposable
trip. Use only approved test data. Record device versions and results.

- [ ] Open the extracted APK, allow installation from that source if prompted, tap **Install**
  and launch. Check an upgrade from the previous build where available. Investigate signature
  conflicts before uninstalling, as uninstalling can lose unsent work.
- [ ] Sign in with Google, create a trip, invite the second account and join. Add an itinerary
  activity and confirm an edit from the other device appears on both.
- [ ] Create a vote, cast ballots from both accounts, confirm live results and close as creator.
  Verify ballots lock. Exercise tie resolution if its backend changed.
- [ ] Cache the trip, disconnect one phone, edit an activity and reconnect. Check the
  [sync indicator](offline.md#what-the-user-sees) reaches **Synced** and the other phone
  sees the edit once. Upload a photo and open it on the other device.
- [ ] On a fresh install, confirm location sharing is off by default. Enable it with permission
  and verify the other member sees the position on the map. After an app restart or upgrade,
  confirm previously enabled sharing resumes if the user still has the required permissions
  and remains eligible to share. Stop sharing and verify the position disappears.

## 4. Publish and verify

- [ ] Confirm team approval and check the tag is still unused. Fill in the template below
  in a file outside the checkout. With GitHub CLI authenticated to this repository, create
  the permanent tag at the tested SHA and attach the extracted APK directly to a draft.

  ```sh
  NOTES='<absolute path to completed notes>'
  git tag -a "$VERSION" "$SHA" -m "Roamigo $VERSION"
  git push origin "refs/tags/$VERSION"
  gh release create "$VERSION" "$APK" --verify-tag --draft \
    --title "Roamigo $VERSION" --notes-file "$NOTES"
  ```

- [ ] In GitHub Releases, verify the draft tag resolves to the full approved SHA, the APK is
  attached and **pre-release** is unchecked. Publish the versioned release. Leave `latest`
  and the milestone wiki untouched.
- [ ] Download the published APK from **Assets** into a fresh directory. Set `APK` to the
  downloaded file and run `sha256sum "$APK"` (on macOS, `shasum -a 256 "$APK"`). Confirm
  the digest matches the saved digest. Verify the tag and run links, then install and launch
  the download on a physical phone. Share the release URL, SHA, test results, backend status
  and known limitations with the team.

### Release notes template

```md
## Roamigo <version>
- Features and fixes — <user-visible changes>
- Installation — Android 9+. Download <filename>.apk from Assets, open it, allow installation
  from this source if prompted and tap Install. Signed with the team debug key.
- Known limitations — <issues, workarounds and connectivity requirements>
- Source — <full commit SHA and link>
- Verification — <CI run URL> and <Build Sprint APK run URL>
- APK SHA-256 — <digest>
```

## If a check fails

- [ ] Stop distribution for failed checks, mismatched artifacts, unexpected access or data
  loss. Notify the team with the affected version, run links and symptoms. If already public,
  flag the affected release and tell users to pause installation.
- [ ] **App:** recommend a previous verified APK only after checking signing, Android downgrade
  constraints, local data and backend compatibility. Prefer a corrected build under a new tag.
  Never move a published version tag. Installed clients do not roll back automatically.
- [ ] **Backend:** identify what actually deployed. Reapply a reviewed earlier component only
  if safe for all active clients and current data. Otherwise fix forward. Reverting code cannot
  undo writes, TTL deletions or backfills. Involve the data owner for recovery from verified
  backups if available. Repeat affected checks before resuming distribution.
