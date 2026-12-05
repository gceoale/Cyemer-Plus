#!/usr/bin/env bash
# Builds Cyemer.app (with the current Cyemer jar inside) and installs it to
# ~/Applications. Run from anywhere:  bash macos/build-app.sh
# Pass --no-jar to skip `gradlew build` and bundle the jar already built.
set -euo pipefail

APP_NAME="Cyemer"
BUNDLE_ID="com.gceoale.Cyemer"
HERE="$(cd "$(dirname "$0")" && pwd)"
ROOT="$(cd "$HERE/.." && pwd)"
OUT="$HERE/build"
APP="$OUT/$APP_NAME.app"
# /Applications, not ~/Applications: Spotlight (and with it the app launcher)
# may not index the home folder, so an app there never shows up to open.
INSTALL_DIR="/Applications"
[[ -w "$INSTALL_DIR" ]] || INSTALL_DIR="$HOME/Applications"

if [[ "${1:-}" != "--no-jar" ]]; then
    echo "==> gradlew build"
    (cd "$ROOT" && ./gradlew build -q)
fi
JAR="$(ls -t "$ROOT"/build/libs/cyemer-*.jar 2>/dev/null | grep -v -- '-sources' | head -1 || true)"
if [[ -z "$JAR" ]]; then
    echo "No jar in $ROOT/build/libs. Run ./gradlew build first." >&2
    exit 1
fi

echo "==> swift build -c release"
(cd "$HERE" && swift build -c release)
BIN="$(cd "$HERE" && swift build -c release --show-bin-path)/Cyemer"

echo "==> bundling"
rm -rf "$APP"
mkdir -p "$APP/Contents/MacOS" "$APP/Contents/Resources"
cp "$BIN" "$APP/Contents/MacOS/$APP_NAME"
# -p keeps the jar's build time, which the app compares with the jar in
# ~/Library/Cyemer to decide which is newer.
cp -p "$JAR" "$APP/Contents/Resources/cyemer.jar"

ICONSET="$OUT/AppIcon.iconset"
rm -rf "$ICONSET"
mkdir -p "$ICONSET"
for size in 16 32 128 256 512; do
    sips -z $size $size "$HERE/AppIcon.png" --out "$ICONSET/icon_${size}x${size}.png" >/dev/null
    sips -z $((size * 2)) $((size * 2)) "$HERE/AppIcon.png" --out "$ICONSET/icon_${size}x${size}@2x.png" >/dev/null
done
iconutil -c icns "$ICONSET" -o "$APP/Contents/Resources/AppIcon.icns"

VERSION="$(date +%Y.%m.%d)"
cat > "$APP/Contents/Info.plist" <<PLIST
<?xml version="1.0" encoding="UTF-8"?>
<!DOCTYPE plist PUBLIC "-//Apple//DTD PLIST 1.0//EN" "http://www.apple.com/DTDs/PropertyList-1.0.dtd">
<plist version="1.0">
<dict>
    <key>CFBundleName</key><string>${APP_NAME}</string>
    <key>CFBundleDisplayName</key><string>${APP_NAME}</string>
    <key>CFBundleIdentifier</key><string>${BUNDLE_ID}</string>
    <key>CFBundleVersion</key><string>${VERSION}</string>
    <key>CFBundleShortVersionString</key><string>${VERSION}</string>
    <key>CFBundleExecutable</key><string>${APP_NAME}</string>
    <key>CFBundleIconFile</key><string>AppIcon</string>
    <key>CFBundlePackageType</key><string>APPL</string>
    <key>CFBundleInfoDictionaryVersion</key><string>6.0</string>
    <key>LSMinimumSystemVersion</key><string>14.0</string>
    <key>LSApplicationCategoryType</key><string>public.app-category.games</string>
    <key>NSHighResolutionCapable</key><true/>
    <key>NSPrincipalClass</key><string>NSApplication</string>
</dict>
</plist>
PLIST

# A real signing identity keeps the app's identity stable across rebuilds, so
# macOS remembers permissions it was given (reading an external drive the
# instances are on). Ad-hoc signing makes every rebuild a new app to macOS.
SIGN_ID="${CYEMER_SIGN_ID:-$(security find-identity -v -p codesigning 2>/dev/null | awk '/Apple Development/ {print $2; exit}')}"
if [[ -n "$SIGN_ID" ]]; then
    echo "==> codesign with $SIGN_ID"
    codesign --force --deep --sign "$SIGN_ID" "$APP" >/dev/null
else
    echo "==> ad-hoc codesign (no Apple Development identity found)"
    codesign --force --deep --sign - "$APP" >/dev/null
fi

echo "==> installing to $INSTALL_DIR"
mkdir -p "$INSTALL_DIR"
if pgrep -xq "$APP_NAME"; then
    osascript -e "tell application id \"$BUNDLE_ID\" to quit" >/dev/null 2>&1 || true
    for _ in $(seq 1 50); do pgrep -xq "$APP_NAME" || break; sleep 0.1; done
fi
rm -rf "$INSTALL_DIR/$APP_NAME.app"
ditto "$APP" "$INSTALL_DIR/$APP_NAME.app"
# An older copy elsewhere would show up twice in the launcher.
for old in "/Applications/$APP_NAME.app" "$HOME/Applications/$APP_NAME.app"; do
    [[ "$old" != "$INSTALL_DIR/$APP_NAME.app" && -d "$old" ]] && rm -rf "$old"
done
# Tell Launch Services and Spotlight about it now rather than whenever they next look.
/System/Library/Frameworks/CoreServices.framework/Frameworks/LaunchServices.framework/Support/lsregister -f "$INSTALL_DIR/$APP_NAME.app" >/dev/null 2>&1 || true
mdimport "$INSTALL_DIR/$APP_NAME.app" >/dev/null 2>&1 || true

echo ""
echo "Installed $INSTALL_DIR/$APP_NAME.app (jar: $(basename "$JAR"))"
