#!/usr/bin/env bash
#
# Build Tasbih's Android APK locally.
#
# Tasbih is sideloaded only. The release APK is signed with the project's
# debug keystore, which is backed up to ~/.config/tasbih so updates keep the
# same signature across clean prebuilds and preserve SQLite data.
#
# Usage:
#   ./build.sh                 # incremental release APK
#   ./build.sh --fast          # same, overwrite the same-version APK
#   ./build.sh --debug         # debug APK
#   ./build.sh --clean         # wipe native build output first
#   ./build.sh --clean-only    # remove build output and old APKs, then exit
#   ./build.sh --replace       # overwrite an existing same-version APK
#   ./build.sh --keep-old      # keep every APK already in dist/
#   ./build.sh --install       # build then adb install -r
#   ./build.sh --publish       # upload the release APK to dhivehinoos
#
# Publishing uses DHIVEHINOOS_URL / DHIVEHINOOS_API_KEY from
# ~/.config/tasbih/publish.env, or the key saved by Tailuscalu in
# ~/.config/tailuscalu/hosting.json. The APK is served at
# https://dhivehinoos.net/download/tasbih-latest.apk
#
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
cd "$ROOT"

MODE="release"
DO_CLEAN=0
DO_CLEAN_ONLY=0
DO_INSTALL=0
DO_REPLACE=0
DO_PUBLISH=0
KEEP_OLD=0

for arg in "$@"; do
  case "$arg" in
    --debug) MODE="debug" ;;
    --release) MODE="release" ;;
    --clean) DO_CLEAN=1 ;;
    --clean-only) DO_CLEAN_ONLY=1 ;;
    --install) DO_INSTALL=1 ;;
    --replace) DO_REPLACE=1 ;;
    --fast) DO_REPLACE=1 ;;
    --keep-old) KEEP_OLD=1 ;;
    --publish) DO_PUBLISH=1 ;;
    -h|--help)
      sed -n '2,24p' "$0" | sed 's/^# \{0,1\}//'
      exit 0
      ;;
    *)
      echo "Unknown option: $arg" >&2
      exit 2
      ;;
  esac
done

log() { printf '\n\033[1;34m[build]\033[0m %s\n' "$*"; }
warn() { printf '\n\033[1;33m[build]\033[0m %s\n' "$*"; }
die() { printf '\n\033[1;31m[build] ERROR:\033[0m %s\n' "$*" >&2; exit 1; }

load_publish_env() {
  local env_file="${XDG_CONFIG_HOME:-$HOME/.config}/tasbih/publish.env"
  if [ -f "$env_file" ]; then
    set -a
    # shellcheck disable=SC1090
    . "$env_file"
    set +a
  fi
  if [ -z "${DHIVEHINOOS_API_KEY:-}" ]; then
    local hosting="${XDG_CONFIG_HOME:-$HOME/.config}/tailuscalu/hosting.json"
    if [ -f "$hosting" ] && command -v node >/dev/null; then
      DHIVEHINOOS_URL="${DHIVEHINOOS_URL:-$(node -e "try{process.stdout.write(require(process.argv[1]).url||'')}catch{}" "$hosting" 2>/dev/null || true)}"
      DHIVEHINOOS_API_KEY="${DHIVEHINOOS_API_KEY:-$(node -e "try{process.stdout.write(require(process.argv[1]).key||'')}catch{}" "$hosting" 2>/dev/null || true)}"
    fi
  fi
}

