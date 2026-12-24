#!/usr/bin/env bash
# 전환 단계 1(그림자 조회 끔)과 2(켬)를 번갈아 두며 조회 시간을 재고, 그동안 견준 결과의 건수를 낸다.
set -euo pipefail

if [ "$#" -ne 1 ]; then
  echo "사용법: $0 <번갈아 잴 횟수>" >&2
  exit 1
fi
ROUNDS="$1"
REPOSITORY="$(cd "$(dirname "$0")/../../.." && pwd)"
DUAL_WRITE=1
SHADOW_READ=2
export REPEATS="${REPEATS:-10}"
export READS="${READS:-usage,draft_invoices}"
export TARGET="$REPOSITORY/measurements/cluster-baseline/target.sh"

source "$REPOSITORY/deploy/kubernetes/scripts/env.sh"
source "$REPOSITORY/measurements/dual-write/scripts/stores.sh"
source "$REPOSITORY/measurements/shadow-read/scripts/shadow-reads.sh"

stage_at_start=$(postgres 'SELECT stage FROM event_store_transition')
# 도중에 멈춰도 단계를 시작할 때의 값으로 돌려 둔다.
trap 'change_stage "$stage_at_start" > /dev/null' EXIT

measure_at() {
  local stage="$1" round="$2" before after
  change_stage "$stage" > /dev/null
  wait_until_every_pod_reads "$stage"
  before=$(shadow_read_counts)
  echo "== ${round}번째, 단계 ${stage}"
  "$REPOSITORY/measurements/local-baseline/scripts/measure-reads.sh" "shadow-read-cost-$stage-$round-$(date +%H%M%S)" | tail -n "$(echo "$READS" | tr ',' '\n' | wc -l)"
  wait_until_compared
  after=$(shadow_read_counts)
  echo "견준 결과: $(shadow_reads_between "$before" "$after")"
}

echo "이벤트 $(postgres 'SELECT count(*) FROM event')건, 조회마다 ${REPEATS}번"
for round in $(seq "$ROUNDS"); do
  measure_at "$DUAL_WRITE" "$round"
  measure_at "$SHADOW_READ" "$round"
done
