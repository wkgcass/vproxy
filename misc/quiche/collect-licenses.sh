#!/bin/bash

set -euo pipefail

ROOT=$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)
WORKSPACE=$1
OUTPUT=$2

package_version() {
    awk -v package="$1" '
        $0 == "name = \"" package "\"" { found = 1; next }
        found && $1 == "version" { gsub(/"/, "", $3); print $3; exit }
    ' "$ROOT/misc/quiche/Cargo.lock"
}

BORING_VERSION=$(package_version boring)
BORING_SYS_VERSION=$(package_version boring-sys)
if [[ -z "$BORING_VERSION" || -z "$BORING_SYS_VERSION" ]]; then
    echo "cannot determine the locked boring crate versions" >&2
    exit 1
fi

mkdir -p "$OUTPUT"
cp "$WORKSPACE/COPYING" "$OUTPUT/quiche-COPYING"
found=false
for source in "${CARGO_HOME:-$HOME/.cargo}"/registry/src/*; do
    boring="$source/boring-$BORING_VERSION/LICENSE"
    boring_sys="$source/boring-sys-$BORING_SYS_VERSION"
    if [[ -f "$boring" && -f "$boring_sys/LICENSE-MIT" && -f "$boring_sys/deps/boringssl/LICENSE" ]]; then
        cp "$boring" "$OUTPUT/boring-LICENSE"
        cp "$boring_sys/LICENSE-MIT" "$OUTPUT/boring-sys-LICENSE-MIT"
        cp "$boring_sys/deps/boringssl/LICENSE" "$OUTPUT/boringssl-LICENSE"
        found=true
        break
    fi
done
if [[ "$found" != true ]]; then
    echo "cannot collect licenses for boring $BORING_VERSION and boring-sys $BORING_SYS_VERSION" >&2
    exit 1
fi

echo "quiche and TLS licenses: $OUTPUT"
