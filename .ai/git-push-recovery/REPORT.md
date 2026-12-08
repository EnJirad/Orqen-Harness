# "failed to push some refs" — Root Cause and Fix

## 1. Reported symptom

The app showed:

```
Push ขึ้น Git ไม่สำเร็จ: error: failed to push some refs to 'https://github.com/EnJirad/Orgen.git'
```

There was no further detail, so the failure looked like a credentials or network problem even
though neither was the cause.

## 2. What actually happened

Three independent defects combined:

### RC-1 — The reported line is git's generic trailer, not the cause

`git push` prints the real reason **above** its last line:

```
 ! [rejected]        main -> main (fetch first)          <- actual cause
error: failed to push some refs to '<url>'                <- generic trailer
```

`MainViewModel.kt` built the toast from `sanitizedLog.lines().lastOrNull { isNotBlank }`, which is
always the generic trailer. The classification already existed nowhere, so the message could not
name the cause or the remedy.

### RC-2 — The remote genuinely moved ahead, and the script had no recovery path

The push script ran `set -e` and then `git push` directly
(`MainViewModel.kt`, "Push โปรเจกต์ … ขึ้น Git"). When the remote branch contains commits the
workspace does not have, git rejects the update and the whole script dies, so the app never
offered a way out. The host-side equivalent (`LocalFirstGitEngine.pushLocalCommits`) reported
`"Git push failed."` with no diagnosis while dropping the actual output.

### RC-3 — The remote URL pointed at a materially different repository

In this incident the configured remote was `EnJirad/Orgen.git`
(no `q`), while the project's own repository is `EnJirad/Orqen-Harness.git`. Both exist publicly,
and their histories have diverged far beyond a normal rebase:

| | commits unique to the branch | package root |
|---|---|---|
| local workspace | 189 | `com.jarves.mh` |
| `Orgen` remote | 226 | `com.orqen.harness` |

A fast-forward is impossible and an automatic rebase would rewrite 189 commits onto the wrong
lineage. This is a decision for the user, not an automatic repair, which is why the new
auto-recovery **refuses** when divergence exceeds its bound.

## 3. Fix

### `multiagent/git/GitPushDiagnostics.kt` (new)

Stateless classifier over the full `git push` output, shared by the in-app script, the host-side
engine and the GitHub Actions build path:

- 9 failure kinds: `NON_FAST_FORWARD`, `UNRELATED_HISTORIES`, `AUTHENTICATION`, `PROTECTED_BRANCH`,
  `WORKFLOW_SCOPE`, `LARGE_FILE`, `REMOTE_NOT_FOUND`, `NETWORK`, `UNKNOWN`.
- Most specific marker wins (a missing `workflow` scope is reported as such, not as a bad password).
- `highlights()` keeps the meaningful lines and drops the `hint:` boilerplate and the generic trailer.
- `describeFailure()` returns cause + evidence + remedy.
- `isAutoIntegratable(ahead, behind)` bounds automatic integration to
  `MAX_AUTO_INTEGRATE_COMMITS = 25` combined commits; a pure fast-forward (nothing local) is always
  allowed. Divergence beyond the bound is reported, never rebased.

### `multiagent/git/LocalFirstGitEngine.kt`

`pushLocalCommits` now diagnoses instead of discarding the output, and on a non-fast-forward
rejection performs one bounded, non-destructive recovery: `fetch` → verify clean worktree →
`merge --ff-only` when nothing is local, else `rebase` (aborted on conflict) → retry the push once.
**Force push is never used**, so no remote history can be discarded.

### `ui/MainViewModel.kt`

The in-guest push script no longer dies at the first rejection: it routes output to
`.git/orqen-push.log`, detects a non-fast-forward rejection, integrates within the same bounds
(`fetch`, clean-worktree check, `--ff-only` or `rebase`), and retries once. It applies the same
25-commit bound as the engine, so a wildly divergent remote is never rebased. Each refused step
writes a marker (`diverged-too-far`, `dirty-worktree`, `rebase-conflict`), and the toast plus the
team chat message prefer that marker over git's wording, because it names the actual blocker
(for example "check `git remote -v`, the URL is probably the wrong repository"). The success toast
says when a recovery happened.

The generated script is not covered by unit tests, so it was reconstructed from the Kotlin source
and exercised against real repositories: small divergence recovers with both sides preserved, and
divergence beyond the bound exits non-zero leaving the remote byte-for-byte untouched.

### `runtime/GitHubApkBuild.kt`

A failed sync push used to be swallowed (`onProgress`, then the run continued), so the service could
poll and deliver an APK for a commit that never reached the remote. It now aborts with the
diagnosed reason.

## 4. Verification

- `GitPushDiagnosticsTest` — 11 tests: classification of real git output for every kind, highlight
  selection, script-marker precedence, and two end-to-end tests against a real bare repository that
  reproduce the reported failure and assert (a) the push recovers by rebasing onto the remote,
  (b) no remote commit is lost, (c) the pre-rebase SHA is not published, and (d) uncommitted edits
  are never rebased over.
- Emoji guard (`OverhaulEfficiencyAndReliabilityTest`) — `app/src/main` stays free of pictographs.

Last local run (`:app:testOnlineDebugUnitTest`, both classes): **30 tests, 0 failures**.
`compileOnlineDebugKotlin` reports no errors.

### Building this project on the PocketDev device

`$GRADLE_USER_HOME/gradle.properties` pins `org.gradle.jvmargs=-Xmx512m` together with
`kotlin.compiler.execution.strategy=in-process`, and that file outranks the project
`gradle.properties` for these keys. A full compile of this module therefore dies with
`OutOfMemoryError: Java heap space` locally while CI (which has no such file) succeeds. Override on
the command line instead of editing the repository:

```
gradle -Dorg.gradle.jvmargs="-Xmx5g -XX:MaxMetaspaceSize=1g -Dfile.encoding=UTF-8" \
  :app:testOnlineDebugUnitTest --tests "com.jarves.mh.multiagent.git.GitPushDiagnosticsTest"
```

## 5. Limits

- Nothing here forces a push, so a genuinely divergent remote still needs the user to confirm the
  URL or reconcile manually; the app now explains that instead of hiding it.
- Automatic integration stops at 25 combined commits by design.
- Recovery is single-shot per push.

## 6. If your push still fails

Check the remote first — this is what the incident turned out to be:

```
git remote -v      # is this the repository you meant?
```

`Orgen` and `Orqen-Harness` are different repositories with unrelated trees. A push to the wrong
one cannot be fixed by retrying.
