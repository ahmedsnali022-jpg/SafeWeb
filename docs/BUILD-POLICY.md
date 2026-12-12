# When a build happens

His instruction, 2026-12-13: do not build and publish a new APK every time something is said.
Changes are collected and agreed first, and a build runs only when he says go.

What that means in practice:

- No push to `safeweb` unless the owner has said go, or a run is failing and the fix is the
  only thing in the push. A push costs Actions minutes; the minutes are his.
- Batch. One push per agreed batch of changes, not one per fix. If a run fails on something
  already known to be wrong, fix it locally and push once.
- No release, no APK, no publish outside that. A release tag is a delivery, and delivery is the
  owner's decision, not a side effect of a commit.
- The workflow builds only `:app:assembleBetaDebug` on a push now. The release and scMain
  variants need a deliberate `workflow_dispatch` with `full=true`, or the release step run by
  hand when a signed release is actually being published.
- Repo visibility is the owner's decision and must not be changed to get free minutes before
  `keystore/safeweb-release.jks` and `keystore.properties` are out of the repository: those two
  files together let anyone sign an update that installs over his app.
