# 복사본의 이름과 복사본을 보는 함수. 이 폴더의 복사본 스크립트가 source로 읽는다. stores.sh를 먼저 읽어야 한다.
COPY_POSTGRES_DATABASE=meterengine_backfill_copy
COPY_CLICKHOUSE_DATABASE=backfill_copy

copy_postgres() {
  POSTGRES_DATABASE="$COPY_POSTGRES_DATABASE" postgres "$1"
}

copy_clickhouse() {
  CLICKHOUSE_DATABASE="$COPY_CLICKHOUSE_DATABASE" clickhouse "$1"
}

copy_exists() {
  [ "$(postgres "SELECT count(*) FROM pg_database WHERE datname = '$COPY_POSTGRES_DATABASE'")" = 1 ]
}

# 옮기는 Job에 주는 PostgreSQL 주소다. 차트의 database.url에서 데이터베이스 이름만 다르다.
COPY_POSTGRES_URL="jdbc:postgresql://postgres:5432/$COPY_POSTGRES_DATABASE"
