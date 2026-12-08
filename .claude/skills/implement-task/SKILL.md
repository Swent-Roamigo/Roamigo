---
name: implement-task
description: Use when implementing a Roamigo issue, feature or bug fix. Runs the plan, implement, verify loop that the team's agentic workflow requires, with tests and the architecture rules.
---
<!-- AI assistance was used for implementation support. -->
# Implement a task

Follow [docs/agentic-workflow.md](../../../docs/agentic-workflow.md) steps 1 to 4. `AGENTS.md` is already loaded; the area's nested `AGENTS.md` applies too.

0. **No issue yet?** Do not invent work. Ask the user which issue to take, or offer two or three candidates (an acceptance-criteria gap, a behaviour with no direct test such as a date or time-zone edge, a documented rule with no test) and let them choose. Every pull request needs an issue to link; propose creating one and wait for the answer.
1. **Read first.** Read the issue (`gh issue view <n>`), its acceptance criteria, the code it touches, the tests next to it, and the callers. Write the acceptance criteria as a short list and keep it.
2. **Settle open decisions.** If the issue leaves a product decision open (who may do it, what happens to related data), ask the user once with options and a recommended default. Do not guess silently.
3. **Branch.** One task per branch from the latest `origin/main`, named `feature/...`, `bugfix/...`, `refactor/...`, `docs/...` or `chore/...`.
4. **Implement the smallest change** that meets the criteria. About 300 production lines is the target; split larger work into independently useful steps that each target `main`.
   - `FeatureRoute -> FeatureScreen`; repositories behind interfaces; real implementations in production entry points.
   - User-facing and accessibility text in `strings.xml`; test tags in `C.kt`.
   - If the backend must refuse something, change `firestore.rules`, `database.rules.json` or the callable in the same change.
5. **Test with the code**, including a failure case and an edge case (time zones, offline, duplicate submission, cancellation). Use fakes or emulators. See [docs/testing.md](../../../docs/testing.md).
6. **Verify.** Run `./gradlew :app:ktfmtFormat` and `./gradlew check`; for rules or functions run the emulator tests. Look at visible changes in an emulator, in portrait and landscape.
7. **Stop and hand over** to the `self-review` skill. Do not open the pull request before the review pass.

Never commit `google-services.json`, `local.properties`, `firebase.local.json`, tokens or a personal email.