publish_apk() {
  [ "$MODE" = "release" ] || return 0
  [ "$DO_PUBLISH" -eq 1 ] || return 0

  load_publish_env
  local url="${DHIVEHINOOS_URL:-https://dhivehinoos.net}"
  local key="${DHIVEHINOOS_API_KEY:-}"
  if [ -z "$key" ]; then
    warn "publish skipped: set DHIVEHINOOS_API_KEY in ~/.config/tasbih/publish.env"
    return 0
  fi
  if ! command -v curl >/dev/null; then
    warn "publish skipped: curl is not on PATH"
    return 0
  fi

  local sha remote_sha
  sha="$(sha256sum "$OUT" | awk '{print $1}')"
  remote_sha="$(
    curl -fsS --connect-timeout 15 --max-time 30 \
      "${url%/}/api/v1/creations/release/?slug=tasbih" 2>/dev/null \
      | node -e 'let s="";process.stdin.on("data",d=>s+=d).on("end",()=>{try{process.stdout.write(JSON.parse(s).sha256||"")}catch{}})'
  )" || true
  if [ -n "$remote_sha" ] && [ "$remote_sha" = "$sha" ]; then
    log "dhivehinoos already has this APK (sha256 $sha); skipping upload"
    return 0
  fi

  local response
  response="$(mktemp)"
  log "publishing $OUT to $url ..."
  if curl -fSsS --connect-timeout 15 --max-time 900 \
      -X POST "${url%/}/api/v1/creations/release/" \
      -H "X-API-Key: $key" \
      -F "kind=app" \
      -F "slug=tasbih" \
      -F "title=Tasbih — Hands-Free Offline Recitation Counter" \
      -F "version=$VERSION" \
      -F "sha256=$sha" \
      -F "category=tech" \
      -F "excerpt=100% offline hands-free tasbih counter that counts audible or silently lip-moved recitations while driving." \
      -F "content=Tasbih is a 100% offline, hands-free Android tasbih counter for driving. It uses the microphone and front camera together to count recitations spoken aloud, whispered, or silently mouthed with zero double-counting, with headless lip analysis (no video preview while driving), guided 4-rep enrollment, saved tasbih profiles with daily counts and history in local SQLite, and an AMOLED black driving-safe UI. No accounts, telemetry, cloud APIs, or remote inference." \
      -F "apk=@$OUT;filename=tasbih-latest.apk;type=application/vnd.android.package-archive" \
      -o "$response"; then
    log "published: $(cat "$response")"
    log "download URL: ${url%/}/download/tasbih-latest.apk"
  else
    warn "publish failed; APK remains at $OUT"
    if [ -s "$response" ]; then
      warn "response: $(cat "$response")"
    fi
  fi
  rm -f "$response"
}

free_kb() { df -Pk "$ROOT" | awk 'NR==2 {print $4}'; }
free_gb() { echo "$(( $(free_kb) / 1024 / 1024 ))"; }

prune_dist() {
  if [ "$KEEP_OLD" -eq 1 ] || [ ! -d dist ]; then
    return 0
  fi
  local -A keep=()
  local -a files
  local mode apk
  shopt -s nullglob
  for mode in release debug; do
    files=(dist/tasbih-*-"$mode".apk)
    if [ "${#files[@]}" -gt 0 ]; then
      apk="$(printf '%s\n' "${files[@]}" | sort -V | tail -n1)"
      keep["$apk"]=1
    fi
  done
  for apk in dist/tasbih-*.apk; do
    if [ -n "${keep[$apk]:-}" ]; then continue; fi
    log "removing old APK $apk"
    rm -f -- "$apk"
  done
}

clean_outputs() {
  log "removing native build output"
  rm -rf android/app/build android/build android/app/.cxx android/.cxx \
    android/.gradle android/.kotlin modules/tasbih-detector/android/build
}

if [ "$DO_CLEAN_ONLY" -eq 1 ]; then
  prune_dist
  if [ -d android ]; then clean_outputs; fi
  exit 0
fi

command -v node >/dev/null || die "node is not on PATH"
command -v npm >/dev/null || die "npm is not on PATH"
command -v java >/dev/null || die "java is not on PATH (need JDK 17+)"

JAVA_MAJOR="$(java -version 2>&1 | sed -n 's/.*version "\([0-9]*\).*/\1/p' | head -n1)"
if [ -n "$JAVA_MAJOR" ] && [ "$JAVA_MAJOR" -lt 17 ]; then
  die "JDK 17+ is required (found $JAVA_MAJOR)"
