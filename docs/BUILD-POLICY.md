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

## The signing key: where it lives, and the one command that rewrites history

The key must never be lost and must never be public. It cannot be rotated: Android only
accepts an update signed by the same key, so a new key means uninstall and reinstall, which
costs him everything stored in the app - the password and the lists.

**Durable home, in this order.**

1. **Repository secrets.** `KEYSTORE_BASE64` (the .jks, base64-encoded), `KEYSTORE_STORE_PASSWORD`,
   `KEYSTORE_KEY_ALIAS`, `KEYSTORE_KEY_PASSWORD`. The workflow decodes them into
   `keystore/safeweb-release.jks` and `keystore.properties` at build time, both git-ignored. This
   is the copy CI uses and it does not depend on any sandbox surviving.
2. **A private repository of its own** (for example `SafeWeb-keys`), holding the .jks and the
   properties file, never built from and never made public. Secrets are per-repository and are
   not exportable, so this is the copy that survives the main repo being deleted, renamed or
   transferred.
3. **An encrypted archive in his own custody**, made with `age` or `gpg`, stored somewhere he
   already backs up. This is the only copy that survives losing the GitHub account itself.

What is NOT a durable home: this sandbox (`/tmp/keysafe` here is a working copy, gone when the
sandbox is), and the vault, which stores text secrets write-only - the password can be read by
the build but a .jks cannot be restored from it.

**Removing it from history, when he decides.** Files are already deleted from the tree and
git-ignored in this commit. The history still has them, so a public repo would leak the key
until the rewrite runs. This is the one deliberate step:

```bash
cd /tmp/scw
# rewrite every commit, dropping the two paths
git filter-branch --force --index-filter \
  'git rm -r --cached --ignore-unmatch keystore keystore.properties' \
  --prune-empty --tag-name-filter cat -- --all
# then push the rewritten branch and tags
T="$(tr -d '\n\r' < /home/sandbox/.vault/github-token-safeweb-b8d252/password)"
B64=$(printf 'x-access-token:%s' "$T" | base64 -w0)
git -c http.extraheader="Authorization: Basic $B64" push -f origin safeweb main
git -c http.extraheader="Authorization: Basic $B64" push -f --tags origin
```

Costs and caveats, so nobody is surprised: every commit sha changes, so the old release tags
point at commits that no longer exist on the branch; old objects stay fetchable by sha on
GitHub until it garbage-collects them, which is not instant and not something we control; and
any existing clone - including this sandbox - still holds the key. Rotating is not an option,
so if the repo was ever public with the key in it, the only safe move is a new key and an
uninstall on his phone.
