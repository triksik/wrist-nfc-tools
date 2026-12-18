#!/bin/sh
# Fetch the pieces the AsteroidOS SDK does not ship, so the app can be
# cross-built outside a full Yocto tree:
#   - ECM (KDE extra-cmake-modules), built with the SDK's cmake
#   - libasteroidapp6 headers/cmake/lib, extracted from the official
#     nightly IPK feed (same binaries that run on the watch)
#
# Usage: fetch-asteroid-deps.sh <sdk-dir> <deps-dir>
set -eu

SDK="$1"
DEPS="$2"
FEED="https://release.asteroidos.org/nightlies/ipk/armv7vehf-neon"
SDKCMAKE="$SDK/sysroots/x86_64-oesdk-linux/usr/bin/cmake"

mkdir -p "$DEPS" /tmp/asteroid-deps-work
cd /tmp/asteroid-deps-work

if [ ! -f "$DEPS/share/ECM/cmake/ECMConfig.cmake" ]; then
    rm -rf extra-cmake-modules ecm-build
    git clone --depth 1 https://github.com/KDE/extra-cmake-modules.git
    "$SDKCMAKE" -S extra-cmake-modules -B ecm-build \
        -DCMAKE_INSTALL_PREFIX="$DEPS" \
        -DBUILD_TESTING=OFF -DBUILD_HTML_DOCS=OFF \
        -DBUILD_MAN_DOCS=OFF -DBUILD_QTHELP_DOCS=OFF
    "$SDKCMAKE" --install ecm-build
fi

if [ ! -f "$DEPS/lib/cmake/asteroidapp6/AsteroidApp6Config.cmake" ]; then
    # Resolve current filenames from the feed (versions move).
    curl -fsSL "$FEED/" -o feed.html
    for pkg in libasteroidapp6-dev libasteroidapp6-2; do
        file=$(grep -oE "href=\"${pkg}_[^\"]*\.ipk\"" feed.html | head -1 | sed 's/href="//; s/"$//')
        echo "Downloading $file"
        curl -fsSLO "$FEED/$file"
        ar p "$file" data.tar.zst | tar --zstd -x
    done
    cp -r usr/* "$DEPS/"
    chmod +x "$DEPS/bin/asteroid-generate-desktop"
fi

echo "AsteroidOS deps ready in $DEPS"
