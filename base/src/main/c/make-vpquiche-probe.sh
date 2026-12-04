#!/bin/bash

set -euo pipefail

ROOT=$(cd "$(dirname "${BASH_SOURCE[0]}")/../../../.." && pwd)
if [[ -n "${QUICHE_TARGET:-}" ]]; then
    TARGET=$QUICHE_TARGET
else
    TARGET=$(rustc +1.88.0 -vV | awk '/^host:/ { print $2 }')
fi
PROBE_DIR="$ROOT/build/quiche/$TARGET/probe"
INCLUDE_DIR="$ROOT/submodules/quiche/quiche/include"
mkdir -p "$PROBE_DIR"
CERT="$PROBE_DIR/cert.pem"
KEY="$PROBE_DIR/key.pem"
os=$(uname)
if [[ "$os" == *MINGW* || "$os" == *MSYS* || "$os" == *Windows* ]]; then
    CERT=$(cygpath -m "$CERT")
    KEY=$(cygpath -m "$KEY")
fi
if command -v openssl >/dev/null 2>&1; then
    if [[ ! -s "$CERT" || ! -s "$KEY" ]]; then
        openssl req -x509 -newkey rsa:2048 -sha256 -nodes -days 1 \
            -subj /CN=localhost -addext subjectAltName=DNS:localhost \
            -keyout "$KEY" -out "$CERT"
    fi
elif [[ -n "${QUICHE_PROBE_CERT:-}" && -n "${QUICHE_PROBE_KEY:-}" ]]; then
    CERT=$QUICHE_PROBE_CERT
    KEY=$QUICHE_PROBE_KEY
else
    echo "openssl or QUICHE_PROBE_CERT/QUICHE_PROBE_KEY is required for the handshake probe" >&2
    exit 1
fi

if [[ "$os" == *MINGW* || "$os" == *MSYS* || "$os" == *Windows* ]]; then
    export MSYS2_ARG_CONV_EXCL='*'
    PROBE_WIN=$(cygpath -w "$PROBE_DIR")
    ROOT_WIN=$(cygpath -w "$ROOT")
    INCLUDE_WIN=$(cygpath -w "$INCLUDE_DIR")
    cl.exe /nologo /std:c11 /O2 /DWIN32 /D_CRT_SECURE_NO_WARNINGS /MD /W4 /wd4100 /WX \
        /I"$INCLUDE_WIN" \
        /I"$ROOT_WIN\\base\\src\\main\\c\\quiche" \
        "$ROOT_WIN\\test\\src\\test\\c\\quiche\\vpquiche-probe.c" \
        vpquiche.lib /Fe:"$PROBE_WIN\\vpquiche-probe.exe" \
        /Fo"$PROBE_WIN\\" /Fd"$PROBE_WIN\\vpquiche-probe.pdb" \
        /link /LIBPATH:"$PROBE_WIN\\..\\shim"
    PATH="$PWD:$PATH" "$PROBE_DIR/vpquiche-probe.exe" "$(cygpath -m "$CERT")" "$(cygpath -m "$KEY")"
else
    ${CC:-cc} -std=gnu11 -Werror \
        -I "$INCLUDE_DIR" -I "$ROOT/base/src/main/c/quiche" \
        "$ROOT/test/src/test/c/quiche/vpquiche-probe.c" \
        -L . -lvpquiche -Wl,-rpath,"$ROOT/base/src/main/c" \
        -o "$PROBE_DIR/vpquiche-probe"
    "$PROBE_DIR/vpquiche-probe" "$CERT" "$KEY"
fi
