#!/bin/bash

set -e

echo "You might want to run:"
echo "    git config --global core.autocrlf false"
echo "---"

echo "installing necessary softwares"
sudo apt update
sudo apt install -y git build-essential zip libelf-dev libbpf-dev libpcap-dev cmake clang llvm libclang-dev patch curl ca-certificates
if ! command -v rustup >/dev/null 2>&1; then
    curl --proto '=https' --tlsv1.2 -sSf https://sh.rustup.rs \
        | sh -s -- -y --profile minimal --default-toolchain none
fi
export PATH="$HOME/.cargo/bin:$PATH"
rustup toolchain install "$(tr -d '[:space:]' < misc/quiche/rust-version)" --profile minimal
echo "---"

echo "'make init' to initiate this project"
make init

echo "'make clean' to ensure the build system works as expected"
make clean
echo "---"

echo "'make fubuki' to download fubuki required libraries"
make fubuki
echo "---"

echo "'make jar-with-lib' to build the project"
make jar-with-lib
