# Activity Photos Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Each Plan row shows a thumbnail of its place when Wikipedia has a matching photo, and a place icon otherwise.

**Architecture:** A small `PlacePhotoRepository` asks Wikipedia for the articles within 300 m of an activity, accepts one only if its title words match the place or activity name, and remembers the answer in memory. The ItineraryRoute turns it into a `photoOf` lambda for the Screen, so the Screen never sees a repository. Each row loads its photo with `produceState`.

**Tech Stack:** Kotlin, Jetpack Compose, OkHttp (`model.network.await`), Coil `AsyncImage`, org.json, Robolectric/Compose UI tests.

**Spec:** `docs/superpowers/specs/2026-11-30-activity-photos-design.md`

## Least-code cuts from the spec

The user asked for the least amount of code, so these parts of the spec are deliberately simpler. Each can be added later without changing the UI.

- The lookup is cached **in memory** for the life of the process, not on disk for 30 and 7 days. The photo bytes are still cached on disk by Coil.
- The photo's license is reached by a **link to its Wikipedia file page** (`https://en.wikipedia.org/wiki/File:<name>`), which shows author and license, instead of a Commons lookup plus `PhotoCreditsDialog`.
- One thumbnail size (56 dp); no 48 dp small-screen variant.
- State is held by the row (`produceState`), not by a ViewModel map.

## Global Constraints

- Search radius `300` m, at most `8` articles, English Wikipedia only (`https://en.wikipedia.org/w/api.php`).
- A photo is accepted only if at least half of the words of its article's title appear in the place name or the activity name, ignoring case, accents and punctuation; on a tie the nearest article (lowest geosearch `index`) wins.
- Lookups run one at a time; after a `429` or any `5xx`, no request is made for `10` minutes (the rows show the icon).
- User-Agent is `DESTINATION_USER_AGENT`.
- Thumbnail is `56.dp`, rounded, at the end of the row; the icon is `Icons.Filled.Place`.
- Strings in `strings.xml`; no live network in tests.

## Review Focus

- A long street whose nearest articles are its neighbours (La Rambla, "Ciutat Vella", "Liceu") must show the icon, never a neighbour's photo. Pinned in Task 1.
- The lookup failing (offline, bad JSON, 429) must show the icon and not crash or retry on every scroll. Pinned in Task 1.
- The same place appearing in two rows, or a row recomposing, must cost one request. Pinned in Task 1.
- An empty or accent-only place name must not match anything and must not crash. Pinned in Task 1.
- A row with no photo must look finished and expose no tappable "credit" control. Pinned in Task 2.

---

### Task 1: Find a photo for a place

**Files:**
- Create: `app/src/main/java/com/swent/roamigo/model/place/PlacePhotoRepository.kt`
- Test: `app/src/test/java/com/swent/roamigo/model/place/PlacePhotoRepositoryTest.kt`

**Interfaces:**
- Produces:
  - `data class PlacePhoto(val imageUrl: String, val sourceUrl: String)`
  - `interface PlacePhotoRepository { suspend fun findPhoto(placeName: String, activityName: String, latitude: Double, longitude: Double): PlacePhoto? }`
  - `internal fun titleMatches(title: String, vararg names: String): Boolean`
  - `class WikipediaPlacePhotoRepository(client: OkHttpClient = <12 s call timeout>, now: () -> Long = System::currentTimeMillis) : PlacePhotoRepository`

