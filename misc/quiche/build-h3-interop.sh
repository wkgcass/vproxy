#!/bin/bash

set -euo pipefail

ROOT=$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)
if [[ "$(uname)" == *MINGW* || "$(uname)" == *MSYS* || "$(uname)" == *Windows* ]]; then
    ROOT=$(cd "$ROOT" && pwd -W)
    export MSYS2_ARG_CONV_EXCL='*'
    if [[ -n "${VCToolsInstallDir:-}" && -z "${CARGO_TARGET_X86_64_PC_WINDOWS_MSVC_LINKER:-}" ]]; then
        CARGO_TARGET_X86_64_PC_WINDOWS_MSVC_LINKER="$(cygpath -w "$VCToolsInstallDir")\\bin\\HostX64\\x64\\link.exe"
        export CARGO_TARGET_X86_64_PC_WINDOWS_MSVC_LINKER
    fi
fi
RUST_VERSION=$(tr -d '[:space:]' < "$ROOT/misc/quiche/rust-version")
if [[ -n "${QUICHE_TARGET:-}" ]]; then
    TARGET=$QUICHE_TARGET
else
    TARGET=$(rustc +"$RUST_VERSION" -vV | awk '/^host:/ { print $2 }')
fi

case "$TARGET" in
    *-pc-windows-msvc)
        export BINDGEN_EXTRA_CLANG_ARGS="${BINDGEN_EXTRA_CLANG_ARGS:+$BINDGEN_EXTRA_CLANG_ARGS }-target $TARGET"
        ;;
esac

/usr/bin/env bash "$ROOT/misc/quiche/build.sh"
STAGE="$ROOT/build/quiche/$TARGET"
WORKSPACE="$STAGE/workspace"
cp "$ROOT/misc/quiche/h3-interop-peer.rs" "$WORKSPACE/apps/src/bin/vproxy-h3-interop.rs"
cat >> "$WORKSPACE/apps/Cargo.toml" <<'EOF'

[[bin]]
name = "vproxy-h3-interop"
path = "src/bin/vproxy-h3-interop.rs"
EOF

cd "$WORKSPACE"
CARGO_TARGET_DIR=../target cargo +"$RUST_VERSION" build --locked --release -p quiche_apps \
    --no-default-features --bin quiche-client --bin quiche-server --bin vproxy-h3-interop --target "$TARGET"

echo "quiche interoperability applications: $STAGE/target/$TARGET/release"
