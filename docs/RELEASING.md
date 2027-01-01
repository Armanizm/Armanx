# Releasing Nova

Releases are automatic (`.github/workflows/auto-release.yml`). No manual GitHub step is needed.

1. In the change (a PR is best), raise `versionCode` (by 1) and `versionName` in `app/build.gradle`.
2. Add a new entry at the top of `CHANGELOG.md`, same shape as the others:
   `## X.Y — versionCode N — YYYY-MM-DD — «name»`, Persian bullets, and one `- EN: ...` bullet.
3. Optional: `release-notes.json` with `{"fa": "...", "en": "..."}` for the short in-app update notes
   (otherwise the first Persian bullet and the EN bullet of the top CHANGELOG entry are used, max 400 chars).
4. Merge into `main`.

The workflow then runs the unit tests, builds the APK with the official key (certificate checked),
creates the GitHub Release `vX.Y` with `Armanx-X.Y.apk`, `SHA256SUMS.txt`, and `version.json`, then commits only the compatibility `version.json` to `main`. The APK is no longer added to git. New app versions read metadata from the latest Release first and fall back to raw `main`; older installed versions keep reading raw `version.json`, whose APK URL points to the Release asset.

If tests fail nothing is published: fix, and merge again (same version numbers are fine).
Pull requests also get "PR checks" (`ci.yml`): tests plus a signed APK artifact for trying on a phone.
Do not push `v*` tags by hand; `release.yml` stays only for rebuilding an old tag manually.


## Updater migration — phase 1

This is the compatibility phase. Keep the root `version.json` on `main`: installations predating the Release-aware updater still fetch it from raw GitHub. Its `apk` field points to the versioned Release asset, so those clients can update without downloading APKs from the git repository.

New clients first fetch `version.json` from `https://github.com/Armanizm/Nova_AI/releases/latest/download/version.json`; if that asset is unavailable, they fall back to the raw `main/version.json` URL. Both paths use the same SHA-256 and installed-signing-certificate verification before Android's installer is opened.

The `apk/` directory is intentionally retained in this phase. Removing its tracked APKs from the current tree is a separate phase and must wait until the Release-aware updater has reached existing installations. No git history rewrite is part of phase 1.
