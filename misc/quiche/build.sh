#!/bin/bash

set -euo pipefail

ROOT=$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)
os=$(uname)
if [[ "$os" == *MINGW* || "$os" == *MSYS* || "$os" == *Windows* ]]; then
    ROOT=$(cd "$ROOT" && pwd -W)
    export MSYS2_ARG_CONV_EXCL='*'
    if ! command -v cl.exe >/dev/null 2>&1; then
        echo "MSVC environment is required; run this script from a vcvars64.bat shell" >&2
        exit 1
    fi
    PATH="$(dirname "$(command -v cl.exe)"):$PATH"
    if [[ -n "${VCToolsInstallDir:-}" && -z "${CARGO_TARGET_X86_64_PC_WINDOWS_MSVC_LINKER:-}" ]]; then
        CARGO_TARGET_X86_64_PC_WINDOWS_MSVC_LINKER="$(cygpath -w "$VCToolsInstallDir")\\bin\\HostX64\\x64\\link.exe"
        export CARGO_TARGET_X86_64_PC_WINDOWS_MSVC_LINKER
    fi
    if [[ -n "${LOCALAPPDATA:-}" ]]; then
        PATH="$(cygpath "$LOCALAPPDATA")/bin/NASM:$PATH"
    fi
    if [[ -n "${VSINSTALLDIR:-}" ]]; then
        PATH="$(cygpath "$VSINSTALLDIR")/Common7/IDE/CommonExtensions/Microsoft/CMake/CMake/bin:$PATH"
    fi
    export PATH
fi

RUST_VERSION=1.88.0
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
