#!/bin/bash

set -euo pipefail

ROOT=$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)
if [[ "$(uname)" == *MINGW* || "$(uname)" == *MSYS* || "$(uname)" == *Windows* ]]; then
    ROOT=$(cd "$ROOT" && pwd -W)
    export MSYS2_ARG_CONV_EXCL='*'
fi
EXPECTED_COMMIT=7ccccc7b7f4bd4ec6bc70219fdbe491024f5cb0b
RUST_VERSION=$(tr -d '[:space:]' < "$ROOT/misc/quiche/rust-version")
ACTUAL_COMMIT=$(git -C "$ROOT/submodules/quiche" rev-parse HEAD)
if [[ "$ACTUAL_COMMIT" != "$EXPECTED_COMMIT" ]]; then
    echo "quiche commit mismatch: expected $EXPECTED_COMMIT, got $ACTUAL_COMMIT" >&2
    exit 1
fi

if [[ "$(uname)" == *MINGW* || "$(uname)" == *MSYS* || "$(uname)" == *Windows* ]]; then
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
WORKSPACE="$STAGE/workspace"
rm -rf "$WORKSPACE"
mkdir -p "$WORKSPACE" "$STAGE/target"
cp -RL "$ROOT/submodules/quiche/." "$WORKSPACE/"
rm -rf "$WORKSPACE/.git" "$WORKSPACE/target"
cp "$ROOT/misc/quiche/Cargo.lock" "$WORKSPACE/Cargo.lock"
patch -d "$WORKSPACE" -p1 --no-backup-if-mismatch -i "$ROOT/misc/quiche/ip-literal-verification.patch"
patch -d "$WORKSPACE" -p1 --no-backup-if-mismatch -i "$ROOT/misc/quiche/h3-event-reset-error.patch"

cd "$WORKSPACE"
CARGO_TARGET_DIR=../target cargo +"$RUST_VERSION" build --locked --release -p quiche --features ffi --target "$TARGET"
bash "$ROOT/misc/quiche/collect-licenses.sh" "$WORKSPACE" "$STAGE/licenses"

echo "quiche static library: $STAGE/target/$TARGET/release"