fi

if [ -z "${ANDROID_HOME:-${ANDROID_SDK_ROOT:-}}" ] && [ ! -f android/local.properties ]; then
  for sdk in "$HOME/Android/Sdk" "$HOME/android-sdk" /usr/lib/android-sdk; do
    if [ -d "$sdk" ]; then export ANDROID_HOME="$sdk"; break; fi
  done
fi
[ -n "${ANDROID_HOME:-${ANDROID_SDK_ROOT:-}}" ] || [ -f android/local.properties ] \
  || die "ANDROID_HOME / ANDROID_SDK_ROOT is not set"

VERSION="$(node -p "require('./package.json').version")"
APP_VERSION="$(node -p "require('./app.json').expo.version")"
[ "$VERSION" = "$APP_VERSION" ] || die "version mismatch: package.json $VERSION, app.json $APP_VERSION"

log "free disk: $(free_gb) GB"
if [ "$(free_gb)" -lt 2 ]; then
  warn "low disk; removing old APKs and native build output first"
  prune_dist
  if [ -d android ]; then clean_outputs; fi
  [ "$(free_gb)" -ge 2 ] || die "need at least 2 GB free; currently $(free_gb) GB"
fi

log "provisioning offline models"
bash scripts/fetch-models.sh

if [ ! -d node_modules ]; then
  log "node_modules missing; installing with npm ci"
  npm ci
fi

log "typechecking"
npm run typecheck

KEYSTORE_BACKUP="${XDG_CONFIG_HOME:-$HOME/.config}/tasbih/debug.keystore"
mkdir -p "$(dirname "$KEYSTORE_BACKUP")"

NEEDS_PREBUILD=0
if [ ! -d android ]; then NEEDS_PREBUILD=1; fi

if [ -f android/app/build.gradle ]; then
  GRADLE_VERSION="$(sed -n 's/^[[:space:]]*versionName "\(.*\)"/\1/p' android/app/build.gradle | head -n1)"
  if [ -n "$GRADLE_VERSION" ] && [ "$GRADLE_VERSION" != "$APP_VERSION" ]; then
    log "android version $GRADLE_VERSION does not match app.json $APP_VERSION; refreshing prebuild"
    NEEDS_PREBUILD=1
  fi
fi

if [ "$NEEDS_PREBUILD" -eq 1 ]; then
  log "running expo prebuild"
  CI=1 npx expo prebuild --platform android --no-install
fi

# Bundle the milestone chime into Android raw resources.
if [ -f android/app/src/main/AndroidManifest.xml ]; then
  mkdir -p android/app/src/main/res/raw
  cp assets/audio/milestone_chime.wav android/app/src/main/res/raw/milestone_chime.wav
fi

