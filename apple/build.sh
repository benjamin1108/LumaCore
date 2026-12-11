#!/bin/bash
set -euo pipefail

# Builds unsigned device bundles and locally runnable simulator bundles. Xcode signs
# for a personal team when Run is used on a paired physical device.
platform="${1:-both}"
destination="${2:-both}"
case "$platform" in both|ipad|tv) ;; *) echo "Usage: bash apple/build.sh [both|ipad|tv] [both|device|simulator]" >&2; exit 2 ;; esac
case "$destination" in both|device|simulator) ;; *) echo "Unknown destination: $destination" >&2; exit 2 ;; esac
root="$(cd "$(dirname "$0")" && pwd)"
out="${LUMA_BUILD_DIR:-$root/../build/apple}"
mkdir -p "$out"
xcodebuild -version
xcodebuild -project "$root/LumaCore.xcodeproj" -list
manifest="$out/SHA256SUMS-$platform-$destination.txt"
temp="$(mktemp -d "$out/build.XXXXXX")"
trap 'rm -f "$temp/new-sums"' EXIT
touch "$temp/new-sums"
for scheme in LumaPad LumaTV; do
    if [[ "$scheme" == LumaPad ]]; then
        [[ "$platform" != tv ]] || continue
        device=iphoneos; simulator=iphonesimulator; family=iOS
    else
        [[ "$platform" != ipad ]] || continue
        device=appletvos; simulator=appletvsimulator; family=tvOS
    fi
    for kind in device simulator; do
        [[ "$destination" == both || "$destination" == "$kind" ]] || continue
        sdk="$device"
        target="generic/platform=$family"
        signing=(CODE_SIGNING_ALLOWED=NO CODE_SIGNING_REQUIRED=NO)
        if [[ "$kind" == simulator ]]; then
            sdk="$simulator"
            target="generic/platform=$family Simulator"
            signing=(CODE_SIGN_IDENTITY=-)
        fi
        xcrun --sdk "$sdk" --show-sdk-version
        derived="$out/DerivedData/$scheme-$sdk"
        xcodebuild -project "$root/LumaCore.xcodeproj" -scheme "$scheme" -configuration Release \
            -sdk "$sdk" -destination "$target" -derivedDataPath "$derived" \
            "${signing[@]}" build
        product="$derived/Build/Products/Release-$sdk/$scheme.app"
        test -x "$product/$scheme"
        test -f "$product/Assets.car"
        actual="$(/usr/libexec/PlistBuddy -c 'Print :DTPlatformName' "$product/Info.plist")"
        [[ "$actual" == "$sdk" ]] || { echo "Unexpected SDK: $actual" >&2; exit 1; }
        filename="$scheme-$sdk.app.zip"
        ditto -c -k --keepParent "$product" "$temp/$filename"
        mv -f "$temp/$filename" "$out/$filename"
        (cd "$out" && shasum -a 256 "$filename") >> "$temp/new-sums"
    done
done
mv -f "$temp/new-sums" "$manifest"
rmdir "$temp"
cat "$manifest"
