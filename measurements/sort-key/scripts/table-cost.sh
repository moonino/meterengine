#!/usr/bin/env bash
# 이미 있는 표들에 같은 다섯 조회를 보내 시간, 읽은 행, 표 크기를 낸다. 표를 다시 만든 뒤 옛 표와 새 표를 견줄 때 쓴다.
# 사용법: table-cost.sh <표> [<표>...]   표는 ClickHouse의 기본 데이터베이스에 있는 이름이다. 읽기만 한다.
set -euo pipefail

if [ "$#" -lt 1 ]; then
  echo "사용법: $0 <표> [<표>...]" >&2
  exit 1
fi
REPOSITORY="$(cd "$(dirname "$0")/../../.." && pwd)"

source "$REPOSITORY/deploy/kubernetes/scripts/env.sh"
source "$REPOSITORY/measurements/dual-write/scripts/stores.sh"
source "$(dirname "$0")/queries.sh"

choose_measured_scope
# 찾을 고객과 번호는 첫 표에서 한 번만 뽑아 모든 표에 같은 것을 묻는다.
choose_customer_and_keys_from "$CLICKHOUSE_DATABASE.$1"

for table in "$@"; do
  report_table "$CLICKHOUSE_DATABASE.$table"
done
