<!-- AI assistance was used for implementation support. -->
# Review checklist

Use this list when you review a pull request, as a person or as an agent, and when you review your own change before opening it. It is the checklist [agentic-workflow.md](agentic-workflow.md) refers to. Not every item applies to every change; the point is to have looked.

## Before you start

- [ ] Every CI check is green on the pull request's **current head**, including the Sonar quality gate. Do not approve or comment before that; a new push makes an earlier review stale, so check again right before approving and after any push.
- [ ] You read the linked issue and its acceptance criteria, and the description matches the diff.
- [ ] The pull request is one task of reasonable size (roughly 300 production lines). A larger one explains why.

## Correctness

- [ ] The change does what the issue asks, including each acceptance criterion.
- [ ] Failure paths are handled: no network, a slow or lost response, a refused request, a cancelled coroutine. A `CancellationException` is rethrown, not swallowed.
- [ ] Writes and retries are safe: a duplicate submission and a response lost after the server applied the change leave consistent data.
- [ ] Dates and times use an injected `Clock` and the agreed time zone; day, month and year edges are covered.
- [ ] Lists work empty, with one item and with many; long text and small screens do not hide the primary action.

## Architecture

- [ ] UI and ViewModels do not depend on Firebase or Mapbox types; data access is behind a repository interface.
- [ ] `FeatureRoute -> FeatureScreen`: the screen receives state and callbacks, never a ViewModel, repository or navigation controller.
- [ ] Production entry points use real repositories; fakes appear only in tests, previews or an explicit demo mode.
- [ ] Repository calls the UI makes are safe on the main thread, including parsing.
- [ ] No duplicated logic where a small shared abstraction exists, and no abstraction without a second user.
- [ ] Look at the files the change does *not* touch: does another screen, callable or rule rely on the old behaviour?

## Security and privacy

- [ ] Anything the UI hides or disables is also refused by `firestore.rules`, `database.rules.json` or the callable. A client must not be able to do it by calling the backend directly.
- [ ] Trip data, locations and photos stay readable only by trip members.
- [ ] Location sharing stays optional and visible; camera and location permissions are requested only when needed.
- [ ] No secret, token, personal email or private link is committed, logged, or shown in a screenshot.

## Tests

- [ ] New behaviour has tests, including failure cases and edge cases, not only the main path.
- [ ] Tests assert what a user or caller can observe and would fail if the change were removed.
- [ ] Dependencies are fakes or emulators; nothing makes a live billable call.
- [ ] Coverage of new code is at least 95% in Sonar; the uncovered lines it lists are justified or tested.
- [ ] Backend changes have emulator tests for the allowed case *and* the refused case.

## User interface

- [ ] User-facing and accessibility text are Android string resources (with plurals where needed); controls have content descriptions.
- [ ] A visible action works, or uses the existing feedback for unfinished actions.
- [ ] The screen still works in landscape and on a small display, and the primary action stays reachable.
- [ ] The screen matches the Figma frame it claims to implement; differences are listed in the description.

## Lessons from milestone feedback

- [ ] Each UI-state fact lives in one place; dependent properties are derived, not stored twice.
- [ ] Paginated reads are checked beyond the first page, including empty intermediate pages.
- [ ] Repository calls are not repeated each time a Flow emits or a composable recomposes.
- [ ] Public composables take a `Modifier`, controls have adequate touch targets, and potentially large collections use lazy lists.
- [ ] Important regression tests fail when the safeguard they protect is removed (try removing it).
- [ ] UI-state classes have KDoc, and existing documentation is preserved when code moves.
- [ ] The author is assigned to the pull request, and the revision that is merged is the revision that was reviewed.

## Writing the review

- Write in English, in a respectful tone.
- Say what is wrong, why it matters and what would fix it. Mark each remark **blocking** or **non-blocking**.
- Put a comment on the line it is about. Use the review summary for the overall verdict.
- Approve only code you understand and could explain to someone else.
- Do not block the team: review within a day of the pull request being ready.
