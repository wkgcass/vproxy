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

${CC:-cc} -std=gnu11 -Werror \
    -I "$INCLUDE_DIR" -I "$ROOT/base/src/main/c/quiche" \
    "$ROOT/test/src/test/c/quiche/vpquiche-probe.c" \
    -L . -lvpquiche -Wl,-rpath,"$ROOT/base/src/main/c" \
    -o "$PROBE_DIR/vpquiche-probe"
"$PROBE_DIR/vpquiche-probe" "$CERT" "$KEY"
