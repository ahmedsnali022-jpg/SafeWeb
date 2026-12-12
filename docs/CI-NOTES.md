# Reading CI status

The safeweb branch reports through the `ci-status` branch, not the Actions API (which this
token cannot read).

- `ci-status.json?ref=ci-status` holds the run number, sha, per-step status and time.
- `ci-tail.log?ref=ci-status` holds the tail of the failing run.

**Runs finish out of order.** `ci-status.json` is overwritten by whichever run finishes last,
so the newest line is not necessarily the newest commit. On 2026-12-12 a run for an older
commit overwrote the status of a newer one three times in an hour, and a status read as "the
build is red" when the commit in question had not been built at all.

Always compare the `sha` field with the commit you are waiting for before concluding anything.
A green run for a different sha proves nothing about yours.

Policy tables are packaged per run as `policy-tables-<run>.zip` with a `.sha256` beside it on
the release, and that archive is the artifact other apps consume.
