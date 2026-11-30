# Photos for itinerary activities: design

Status: proposed, not approved. No code has been written.

## Intent and why

The Plan tab shows each activity as text only: a time, a name and a place name. A day of "Sagrada
Familia", "Park Guell" and "Potemkin Stairs" looks like a list of notes, not a trip. We want each
activity to show a small photo of its place, found automatically, so the plan looks alive and
people recognise a place at a glance.

The user chose this over photos that people attach themselves ("option A now, B later").

## Goals

- Each activity row shows a thumbnail of its place when one can be found, and a place icon when it
  cannot, so every row looks finished.
- It works for every activity, including the ones that already exist, with no change to the stored
  data.
- The photo's license and author are shown on request, as for the destination photos.
- A wrong photo is worse than no photo: when no photo matches the place with confidence, the icon is
  shown.
- Scrolling is never blocked by a lookup, and a place is looked up at most once for a long time.

## Non-goals

- Photos the user adds to an activity (option B). It needs a new Firestore field, a rules change, an
  upload and an edit flow, so it waits for #239.
- Storing a photo or its link in Firestore.
- The "top attractions" list (separate design, `feature/top-attractions`).
- Photos for suggestions, votes or the map.

## Anti-goals (it fails even if it technically works)

- A photo of a neighbouring place ("Ciutat Vella" for "La Rambla", a metro station for a basilica).
- A request to Wikimedia for every row on every visit, which already got this project's IP
  throttled once during testing.
- A photo shown without its license information being reachable.

## Constraints

- AGENTS.md: MVVM and `FeatureRoute -> FeatureScreen`; repositories are interfaces injected from
  the Route; the repository must be safe on the main thread; text and accessibility strings in
  resources; tests use fakes, no live network calls; `./gradlew check` before review.
- The app already depends on Coil (`AsyncImage`) and has `DestinationPhoto` (image URL, creator,
  source URL, license, license URL, title, credit), a disk cache for destination photos
  (`FileDestinationPhotoStore`) and `PhotoCreditsDialog`. These are reused, not duplicated.
- Wikimedia's API rules: a descriptive User-Agent, one request at a time, and respecting a 429.
  Measured on the real API: about 50 requests in a burst gets the caller throttled on every
  Wikimedia API for a while.
- Activities cannot be updated (`allow update, delete: if false`) and Firestore requires their exact
  field set, so nothing is stored on them in this change.
- Measured on five real places with one nearby-articles request each (300 m around the place):
  Sagrada Familia, Potemkin Stairs, Park Guell and Casa Batllo each returned their own article first,
  with a photo. La Rambla, a long street, returned only neighbouring articles ("Ciutat Vella",
  "Liceu"), so a name check is required.

## Approaches considered

- **A. Look the photo up on the phone and cache it (chosen).** No schema change, so it works for
  existing activities. Each phone makes a few requests, cached for weeks.
- **B. Store the photo link on the activity when it is created.** Consistent across devices, but it
  needs a rules change and cannot reach the activities that already exist, because they cannot be
  updated. Rejected for now.
- **C. Fetch the photos on the server and share them (as the top-attractions design does).** Fewer
  requests overall, but a second backend piece for a small feature. Rejected for now; it can be
  adopted later without changing the UI.

## Design

### Lookup

`PlacePhotoRepository.findPhoto(placeName, activityName, latitude, longitude): DestinationPhoto?`
(an interface in `model/place`, with a network implementation and a caching decorator).

1. Ask English Wikipedia for the articles within 300 m of the coordinates, at most 8, with their
   photo and coordinates (`generator=geosearch` with `pageimages`).
2. Score each article by how many of the words of its title appear in the place name or the activity
   name, ignoring case, accents and punctuation (so "Sagrada Familia" matches "Sagrada Familia"
   and "Basilica of the Sagrada Familia"; "Casa Batllo" matches "Batllo House").
3. Accept the best article only if at least half the words of its title matched. On a tie prefer the
   one nearest the place. No accepted article means no photo.
4. Get its license and author from Commons, using the same lookup the destination photos use. A photo
   without a free license is not used.

The name check is what keeps "Ciutat Vella" from being shown for "La Rambla".

### Cache and request etiquette

- One small file per place in the app's cache directory, keyed by the normalised name and the
  coordinates rounded to four decimals (about 10 m), like the destination photo store.
- A found photo is kept 30 days; "no photo" is kept 7 days, so a place without a photo is not
  looked up again on every visit.
- All lookups of the app run one at a time. After a 429 or a 5xx, no lookup is made for 10 minutes
  and the rows show the icon.
- A row asks for its photo only when it is shown, not when the list is built.

### UI

- `ItineraryActivity` gains `latitude`, `longitude` (from `Activity.location`). The row keeps its
  time and text, and adds a 56 dp rounded thumbnail at the end.
- While loading, and when there is no photo, the thumbnail is a neutral place icon in the row's
  colours.
- The thumbnail is decorative for screen readers (the row already reads the name and the place),
  except that when a photo is shown it is a button that opens `PhotoCreditsDialog`, with an
  accessible label from resources ("Photo credit for <place>").
- On narrow screens or with large text the thumbnail shrinks to 48 dp; it never pushes the text off
  the row.
- State lives in the ViewModel: a map from activity id to `Loading`, `Photo` or `None`, filled when
  a row is shown. The Route passes the repository in; the Screen only renders state.

### Tests (fakes, no live calls)

- The name check with the five measured places: the four matches pass, La Rambla yields none.
- The repository against recorded Wikipedia and Commons responses: accepted photo, rejected by name,
  no free license, 429 and the pause, cached hit, cached miss.
- The ViewModel: a row asks once, the single lookup queue, a failure shows the icon.
- The UI: icon while loading, thumbnail when found, credits dialog opens, narrow screen layout.

## Decisions made on the user's behalf (calls, not agreed)

- Search radius 300 m, up to 8 articles, accept at half the title words, English Wikipedia only.
- 56 dp thumbnail at the end of the row, 48 dp on small screens.
- 30 days for a found photo, 7 days for none, 10 minutes of silence after a throttle.
- Tap the thumbnail for the credits.
- The thumbnail is generic (place icon), not a per-category icon, because the category is not stored
  on activities. A per-category icon can follow when it is.

## Left to the builder

- Exact word normalisation and the scoring function, within the rule above.
- How the Commons license lookup is shared with the destination photos without a risky refactor.
- Image size requested (thumbnail width) and the Coil settings.
- Whether the lookup queue lives in the repository or a small shared object.

## Risks and unknowns

- Small or little-known places have no article; they show the icon, which is the intended outcome.
- Names in other languages ("Batllo House" against "Casa Batllo") may fall below the half-word
  threshold; the icon is the safe result. Wikidata labels could widen the match later.
- Throttling by Wikimedia of a shared IP (a university network, an emulator host) can leave rows on
  the icon for a while.
- The photos come from Wikipedia and Wikimedia Commons, so the credits must stay reachable.
