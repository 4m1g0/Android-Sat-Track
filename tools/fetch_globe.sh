#!/usr/bin/env bash
# Downloads CesiumJS and satellite.js into app/src/main/assets/globe/lib/ (not versioned). Does nothing if they are already there.
set -euo pipefail

CESIUM=1.148.1
CESIUM_SHA512=Lvx3l9KRI6QiPf8E/lkL869a/JzfjOVNeTEtmaqPsOo2Z2jXKets8LrsASCP5D9NgiFa0MCKKOQYGSgbRzWN3g==
SATELLITE=7.2.0
SATELLITE_SHA512=O0GqxEU3SZ6ez1JPYyptPboZMZ6xK1xGEOm+OjUHgi1CuqDEVr+SRQXlbT2eApeoQ7HLh7yFiXR4S8M/+tpVaQ==

lib="$(cd "$(dirname "$0")/.." && pwd)/app/src/main/assets/globe/lib"
stamp="cesium $CESIUM satellite.js $SATELLITE, $(cksum < "$0" | cut -d' ' -f1)"
if [ -f "$lib/VERSIONS" ] && [ "$(cat "$lib/VERSIONS")" = "$stamp" ]; then
    echo "globe libraries up to date: $stamp"
    exit 0
fi

tmp="$(mktemp -d)"
trap 'rm -rf "$tmp"' EXIT

# fetch <package> <version> <sha512 of npm's dist.integrity> <directory>
fetch() {
    curl -fsSL "https://registry.npmjs.org/$1/-/$1-$2.tgz" -o "$tmp/$4.tgz"
    if [ "$(openssl dgst -sha512 -binary "$tmp/$4.tgz" | openssl base64 -A)" != "$3" ]; then
        echo "integrity check failed: $1 $2" >&2
        exit 1
    fi
    mkdir "$tmp/$4"
    tar -xzf "$tmp/$4.tgz" -C "$tmp/$4"
}

fetch cesium "$CESIUM" "$CESIUM_SHA512" cesium
fetch satellite.js "$SATELLITE" "$SATELLITE_SHA512" satellite

out="$tmp/lib"
src="$tmp/cesium/package/Build/Cesium"
mkdir -p "$out/cesium/Widgets" "$out/satellite/propagation"
cp "$src/Cesium.js" "$tmp/cesium/package/LICENSE.md" "$out/cesium/"
cp -r "$src/Workers" "$src/Assets" "$out/cesium/"
cp -r "$src/Widgets/CesiumWidget" "$out/cesium/Widgets/"
# Not used here: pin icons, lens flare and water waves.
rm -rf "$out/cesium/Assets/Textures/"{maki,LensFlare,pin.svg,waterNormals.jpg,waterNormalsSmall.jpg}

# satellite.js has no browser bundle: its ES modules are used as they are, without the WebAssembly bulk propagator (it needs a bundler).
dist="$tmp/satellite/package/dist"
cp "$dist"/*.js "$out/satellite/"
cp "$dist"/propagation/*.js "$out/satellite/propagation/"
grep -v "wasm/index" "$dist/index.js" > "$out/satellite/satellite.js"
rm "$out/satellite/index.js"
cp "$tmp/satellite/package/LICENSE.md" "$out/satellite/"

echo "$stamp" > "$out/VERSIONS"
rm -rf "$lib"
mkdir -p "$(dirname "$lib")"
mv "$out" "$lib"
echo "globe libraries installed: $stamp ($(du -sh "$lib" | cut -f1))"
