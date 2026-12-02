#!/bin/bash
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
DESKTOP="$HOME/Desktop"
INSTALL_DIR="$HOME/Applications"
APP="$INSTALL_DIR/Atlas.app"
DESKTOP_APP="$DESKTOP/Atlas.app"
BUILD_DIR="$(mktemp -d /tmp/atlas-app.XXXXXX)"
trap 'rm -rf "$BUILD_DIR"' EXIT

mkdir -p "$BUILD_DIR/Atlas.app/Contents/MacOS" "$BUILD_DIR/Atlas.app/Contents/Resources" "$BUILD_DIR/Atlas.iconset"

cat > "$BUILD_DIR/render-icon.swift" <<'SWIFT'
import AppKit
import Foundation

let destination = URL(fileURLWithPath: CommandLine.arguments[1], isDirectory: true)
let sizes: [(String, Int)] = [
    ("icon_16x16.png", 16), ("icon_16x16@2x.png", 32),
    ("icon_32x32.png", 32), ("icon_32x32@2x.png", 64),
    ("icon_128x128.png", 128), ("icon_128x128@2x.png", 256),
    ("icon_256x256.png", 256), ("icon_256x256@2x.png", 512),
    ("icon_512x512.png", 512), ("icon_512x512@2x.png", 1024)
]
let green = NSColor(calibratedRed: 0.05, green: 0.19, blue: 0.15, alpha: 1)
let land = NSColor(calibratedRed: 0.29, green: 0.56, blue: 0.42, alpha: 1)
let gold = NSColor(calibratedRed: 0.91, green: 0.72, blue: 0.39, alpha: 1)

for (name, pixels) in sizes {
    let rep = NSBitmapImageRep(bitmapDataPlanes: nil, pixelsWide: pixels, pixelsHigh: pixels,
                               bitsPerSample: 8, samplesPerPixel: 4, hasAlpha: true,
                               isPlanar: false, colorSpaceName: .deviceRGB,
                               bytesPerRow: 0, bitsPerPixel: 0)!
    NSGraphicsContext.saveGraphicsState()
    let context = NSGraphicsContext(bitmapImageRep: rep)!
    NSGraphicsContext.current = context
    context.cgContext.scaleBy(x: CGFloat(pixels) / 1024, y: CGFloat(pixels) / 1024)
    context.imageInterpolation = .high

    let tile = NSBezierPath(roundedRect: NSRect(x: 18, y: 18, width: 988, height: 988), xRadius: 218, yRadius: 218)
    green.setFill(); tile.fill()

    for (inset, alpha, width) in [(112.0, 0.28, 7.0), (154.0, 0.42, 8.0), (198.0, 0.56, 9.0)] {
        let ring = NSBezierPath(ovalIn: NSRect(x: inset, y: inset, width: 1024 - inset * 2, height: 1024 - inset * 2))
        land.withAlphaComponent(alpha).setStroke(); ring.lineWidth = width; ring.stroke()
    }

    let orbit = NSBezierPath()
    orbit.move(to: NSPoint(x: 172, y: 362))
    orbit.curve(to: NSPoint(x: 830, y: 673), controlPoint1: NSPoint(x: 292, y: 714), controlPoint2: NSPoint(x: 718, y: 254))
    gold.withAlphaComponent(0.88).setStroke(); orbit.lineWidth = 12; orbit.stroke()

    let marker = NSBezierPath(ovalIn: NSRect(x: 470, y: 470, width: 84, height: 84))
    gold.setFill(); marker.fill()
    let core = NSBezierPath(ovalIn: NSRect(x: 492, y: 492, width: 40, height: 40))
    green.setFill(); core.fill()

    for (x, y) in [(310.0, 310.0), (744.0, 734.0), (722.0, 300.0)] {
        let dot = NSBezierPath(ovalIn: NSRect(x: x, y: y, width: 18, height: 18))
        gold.withAlphaComponent(0.85).setFill(); dot.fill()
    }

    context.flushGraphics()
    NSGraphicsContext.restoreGraphicsState()
    let png = rep.representation(using: .png, properties: [:])!
    try png.write(to: destination.appendingPathComponent(name), options: .atomic)
}
SWIFT

