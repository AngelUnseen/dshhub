# DSHHub scanner container.
#
# Serves two scan families that share the process, the hard-timeout framework and
# the redaction helpers, but never a semaphore, a report schema or a verdict
# vocabulary (PRD §7.5):
#   * skill scans   -> cisco-ai-skill-scanner, POST /scan and /scan-upload
#   * plugin scans  -> dsh-trust-check (Node 22 CLI), POST /scan-plugin-upload
#
# Supply chain (design §9.2): the Node runtime and the trust-check CLI are both
# pinned to exact versions and the Node tarball is verified against the official
# sha256 before extraction. `npx` is never used at runtime.
FROM python:3.11-slim-bookworm

# Node 22 LTS "Jod". 22.23.5 satisfies dsh-trust-check@0.2.1's
# `engines.node: ^22.19.0 || >=24.0.0`.
ARG NODE_VERSION=22.23.5
# Exact pin, no range and no `latest`.
ARG DSH_TRUST_CHECK_VERSION=0.2.1
# Official sha256 sums taken from https://nodejs.org/dist/v22.23.5/SHASUMS256.txt
ARG NODE_SHA256_X64=cdeb8670a0c81f51b4dc4ac61919f9b1ad917b304bf8221eb939570663d240f8
ARG NODE_SHA256_ARM64=2babb9eb5264860d540849f4b064a6fbdebcdc323657d9d382ce23d313fd5e09
# Optional override for the checksum of the target architecture.
ARG NODE_SHA256=
ARG TARGETARCH=amd64

WORKDIR /app

RUN set -eux; \
    apt-get update; \
    apt-get install -y --no-install-recommends curl xz-utils ca-certificates; \
    case "${TARGETARCH}" in \
      amd64) node_arch=x64; node_sha256="${NODE_SHA256:-${NODE_SHA256_X64}}" ;; \
      arm64) node_arch=arm64; node_sha256="${NODE_SHA256:-${NODE_SHA256_ARM64}}" ;; \
      *) echo "unsupported TARGETARCH=${TARGETARCH}" >&2; exit 1 ;; \
    esac; \
    test -n "${node_sha256}"; \
    tarball="node-v${NODE_VERSION}-linux-${node_arch}.tar.xz"; \
    curl -fsSLO "https://nodejs.org/dist/v${NODE_VERSION}/${tarball}"; \
    echo "${node_sha256}  ${tarball}" | sha256sum -c -; \
    tar -xJf "${tarball}" -C /usr/local --strip-components=1 --no-same-owner; \
    rm "${tarball}"; \
    npm install -g --ignore-scripts --no-audit --no-fund \
        "dsh-trust-check@${DSH_TRUST_CHECK_VERSION}"; \
    npm cache clean --force; \
    rm -rf /root/.npm; \
    apt-get purge -y --auto-remove curl xz-utils; \
    rm -rf /var/lib/apt/lists/*; \
    node --version; \
    command -v dsh-trust-check

# Skill scanner stays the only Python dependency; Node exists solely for the
# plugin trust-check CLI and no build toolchain or git is installed.
RUN pip install --no-cache-dir --only-binary=:all: \
        "cisco-ai-skill-scanner==2.1.0" && \
    groupadd --system app && \
    useradd --system --gid app --home-dir /nonexistent --no-create-home app && \
    install -d -o app -g app -m 0700 /tmp/dshhub-scans /tmp/dshhub-plugin-scans

ENV DSHHUB_SCANNER_PLUGIN_SCAN_DIR=/tmp/dshhub-plugin-scans \
    DSHHUB_SCANNER_PLUGIN_TOOL=/usr/local/bin/dsh-trust-check \
    DSHHUB_SCANNER_MAX_CONCURRENT_PLUGIN_SCANS=1 \
    DSHHUB_SCANNER_PLUGIN_QUEUE_TIMEOUT_SECONDS=30 \
    DSHHUB_SCANNER_PLUGIN_SCAN_BUDGET_SECONDS=120 \
    DSHHUB_SCANNER_PLUGIN_HARD_TIMEOUT_SECONDS=130

COPY dshhub_scanner_app.py /app/dshhub_scanner_app.py
COPY dshhub_plugin_scan.py /app/dshhub_plugin_scan.py

USER app

EXPOSE 8000

HEALTHCHECK --interval=10s --timeout=3s \
  CMD ["python", "-c", "import urllib.request; urllib.request.urlopen('http://127.0.0.1:8000/health', timeout=2).read()"]

CMD ["uvicorn", "dshhub_scanner_app:app", "--host", "0.0.0.0", "--port", "8000"]
