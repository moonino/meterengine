#!/usr/bin/env bash
# prepare-copy.sh가 만든 두 복사본을 지운다. 본 저장소는 건드리지 않는다.
set -euo pipefail

REPOSITORY="$(cd "$(dirname "$0")/../../.." && pwd)"
source "$REPOSITORY/deploy/kubernetes/scripts/env.sh"
source "$REPOSITORY/measurements/dual-write/scripts/stores.sh"
source "$(dirname "$0")/copy.sh"

postgres "DROP DATABASE IF EXISTS $COPY_POSTGRES_DATABASE" >/dev/null
clickhouse "DROP DATABASE IF EXISTS $COPY_CLICKHOUSE_DATABASE SYNC"
echo "남은 PostgreSQL 데이터베이스: $(postgres "SELECT string_agg(datname, ' ') FROM pg_database WHERE NOT datistemplate")"
echo "남은 ClickHouse 데이터베이스: $(clickhouse 'SHOW DATABASES' | tr '\n' ' ')"
