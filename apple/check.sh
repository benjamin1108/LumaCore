#!/bin/bash
set -euo pipefail
root="$(cd "$(dirname "$0")" && pwd)"
out="${LUMA_BUILD_DIR:-$root/../build/apple}"
mkdir -p "$out"
temp="$(mktemp -d "$out/check.XXXXXX")"
server=""
trap 'if [[ -n "$server" ]]; then kill "$server" 2>/dev/null || true; fi' EXIT
python3 -u "$root/Tests/fixture.py" --port 0 > "$temp/fixture.log" &
server=$!
for _ in {1..50}; do
    [[ -s "$temp/fixture.log" ]] && break
    kill -0 "$server" || exit 1
    sleep 0.1
done
port="$(sed -nE 's#.*127\.0\.0\.1:([0-9]+).*#\1#p' "$temp/fixture.log")"
[[ "$port" =~ ^[0-9]+$ ]]
xcrun --sdk macosx swiftc -swift-version 5 -parse-as-library -target "$(uname -m)-apple-macosx13.0" \
    "$root/LumaCore/Library.swift" "$root/LumaCore/Catalog.swift" "$root/LumaCore/Sources.swift" \
    "$root/LumaCore/LibraryStore.swift" "$root/Tests/StoreChecks.swift" "$root/Tests/CatalogChecks.swift" -o "$temp/CatalogChecks"
"$temp/CatalogChecks" "http://127.0.0.1:$port"