- [ ] **Step 1: Write the failing tests**

  `titleMatches` (pure): `("Sagrada Família", "Basilica of the Sagrada Familia")` is true; `("Casa Batlló", "Batlló House")` is true; `("Park Güell", "Park Guell")` is true; `("Potemkin Stairs", "Potemkin Stairs")` is true; `("Ciutat Vella", "La Rambla")` is false; `("Liceu", "La Rambla")` is false; `("Sagrada Família station", "Sagrada Familia")` is true (2 of 3 words), which is why the repository must prefer the higher share of matched words (see below); an empty or blank name list is false.

  `WikipediaPlacePhotoRepositoryTest` with an OkHttp interceptor returning canned JSON (the style of `MapboxPlaceRepositoryTest`):
  - a response whose first page is `Sagrada Família` with a thumbnail and `pageimage` → `PlacePhoto(imageUrl = thumbnail source, sourceUrl = "https://en.wikipedia.org/wiki/File:<pageimage>")`;
  - a response whose pages are only `Ciutat Vella` and `Liceu` for place `La Rambla` → `null`;
  - the best match is chosen by the share of its title words matched, then by lowest `index`: with `Sagrada Família station` (index 0) and `Sagrada Família` (index 1) for "Sagrada Familia", the second is chosen;
  - a page without a `thumbnail` is skipped;
  - the same call twice → exactly one request recorded;
  - HTTP 429 → `null`, and a call 9 minutes later (injected `now`) records no new request, one 11 minutes later does;
  - malformed JSON and an `IOException` → `null`, no throw;
  - the request carries `ggsradius=300`, `ggslimit=8`, `ggscoord=<lat>|<lon>` and the `User-Agent` header.

- [ ] **Step 2: Run the tests to verify they fail**

  Run: `sh gradlew :app:testDebugUnitTest --tests '*PlacePhotoRepositoryTest'`
  Expected: FAIL, unresolved `WikipediaPlacePhotoRepository` / `titleMatches`.

- [ ] **Step 3: Implement in `PlacePhotoRepository.kt`**

  `titleMatches`: split title and names into words after lower-casing and stripping accents (`java.text.Normalizer` NFD, remove combining marks) and punctuation; true when at least half of the title's words occur among the names' words. `findPhoto`: under one `Mutex` (so lookups are serial), return a cached result (a `ConcurrentHashMap` keyed by normalised place name plus coordinates rounded to four decimals, storing `null` too); otherwise `withContext(Dispatchers.IO)` request `action=query&generator=geosearch&ggscoord=<lat>|<lon>&ggsradius=300&ggslimit=8&prop=pageimages&piprop=thumbnail|name&pithumbsize=300&format=json`, parse `query.pages`, order by each page's `index`, drop pages with no `thumbnail.source`, keep those where `titleMatches(title, placeName, activityName)`, pick the highest share of matched title words (ties: lowest `index`). On 429 or 5xx set a `blockedUntil = now() + 10 minutes` and return `null` without caching; on any other failure return `null` without caching. Use `Call.await()` from `model.network` and `DESTINATION_USER_AGENT`.

- [ ] **Step 4: Run the tests to verify they pass**

  Run: `sh gradlew :app:testDebugUnitTest --tests '*PlacePhotoRepositoryTest'`
  Expected: PASS.

- [ ] **Step 5: Commit**

  ```bash
  git add app/src/main/java/com/swent/roamigo/model/place/PlacePhotoRepository.kt app/src/test/java/com/swent/roamigo/model/place/PlacePhotoRepositoryTest.kt
  git commit -m "Find a photo of a place from nearby Wikipedia articles"
  ```

### Task 2: Show the photo in the Plan row

**Files:**
- Modify: `app/src/main/java/com/swent/roamigo/ui/trip/itinerary/ItineraryUiState.kt` (add `latitude`, `longitude` to `ItineraryActivity`)
- Modify: `app/src/main/java/com/swent/roamigo/ui/trip/itinerary/ItineraryViewModel.kt:137` (fill them from `it.activity.location`)
- Modify: `app/src/main/java/com/swent/roamigo/ui/trip/itinerary/ItineraryScreen.kt` (Route, Screen, Content, `ActivityRow`)
- Modify: `app/src/main/java/com/swent/roamigo/ui/trip/TripRoute.kt`, `ui/RoamigoApp.kt`, `MainActivity.kt`, `RoamigoApplication.kt` (wiring)
- Modify: `app/src/main/res/values/strings.xml`
- Test: `ItineraryScreenTest.kt`, `ItineraryViewModelTest.kt` (existing files in `app/src/test/java/com/swent/roamigo/ui/trip/itinerary/`)

