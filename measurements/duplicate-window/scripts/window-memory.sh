#!/usr/bin/env bash
# 중복 확인 창에 번호를 넣었을 때 Redis가 번호 하나에 메모리와 디스크를 얼마나 쓰는지 잰다. 키를 두는 방법 다섯을 견준다.
# 쓰는 법: window-memory.sh [넣을 번호 수]
set -euo pipefail

NUMBER_COUNT="${1:-1000000}"
REDIS_IMAGE=redis:8.12.2
CONTAINER=meterengine-duplicate-window-probe
CONTAINER_MEMORY=3g
CHUNK_SIZE=100000
WINDOW_MILLISECONDS=3600000
# 만료를 볼 때는 창을 짧게 잡아 기다리는 시간을 줄인다.
SHORT_WINDOW_MILLISECONDS=15000
EXPIRY_POLL_SECONDS=5
EXPIRY_POLLS=24
STARTUP_POLLS=50
# 클러스터의 이벤트에서 센 번호의 길이다(가운데 29자). 계약의 최대는 255자다.
MEDIAN_NUMBER_LENGTH=29
UUID_NUMBER_LENGTH=36
LONGEST_NUMBER_LENGTH=255

redis() {
  docker exec "$CONTAINER" redis-cli "$@"
}

memory_field() {
  redis INFO memory | tr -d '\r' | awk -F: -v field="$1" '$1 == field { print $2 }'
}

append_only_bytes() {
  docker exec "$CONTAINER" sh -c 'du -sb /data/appendonlydir | cut -f1'
}

# 번호는 1부터 차례로 만든다. 키의 글자는 실제와 같은 길이의 자리만 차지하면 된다.
LOAD_NUMBERS='
local first, last, variant, number_length, ttl = tonumber(ARGV[1]), tonumber(ARGV[2]), ARGV[3], tonumber(ARGV[4]), ARGV[5]
local organization = "0d4f6c1e-7a52-4b93-8e1f-2c9a5b7d3e10"
local environment = "5b8e2a94-1c3d-4f67-9a0b-6e7f8d9c0a1b"
for number = first, last do
  local digest = struct.pack(">I4I4I4I4", number, 2654435769, number % 65521, 2135587861)
  if variant == "text" then
    local transaction = string.rep("x", number_length - 12) .. string.format("%012d", number)
    redis.call("SET", "dup:" .. organization .. ":" .. environment .. ":" .. transaction, "", "NX", "PX", ttl)
  elseif variant == "digest" then
    redis.call("SET", "d:" .. digest, "", "NX", "PX", ttl)
  else
    redis.call("SADD", "dupset:1", digest)
  end
end
return last
'

load_numbers() {
  local variant="$1" number_length="$2" ttl="$3" first=1 last
  while [ "$first" -le "$NUMBER_COUNT" ]; do
    last=$((first + CHUNK_SIZE - 1))
    [ "$last" -gt "$NUMBER_COUNT" ] && last="$NUMBER_COUNT"
    redis EVAL "$LOAD_NUMBERS" 0 "$first" "$last" "$variant" "$number_length" "$ttl" > /dev/null
    first=$((last + 1))
  done
}

empty_store() {
  redis FLUSHALL SYNC > /dev/null
  redis BGREWRITEAOF > /dev/null
  while [ "$(redis INFO persistence | tr -d '\r' | awk -F: '$1 == "aof_rewrite_in_progress" { print $2 }')" != "0" ]; do
    sleep 1
  done
}

measure() {
  local label="$1" variant="$2" number_length="$3"
  empty_store
  local memory_before disk_before memory_after resident_after disk_after stored
  memory_before="$(memory_field used_memory)"
  disk_before="$(append_only_bytes)"
  load_numbers "$variant" "$number_length" "$WINDOW_MILLISECONDS"
  # AOF는 1초마다 디스크에 내린다. 내린 뒤의 크기를 본다.
  sleep 2
  memory_after="$(memory_field used_memory)"
  resident_after="$(memory_field used_memory_rss)"
  disk_after="$(append_only_bytes)"
  if [ "$variant" = "set" ]; then
    stored="$(redis SCARD dupset:1)"
  else
    stored="$(redis DBSIZE)"
  fi
  awk -v label="$label" -v stored="$stored" -v memory="$((memory_after - memory_before))" \
    -v resident="$resident_after" -v disk="$((disk_after - disk_before))" \
    'BEGIN { printf "%s|%d|%.1f|%.1f|%.1f\n", label, stored, memory / stored, resident / 1048576, disk / stored }'
}

watch_expiry() {
  empty_store
  local memory_before
  memory_before="$(memory_field used_memory)"
  load_numbers text "$MEDIAN_NUMBER_LENGTH" "$SHORT_WINDOW_MILLISECONDS"
  echo "넣은 직후|$(redis DBSIZE)|$(( ($(memory_field used_memory) - memory_before) / 1048576 ))"
  local poll
  for poll in $(seq 1 "$EXPIRY_POLLS"); do
    sleep "$EXPIRY_POLL_SECONDS"
    echo "$((poll * EXPIRY_POLL_SECONDS))초 뒤|$(redis DBSIZE)|$(( ($(memory_field used_memory) - memory_before) / 1048576 ))"
    [ "$(redis DBSIZE)" = "0" ] && break
  done
}

remove_container() {
  docker rm -f "$CONTAINER" > /dev/null 2>&1 || true
}

remove_container
trap remove_container EXIT
# 답으로 정한 설정과 같게 띄운다: AOF를 1초마다 내리고 스냅숏은 쓰지 않는다.
# AOF를 스스로 줄여 쓰는 일은 끈다. 넣는 도중에 줄여 쓰면 번호 하나가 적히는 크기를 잴 수 없다.
docker run -d --name "$CONTAINER" --memory "$CONTAINER_MEMORY" "$REDIS_IMAGE" \
  redis-server --appendonly yes --appendfsync everysec --save "" --auto-aof-rewrite-percentage 0 > /dev/null
for _ in $(seq 1 "$STARTUP_POLLS"); do
  redis PING > /dev/null 2>&1 && break
  sleep 0.2
done

echo "Redis $(redis INFO server | tr -d '\r' | awk -F: '$1 == "redis_version" { print $2 }'), 번호 ${NUMBER_COUNT}개"
echo "키를 두는 방법|들어간 수|번호 하나의 메모리(바이트)|넣은 뒤 RSS(MiB)|번호 하나가 AOF에 적히는 크기(바이트)"
measure "글자 키, 번호 ${MEDIAN_NUMBER_LENGTH}자" text "$MEDIAN_NUMBER_LENGTH"
measure "글자 키, 번호 ${UUID_NUMBER_LENGTH}자" text "$UUID_NUMBER_LENGTH"
measure "글자 키, 번호 ${LONGEST_NUMBER_LENGTH}자" text "$LONGEST_NUMBER_LENGTH"
measure "16바이트 해시 키" digest 0
measure "16바이트 해시를 집합 하나에" set 0
echo
echo "창이 지난 뒤(창 $((SHORT_WINDOW_MILLISECONDS / 1000))초, 글자 키 번호 ${MEDIAN_NUMBER_LENGTH}자)"
echo "때|남은 키|더 쓰는 메모리(MiB)"
watch_expiry
