#!/bin/bash

set -euo pipefail

ROOT=$(cd "$(dirname "${BASH_SOURCE[0]}")/../../../.." && pwd)
RUST_VERSION=$(tr -d '[:space:]' < "$ROOT/misc/quiche/rust-version")
if [[ -n "${QUICHE_TARGET:-}" ]]; then
    TARGET=$QUICHE_TARGET
else
    TARGET=$(rustc +"$RUST_VERSION" -vV | awk '/^host:/ { print $2 }')
fi
LIB_DIR="$ROOT/build/quiche/$TARGET/target/$TARGET/release"
INCLUDE_DIR="$ROOT/build/quiche/$TARGET/workspace/quiche/include"
GENERATED_DIR=../c-generated
if [[ "${VPROXY_BUILD_GRAAL_NATIVE_IMAGE:-false}" == "true" ]]; then
    GENERATED_DIR=../c-generated-graal
fi

os=$(uname)
if [[ "$os" == *MINGW* || "$os" == *MSYS* || "$os" == *Windows* ]]; then
    export MSYS2_ARG_CONV_EXCL='*'
    ROOT_WIN=$(cygpath -w "$ROOT")
    LIB_WIN=$(cygpath -w "$LIB_DIR")
    SHIM_DIR="$ROOT/build/quiche/$TARGET/shim"
    mkdir -p "$SHIM_DIR"
    SHIM_WIN=$(cygpath -w "$SHIM_DIR")
    GENERATED_WIN=$(cygpath -w "$GENERATED_DIR")
    cl.exe /nologo /std:c11 /O2 /DWIN32 /D_CRT_SECURE_NO_WARNINGS /LD /MD /W4 /wd4100 /WX \
        /I"$ROOT_WIN\\build\\quiche\\$TARGET\\workspace\\quiche\\include" \
        /I"$ROOT_WIN\\base\\src\\main\\c\\quiche" \
        /I"$GENERATED_WIN" \
        /Fo"$SHIM_WIN\\" /Fd"$SHIM_WIN\\vpquiche.pdb" \
        quiche/vpquiche.c quiche/vpquiche_pni.c "$LIB_WIN\\quiche.lib" \
        /Fe:vpquiche.dll \
        /link /IMPLIB:"$SHIM_WIN\\vpquiche.lib" \
        ws2_32.lib userenv.lib ntdll.lib bcrypt.lib advapi32.lib crypt32.lib
elif [[ "$os" == "Darwin" ]]; then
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