# Hook hardware volume keys into the native detector (idempotent patch).
MAIN_ACTIVITY="android/app/src/main/java/com/local/tasbih/MainActivity.kt"
if [ -f "$MAIN_ACTIVITY" ] && ! grep -q "VolumeKeyDispatcher" "$MAIN_ACTIVITY"; then
  log "patching MainActivity for hardware volume key intercept"
  node -e '
    const fs = require("fs");
    const p = process.argv[1];
    let s = fs.readFileSync(p, "utf8");
    if (!s.includes("VolumeKeyDispatcher")) {
      const hook = `  override fun dispatchKeyEvent(event: android.view.KeyEvent): Boolean {\n    if (expo.modules.tasbihdetector.VolumeKeyDispatcher.dispatchKeyEvent(event)) return true\n    return super.dispatchKeyEvent(event)\n  }\n\n`;
      s = s.replace(/  override fun invokeDefaultOnBackPressed\(\) \{/, hook + "  override fun invokeDefaultOnBackPressed() {");
      if (!s.includes("VolumeKeyDispatcher")) {
        const idx = s.lastIndexOf("}");
        s = s.slice(0, idx) + hook + s.slice(idx);
      }
    }
    fs.writeFileSync(p, s);
  ' "$MAIN_ACTIVITY"
fi

# Ensure native model assets are not compressed so MediaPipe/ONNX can mmap them.
APP_GRADLE="android/app/build.gradle"
if [ -f "$APP_GRADLE" ] && ! grep -q 'noCompress += \["task", "onnx"\]' "$APP_GRADLE"; then
  log "patching androidResources.noCompress for task/onnx assets"
  node -e '
    const fs = require("fs");
    const p = process.argv[1];
    let s = fs.readFileSync(p, "utf8");
    if (!/noCompress\s*\+=\s*\["task",\s*"onnx"\]/.test(s)) {
      s = s.replace(
        /androidResources\s*\{/,
        "androidResources {\n        noCompress += [\"task\", \"onnx\"]"
      );
      if (!/noCompress\s*\+=\s*\["task",\s*"onnx"\]/.test(s)) {
        s = s.replace(
          /(packagingOptions\s*\{)/,
          "$1\n    androidResources {\n        noCompress += [\"task\", \"onnx\"]\n    }"
        );
      }
    }
    fs.writeFileSync(p, s);
  ' "$APP_GRADLE"
fi

if [ -f "$KEYSTORE_BACKUP" ]; then
  cp "$KEYSTORE_BACKUP" android/app/debug.keystore
  log "restored stable debug keystore"
elif [ -f android/app/debug.keystore ]; then
  cp android/app/debug.keystore "$KEYSTORE_BACKUP"
  chmod 600 "$KEYSTORE_BACKUP"
  log "backed up debug keystore for future updates"
fi

if [ "$DO_CLEAN" -eq 1 ]; then
  clean_outputs
fi

if [ "$MODE" = "debug" ]; then
  TASK="assembleDebug"
  APK_REL="android/app/build/outputs/apk/debug/app-debug.apk"
else
  TASK="assembleRelease"
  APK_REL="android/app/build/outputs/apk/release/app-release.apk"
fi

GRADLE_ARGS=(
  "$TASK"
  -PreactNativeArchitectures=arm64-v8a
  -Pandroid.enableMinifyInReleaseBuilds=false
)

log "building $TASK (arm64-v8a)"
(
  cd android
  ./gradlew "${GRADLE_ARGS[@]}"
)

[ -f "$APK_REL" ] || die "APK not found at $APK_REL"

mkdir -p dist
OUT="dist/tasbih-${VERSION}-${MODE}.apk"

if [ -f "$OUT" ]; then
  if [ "$DO_REPLACE" -eq 1 ]; then
    rm -f "$OUT"
  else
    die "$OUT exists. Use --replace to overwrite it, or bump the version."
  fi
fi

cp "$APK_REL" "$OUT"
log "APK ready: $OUT ($(du -h "$OUT" | cut -f1))"
prune_dist

find_build_tool() {
  local name="$1" version
  for version in $(ls -1 "${ANDROID_HOME:-}/build-tools" 2>/dev/null | sort -Vr); do
    if [ -x "${ANDROID_HOME:-}/build-tools/$version/$name" ]; then
      printf '%s\n' "${ANDROID_HOME:-}/build-tools/$version/$name"
      return 0
    fi
  done
  return 1
}

AAPT2="$(find_build_tool aapt2 || true)"
if [ -n "$AAPT2" ]; then
  log "APK permissions"
  "$AAPT2" dump permissions "$OUT" | sed 's/^/  /'
fi

APKSIGNER="$(find_build_tool apksigner || true)"
if [ -n "$APKSIGNER" ]; then
  "$APKSIGNER" verify --print-certs "$OUT" | head -4 | sed 's/^/  /'
fi

publish_apk

if [ "$DO_INSTALL" -eq 1 ]; then
  command -v adb >/dev/null || die "adb is not on PATH"
  adb get-state >/dev/null 2>&1 || die "no adb device/emulator connected"
  log "installing $OUT"
  adb install -r "$OUT"
fi
