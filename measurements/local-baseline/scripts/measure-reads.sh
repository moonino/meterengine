#!/usr/bin/env bash
# 조회 API의 응답 시간을 한 번에 하나씩 보내 잰다.
set -euo pipefail

if [ "$#" -ne 1 ]; then
  echo "사용법: $0 <실행 이름>" >&2
  exit 1
fi
RUN_ID="$1"
HERE="$(cd "$(dirname "$0")/.." && pwd)"

source "${TARGET:-$HERE/scripts/target.sh}"

mkdir -p "$HERE/k6/results"
cd "$HERE/k6"
RUN_ID="$RUN_ID" REPEATS="${REPEATS:-20}" TIMEOUT_SECONDS="${TIMEOUT_SECONDS:-300}" \
  READS="${READS:-usage,draft_invoices}" k6 run --quiet read-latency.js
