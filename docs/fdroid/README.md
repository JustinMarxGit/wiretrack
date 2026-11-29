# Getting WireTrack into F-Droid

The app is ready for F-Droid: no Google Play Services, only open-source libraries, the store text and screenshots
are in `android/fastlane/metadata/android/en-US/`, and F-Droid builds pass `-Pwiretrack.selfUpdate=false` so the
built-in GitHub updater is left out (F-Droid does the updating).

## IzzyOnDroid (quick, uses the APKs from GitHub releases)

Open an issue at https://github.com/IzzySoft/repo/issues ("App inclusion request") with the repository link.

## Official F-Droid (built from source by F-Droid)

1. Make a GitLab account and fork https://gitlab.com/fdroid/fdroiddata.
2. Copy `io.github.justinmarxgit.wiretrack.yml` from this folder to `metadata/` in the fork.
3. Check it: `fdroid readmeta`, `fdroid rewritemeta io.github.justinmarxgit.wiretrack`, `fdroid build -v -l io.github.justinmarxgit.wiretrack`.
4. Open a merge request. Reviewers may ask for changes; new releases are picked up from the `v*` tags.

`AllowedAPKSigningKeys` is the release key's certificate. With reproducible builds F-Droid can ship the APK signed
with that same key, so people can move between GitHub, IzzyOnDroid and F-Droid without reinstalling.