**Interfaces:**
- Consumes: `PlacePhoto`, `PlacePhotoRepository`, `WikipediaPlacePhotoRepository` from Task 1.
- Produces:
  - `ItineraryActivity(id, name, locationName, startTime, latitude: Double, longitude: Double)`
  - `ItineraryRoute(..., placePhotos: PlacePhotoRepository? = null)`
  - `ItineraryScreen(..., photoOf: (suspend (ItineraryActivity) -> PlacePhoto?)? = null)`
  - `TripRoute(..., placePhotoRepository: PlacePhotoRepository? = null)` and `RoamigoApp(..., placePhotoRepository: PlacePhotoRepository? = null)`; `RoamigoApplication.placePhotoRepository: PlacePhotoRepository by lazy { WikipediaPlacePhotoRepository() }`.

- [ ] **Step 1: Write the failing tests**

  `ItineraryViewModelTest`: a ready state's rows carry the activity's `latitude` and `longitude`.
  `ItineraryScreenTest`: with `photoOf = { PlacePhoto("https://x/y.jpg", "https://en.wikipedia.org/wiki/File:Y.jpg") }`, the row exposes a node with content description "Photo of <place>. Open its source and license" that is clickable, and clicking it calls the `UriHandler` with the `sourceUrl`; with `photoOf = { null }` and with `photoOf` omitted, the row shows no such node and still shows time, name and place; the place icon is present while loading. Use `LocalInspectionMode provides true` so `AsyncImage` does not load, as other screen tests do.

- [ ] **Step 2: Run them to verify they fail**

  Run: `sh gradlew :app:testDebugUnitTest --tests '*ItineraryScreenTest' --tests '*ItineraryViewModelTest'`
  Expected: FAIL (new parameters and fields do not exist).

- [ ] **Step 3: Implement**

  `ActivityRow` gets `photoOf` and, at the end of its `Row`, a 56 dp rounded box: `val photo by produceState<PlacePhoto?>(null, activity.id) { value = photoOf?.invoke(activity) }`; with a photo show `AsyncImage` (content scale `Crop`) as a clickable box carrying the credit description and `LocalUriHandler.current.openUri(photo.sourceUrl)`; otherwise a tinted `Icons.Filled.Place` with `contentDescription = null`. `ItineraryRoute` builds `photoOf = placePhotos?.let { repo -> { a -> repo.findPhoto(a.locationName, a.name, a.latitude, a.longitude) } }` and passes it down through `ItineraryScreen` and `ItineraryContent`. Wire the repository: `MainActivity` passes `(application as RoamigoApplication).placePhotoRepository` into `RoamigoApp` (as it does for `placeRepository`), `RoamigoApp` into `TripRoute`, `TripRoute` into `ItineraryRoute`; tests leave it `null`, so no test touches the network. String `itinerary_photo_credit` = "Photo of %1$s. Open its source and license".

- [ ] **Step 4: Run the tests to verify they pass**

  Run: `sh gradlew :app:testDebugUnitTest --tests '*Itinerary*' --tests '*TripRoute*' --tests '*RoamigoApp*'`
  Expected: PASS.

- [ ] **Step 5: Run the full check**

  Run: `sh gradlew check`
  Expected: `BUILD SUCCESSFUL` (unit tests, ktfmt, lint).

- [ ] **Step 6: Try it on the emulator**

  Install, open the Barcelona trip, open the day with the activities (Tue 24 Nov), and expect thumbnails for Sagrada Família, Park Güell and Casa Batlló, and the icon for La Rambla. Tapping a thumbnail opens its Wikipedia file page.

- [ ] **Step 7: Commit**

  ```bash
  git add -A app
  git commit -m "Show a photo of the place on each Plan row"
  ```
