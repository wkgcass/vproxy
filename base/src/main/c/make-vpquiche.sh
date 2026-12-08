#!/bin/bash

set -euo pipefail

ROOT=$(cd "$(dirname "${BASH_SOURCE[0]}")/../../../.." && pwd)
if [[ -n "${QUICHE_TARGET:-}" ]]; then
    TARGET=$QUICHE_TARGET
else
    TARGET=$(rustc +1.88.0 -vV | awk '/^host:/ { print $2 }')
fi
LIB_DIR="$ROOT/build/quiche/$TARGET/target/$TARGET/release"
INCLUDE_DIR="$ROOT/submodules/quiche/quiche/include"
GENERATED_DIR=../c-generated
if [[ "${VPROXY_BUILD_GRAAL_NATIVE_IMAGE:-false}" == "true" ]]; then
    GENERATED_DIR=../c-generated-graal
fi

os=$(uname)
if [[ "$os" == "Darwin" ]]; then
    rm -f libvpquiche.dylib
    ${CC:-cc} -std=gnu11 -O2 -fPIC -Werror \
        -I "$INCLUDE_DIR" -I quiche -I "$GENERATED_DIR" \
        -dynamiclib -install_name @rpath/libvpquiche.dylib \
        quiche/vpquiche.c quiche/vpquiche_pni.c "$LIB_DIR/libquiche.a" \
        -lc++ -o libvpquiche.dylib
else
    rm -f libvpquiche.so
    ${CC:-cc} -std=gnu11 -O2 -fPIC -Werror \
        -I "$INCLUDE_DIR" -I quiche -I "$GENERATED_DIR" \
        -shared -Wl,--exclude-libs,ALL \
        quiche/vpquiche.c quiche/vpquiche_pni.c "$LIB_DIR/libquiche.a" \
        -lpthread -ldl -lm -lstdc++ -o libvpquiche.so
fi
