# Roamigo

### Description
Many groups of friends struggle to make decisions and stay coordinated while travelling because plans change, people split up, and everyone has different preferences about what to do next. Roamigo helps groups plan and experience trips together through a shared itinerary, live voting, group location sharing, and an interactive trip map.
Roamigo is designed mainly for students and young adults travelling with friends.


### Multi-user Support
Users can create a trip and invite their friends. Invited members can edit the same itinerary, suggest places, and vote on activities. Live voting lets the group quickly decide what activity or location to visit next. Only invited members can access and modify the trip. A world map heatmap shows the countries and regions the group has explored.


### Sensor Use
Roamigo uses device sensors to provide location-aware and photo-sharing features. GPS is used to show the live location of group members on the shared trip map. GPS is used to associate photos with the location where they were taken. The camera is used to capture photos that are automatically shared with the group and placed on the trip map.

### Offline Mode
Users can access cached itineraries, planned activities, and saved points of interest without an internet connection. Changes and photos created offline are stored locally and synchronized when connectivity returns. Live features such as member locations and new updates from the group require an internet connection. 

### Split-app model
Roamigo uses Firebase Authentication for Google Sign-In. Cloud Firestore stores trips, itineraries, points of interest, group membership, votes, trip history, and shared trip photos as compressed JPEG bytes. Firestore listeners provide live voting updates. Firebase Realtime Database handles live member locations. Mapbox provides the interactive map used to display activities, points of interest, member locations and geolocated photos. See the [Architecture section in AGENTS.md](AGENTS.md#architecture) for photo storage details.

## Design Mockups
The application's UI/UX mockups are available on [Figma](https://www.figma.com/design/MBdvemRiwWcgU1ELe5FVE6/Roamigo-%25E2%2580%2593-UX-Mockup--Copy-?node-id=0-1&p=f&t=ogY45RA5UUrANx5v-0).

## Download the latest APK
How the CI workflow is arranged to stay fast, with timings, is described in [docs/ci-performance.md](docs/ci-performance.md).

The **Build Sprint APK** workflow (`.github/workflows/sprint-apk.yml`) builds a new debug APK on every merge into `main` and publishes it on the **[latest release](https://github.com/Swent-Roamigo/Roamigo/releases/tag/latest)** page, replacing the previous one. The release notes show the commit the APK was built from.

The APK of each commit is also available as the `roamigo-<commit>.apk` artifact on its **[Build Sprint APK](https://github.com/Swent-Roamigo/Roamigo/actions/workflows/sprint-apk.yml)** run for 90 days. Downloading artifacts requires being signed in to GitHub, and the APK must be extracted from the downloaded ZIP.

The same workflow keeps the wiki page of the next milestone (for example **Milestone M3 — APK**) pointing at the last successful `main` build that started before that milestone's deadline. Builds started after the deadline leave the page unchanged. The deadlines are listed in `MILESTONE_DEADLINES` at the top of `sprint-apk.yml`; add the next milestone there when its deadline is announced. The script behind it is tested by `bash .github/scripts/update-milestone-apk-wiki.test.sh`, which CI runs; it needs GNU `date`, so run it on Linux.

To install the APK on an Android device (Android 9 or later):
1. Open the latest release page on the device and download `roamigo-<commit>.apk`.
2. Open the downloaded file. If Android asks, allow your browser or file manager to install unknown apps.
3. Tap **Install**, then open Roamigo.

## Pull request priority
Every pull request gets a `P0`, `P1` or `P2` label so reviewers know what to take first; filter the pull request list with `label:P0`. The label is not set by hand: the **PR priority** workflow (`.github/workflows/pr-priority.yml`) copies it from the `Priority` field of the linked issue on the [Scrum board](https://github.com/orgs/Swent-Roamigo/projects/1).

Link the issue in the pull request description with `Closes #123` (or `Fixes`, `Resolves`), or with `Part of #123` (or `Related to`, `Refs`) for partial work. A bare `#123` does not count. When several issues are linked, the most urgent priority wins. The **Priority label** check fails if no issue is linked or none of them has a priority, and a pull request without a priority loses its old label. Board changes trigger no workflow, so an hourly run re-runs every check whose label or result no longer matches the board; run the workflow manually from the Actions tab, or re-run the check, to apply a change right away. The workflow reads the board with the project GitHub App (`ROAMIGO_PROJECT_APP_ID` and `ROAMIGO_PROJECT_APP_PRIVATE_KEY` secrets), and its scripts are tested by `node --test .github/scripts/*.test.mjs`, which CI runs.

## Wiki
Additional project documentation, development conventions, and team processes are available in the **Roamigo Wiki**.

- **[Wiki Home](https://github.com/Swent-Roamigo/Roamigo/wiki)**
- **[Creating branches and writing pull requests](https://github.com/Swent-Roamigo/Roamigo/wiki/Creating-branches-and-writing-pull-requests)**
- **[Decision & Roles rotation (SM and PO)](https://github.com/Swent-Roamigo/Roamigo/wiki/Decision-&-Roles-rotation-(SM-and-PO))**

