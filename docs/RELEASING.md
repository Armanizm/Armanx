# Releasing Armanx

Releases are automatic (`.github/workflows/auto-release.yml`). No manual GitHub step is needed.

1. In the change (a PR is best), raise `versionCode` (by 1) and `versionName` in `app/build.gradle`.
2. Add a new entry at the top of `CHANGELOG.md`, same shape as the others:
   `## X.Y — versionCode N — YYYY-MM-DD — «name»`, Persian bullets, and one `- EN: ...` bullet.
3. Optional: `release-notes.json` with `{"fa": "...", "en": "..."}` for the short in-app update notes
   (otherwise the first Persian bullet and the EN bullet of the top CHANGELOG entry are used, max 400 chars).
4. Merge into `main`.

The workflow then runs the unit tests, builds the APK with the official key (certificate checked),
commits `apk/Armanx-X.Y.apk` and `version.json` to `main` (the in-app updater offers it), and creates
the GitHub Release `vX.Y` with the APK and `SHA256SUMS.txt`.

If tests fail nothing is published: fix, and merge again (same version numbers are fine).
Pull requests also get "PR checks" (`ci.yml`): tests plus a signed APK artifact for trying on a phone.
Do not push `v*` tags by hand; `release.yml` stays only for rebuilding an old tag manually.
