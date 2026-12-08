#!/bin/bash

set -euo pipefail

ROOT=$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)

RUST_VERSION=1.88.0
if [[ -n "${QUICHE_TARGET:-}" ]]; then
    TARGET=$QUICHE_TARGET
else
    TARGET=$(rustc +"$RUST_VERSION" -vV | awk '/^host:/ { print $2 }')
fi

STAGE="$ROOT/build/quiche/$TARGET"
cd "$ROOT/submodules/quiche"
export CARGO_TARGET_DIR="$STAGE/target"
if [[ "${1:-}" == --interop ]]; then
    cargo +"$RUST_VERSION" build --locked --release --target "$TARGET" -p quiche_apps \
        --no-default-features --bin quiche-client --bin quiche-server --bin vproxy-h3-interop
    echo "quiche interoperability applications: $CARGO_TARGET_DIR/$TARGET/release"
else
    cargo +"$RUST_VERSION" build --locked --release --target "$TARGET" -p quiche --features ffi
    echo "quiche static library: $CARGO_TARGET_DIR/$TARGET/release"
fi
