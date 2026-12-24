#!/usr/bin/env bash
# 수집과 조회를 정한 속도로 정한 시간 동안 보내고, 실패한 요청 수와 실패가 난 구간을 낸다.
set -euo pipefail

if [ "$#" -ne 2 ]; then
  echo "사용법: BASE_URL=<주소> $0 <실행 이름> <보낼 시간(초)>" >&2
  exit 1
fi
RUN_ID="$1"
DURATION_SECONDS="$2"
HERE="$(cd "$(dirname "$0")/.." && pwd)"
# local 프로파일이 넣는 데모 도입사 테스트 환경의 공개된 로컬 키다.
export API_KEY="${API_KEY:-me_test_wiCp766QYNqhyYm4Z7Xq9wYosNvQCeVC}"

mkdir -p "$HERE/k6/results"
cd "$HERE/k6"
RUN_ID="$RUN_ID" DURATION_SECONDS="$DURATION_SECONDS" \
  INGESTS_PER_SECOND="${INGESTS_PER_SECOND:-100}" READS_PER_SECOND="${READS_PER_SECOND:-5}" \
  RESEND_PERIOD="${RESEND_PERIOD:-0}" RESEND_DELAY_SECONDS="${RESEND_DELAY_SECONDS:-0}" \
  UNKNOWN_CUSTOMER_PERIOD="${UNKNOWN_CUSTOMER_PERIOD:-0}" \
  k6 run --quiet steady-load.js
