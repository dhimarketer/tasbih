# Project rules

- Always use `./build.sh` (never raw Gradle) for APK builds.
- `build.sh` defaults to an incremental release APK and only overwrites
  `dist/tasbih-<version>-<mode>.apk` with `--fast`/`--replace`. Before a new
  release build, bump the version in `package.json`, `app.json`, and
  `android/app/build.gradle`, or pass `--fast` to replace the same version.
- `./build.sh --publish` uploads the release APK to
  `https://dhivehinoos.net/download/tasbih-latest.apk` (HTTPS API only, no SSH).
- `build.sh` calls `scripts/fetch-models.sh` automatically, which downloads and
  SHA-256-verifies the four offline models into
  `modules/tasbih-detector/android/src/main/assets/` (gitignored).
- Before claiming completion, run:
  - `npm run typecheck`
  - `npm test`
  - `(cd android && ./gradlew :tasbih-detector:testDebugUnitTest)`
- Never SSH into any remote host; everything in this project is local/offline.
- Native models and raw camera/audio frames are never uploaded or persisted.
