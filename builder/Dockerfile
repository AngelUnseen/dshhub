# DSHHub plugin builder.
#
# Turns an author's source tree into the tarball that gets scanned and published.
# This is the only service in the product that runs author-supplied code, so the
# image is deliberately boring: no compilers we do not need, no git, no `npx` at
# runtime, non-root user, and a pinned toolchain so the same source produces the
# same bytes twice.
#
# Supply chain: Node comes from the official image tag, bun is installed from the
# GitHub release archive verified against the sha256 published for that tag.
FROM node:22-bookworm-slim

ARG TARGETARCH=amd64
# Exact pin, no range and no `latest`.
ARG BUN_VERSION=1.3.13
# Checksums from https://api.github.com/repos/oven-sh/bun/releases/tags/bun-v1.3.13
ARG BUN_SHA256_X64=79c0771fa8b92c33aae41e15a0e0d307ea99d0e2f00317c71c6c53237a78e25a
ARG BUN_SHA256_ARM64=70bae41b3908b0a120e1e58c5c8af30e74afae3b8d11b0d3fdd8e787ddfb4b22
ARG BUN_SHA256=

RUN set -eux; \
    apt-get update; \
    apt-get install -y --no-install-recommends ca-certificates curl unzip tar gzip; \
    case "${TARGETARCH}" in \
      amd64) bun_arch=x64; bun_sha256="${BUN_SHA256:-${BUN_SHA256_X64}}" ;; \
      arm64) bun_arch=aarch64; bun_sha256="${BUN_SHA256:-${BUN_SHA256_ARM64}}" ;; \
      *) echo "unsupported TARGETARCH=${TARGETARCH}" >&2; exit 1 ;; \
    esac; \
    test -n "${bun_sha256}"; \
    archive="bun-linux-${bun_arch}.zip"; \
    curl -fsSLO "https://github.com/oven-sh/bun/releases/download/bun-v${BUN_VERSION}/${archive}"; \
    echo "${bun_sha256}  ${archive}" | sha256sum -c -; \
    unzip -q "${archive}" -d /opt/bun; \
    rm "${archive}"; \
    install -m 0755 /opt/bun/bun-linux-${bun_arch}/bun /usr/local/bin/bun; \
    rm -rf /opt/bun; \
    apt-get purge -y --auto-remove curl unzip; \
    rm -rf /var/lib/apt/lists/*; \
    node --version; \
    npm --version; \
    bun --version

# uid 1000 matches the compose `user:` pin. The base image already owns
# uid/gid 1000 (`node`), so reuse it instead of creating a second account with
# the same id. /work is a tmpfs mounted at run time; the directory only needs to
# exist to be mounted over.
RUN install -d -o node -g node -m 0755 /work /app

ENV DSHHUB_BUILDER_WORK_DIR=/work \
    DSHHUB_BUILDER_BUILD_TIMEOUT_SECONDS=240 \
    DSHHUB_BUILDER_MAX_INPUT_BYTES=524288000 \
    DSHHUB_BUILDER_MAX_OUTPUT_BYTES=209715200 \
    DSHHUB_BUILDER_MAX_CONCURRENT=1 \
    NPM_CONFIG_UPDATE_NOTIFIER=false \
    PORT=8090

WORKDIR /app
COPY --chown=node:node server.mjs /app/server.mjs

USER 1000:1000

EXPOSE 8090

HEALTHCHECK --interval=10s --timeout=3s \
  CMD ["node", "-e", "fetch('http://127.0.0.1:8090/health').then(r=>process.exit(r.ok?0:1)).catch(()=>process.exit(1))"]

CMD ["node", "/app/server.mjs"]
