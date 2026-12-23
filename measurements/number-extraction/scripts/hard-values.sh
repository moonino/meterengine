#!/usr/bin/env bash
# 까다로운 속성(hard-values.txt)마다 PostgreSQL이 읽는 숫자와 ClickHouse의 두 함수가 읽는 숫자를 나란히 낸다. 표를 만들지 않는다.
set -euo pipefail

REPOSITORY="$(cd "$(dirname "$0")/../../.." && pwd)"
HARD_VALUES="$REPOSITORY/measurements/number-extraction/hard-values.txt"
PROPERTY=value
DECIMAL_SCALE=30
NOT_A_NUMBER="(숫자 아님)"
NOT_READ="(읽지 못함)"

source "$REPOSITORY/deploy/kubernetes/scripts/env.sh"
source "$REPOSITORY/measurements/dual-write/scripts/stores.sh"

postgres_reads() {
  postgres "SELECT CASE WHEN jsonb_typeof(properties -> '$PROPERTY') = 'number' THEN (properties -> '$PROPERTY')::text::numeric::text ELSE '$NOT_A_NUMBER' END
            FROM (SELECT '$1'::jsonb AS properties) given"
}

# ClickHouse의 문자열은 역슬래시를 이스케이프로 읽는다. 받은 글자 그대로 넘기려고 두 번 쓴다.
clickhouse_reads() {
  local literal="${1//\\/\\\\}"
  clickhouse "SELECT if(JSONType(properties, '$PROPERTY') IN ('Int64', 'UInt64', 'Double'),
                        ifNull(toString(toDecimal256OrNull(JSONExtractRaw(properties, '$PROPERTY'), $DECIMAL_SCALE)), '$NOT_READ'), '$NOT_A_NUMBER'),
                     ifNull(toString(toDecimal256OrNull(trimBoth(simpleJSONExtractRaw(properties, '$PROPERTY')), $DECIMAL_SCALE)), '$NOT_READ')
              FROM (SELECT '$literal' AS properties)" | tr '\t' '|'
}

echo "속성|PostgreSQL|JSON 함수|글자 그대로"
while IFS= read -r properties; do
  echo "$properties|$(postgres_reads "$properties")|$(clickhouse_reads "$properties")"
done < "$HARD_VALUES"
