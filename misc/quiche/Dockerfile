ARG BASE_IMAGE=vproxyio/test:latest
FROM ${BASE_IMAGE}

USER root
ARG RUST_VERSION=1.88.0
RUN apt-get update \
    && DEBIAN_FRONTEND=noninteractive apt-get install -y --no-install-recommends --no-upgrade \
        build-essential ca-certificates clang cmake curl git libclang-dev libpcap-dev llvm patch \
    && rm -rf /var/lib/apt/lists/*
RUN curl --proto '=https' --tlsv1.2 -sSf https://sh.rustup.rs \
        | sh -s -- -y --profile minimal --default-toolchain none \
    && /root/.cargo/bin/rustup toolchain install "$RUST_VERSION" --profile minimal
ENV PATH=/root/.cargo/bin:$PATH