swift "$BUILD_DIR/render-icon.swift" "$BUILD_DIR/Atlas.iconset"
iconutil -c icns "$BUILD_DIR/Atlas.iconset" -o "$BUILD_DIR/Atlas.app/Contents/Resources/Atlas.icns"
swiftc -parse-as-library -swift-version 5 -O -framework AppKit -framework Foundation \
    "$ROOT/scripts/AtlasLauncher.swift" -o "$BUILD_DIR/Atlas.app/Contents/MacOS/Atlas"

PROJECT_ROOT="$ROOT" APP_BUNDLE="$BUILD_DIR/Atlas.app" /usr/bin/python3 - <<'PY'
import os, plistlib
from pathlib import Path

bundle = Path(os.environ["APP_BUNDLE"])
root = Path(os.environ["PROJECT_ROOT"])
info = {
    "CFBundleName": "Atlas",
    "CFBundleDisplayName": "Atlas Geospatial Workspace",
    "CFBundleIdentifier": "com.local.atlas.presenter",
    "CFBundleVersion": "1.0",
    "CFBundleShortVersionString": "1.0",
    "CFBundlePackageType": "APPL",
    "CFBundleExecutable": "Atlas",
    "CFBundleIconFile": "Atlas.icns",
    "LSMinimumSystemVersion": "13.0",
    "NSHighResolutionCapable": True,
    "AtlasProjectRoot": str(root),
}
with (bundle / "Contents/Info.plist").open("wb") as f:
    plistlib.dump(info, f)
PY

chmod +x "$BUILD_DIR/Atlas.app/Contents/MacOS/Atlas"
codesign --force --deep --sign - "$BUILD_DIR/Atlas.app" >/dev/null
mkdir -p "$INSTALL_DIR" "$DESKTOP"
if [[ -e "$APP" ]]; then
    existing_id="$(/usr/libexec/PlistBuddy -c 'Print :CFBundleIdentifier' "$APP/Contents/Info.plist" 2>/dev/null || true)"
    if [[ "$existing_id" == "com.local.atlas.presenter" ]]; then
        rm -rf "$APP"
    else
        echo "Refusing to overwrite an unrelated app at $APP." >&2
        exit 2
    fi
fi
if [[ -e "$DESKTOP_APP" && ! -L "$DESKTOP_APP" ]]; then
    existing_id="$(/usr/libexec/PlistBuddy -c 'Print :CFBundleIdentifier' "$DESKTOP_APP/Contents/Info.plist" 2>/dev/null || true)"
    if [[ "$existing_id" == "com.local.atlas.presenter" ]]; then
        rm -rf "$DESKTOP_APP"
    else
        echo "Refusing to replace the unrelated Desktop item at $DESKTOP_APP." >&2
        exit 2
    fi
fi
if [[ -L "$DESKTOP_APP" ]]; then
    link_target="$(readlink "$DESKTOP_APP")"
    if [[ "$link_target" == "$APP" ]]; then
        rm "$DESKTOP_APP"
    else
        echo "Refusing to replace the unrelated Desktop link at $DESKTOP_APP." >&2
        exit 2
    fi
fi
ditto "$BUILD_DIR/Atlas.app" "$APP"
xattr -cr "$APP"
xattr -d com.apple.FinderInfo "$APP" 2>/dev/null || true
codesign --force --deep --sign - "$APP" >/dev/null
codesign --verify --deep --strict "$APP"
ln -s "$APP" "$DESKTOP_APP"
if [[ ! -L "$DESKTOP_APP" ]]; then
    echo "Could not create the Desktop app link at $DESKTOP_APP." >&2
    exit 2
fi
echo "Installed $APP and linked it from $DESKTOP_APP"
