#!/usr/bin/env bash
set -euo pipefail

REPO_ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
DEST_DIR="${REPO_ROOT}/app/src/main/assets/usr/share/rime-data"
DEST_FILE="${DEST_DIR}/wanxiang-lts-zh-hans.gram"
URL="https://github.com/amzxyz/rime-wanxiang-data/releases/download/LTS/wanxiang-lts-zh-hans.gram"

mkdir -p "${DEST_DIR}"

if [[ -f "${DEST_FILE}" ]]; then
  SIZE=$(wc -c < "${DEST_FILE}")
  if [[ "${SIZE}" -gt 100000000 ]]; then
    echo "[Wanxiang] Already exists: ${DEST_FILE} (${SIZE} bytes)"
    exit 0
  fi
fi

echo "[Wanxiang] Downloading wanxiang-lts-zh-hans.gram (~366 MB) from ${URL} ..."
curl -L --fail --retry 3 -o "${DEST_FILE}" "${URL}"
echo "[Wanxiang] Saved to ${DEST_FILE}"
