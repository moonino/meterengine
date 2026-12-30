# 그림자 조회의 결과 건수를 읽는 함수. env.sh와 dual-write의 stores.sh를 먼저 읽어야 한다.
SHADOW_READ_METRIC=meterengine_metric_usage_shadow_read_total
SHADOW_READ_RESULTS="same settled different failed uncomputable skipped abandoned"
# 서버가 처음 달랐던 것을 다시 견주기까지 두는 시간(기본 2초)과 다시 묻는 시간을 더한 것보다 길어야 한다.
COMPARISON_QUIET_SECONDS=5

# 조회는 api 파드가 받는다. 파드마다 따로 세므로 더한다. "same 12 settled 0 different 0 ..." 꼴로 낸다.
shadow_read_counts() {
  local pod
  for pod in $(backend_pods | grep '^api-'); do
    metrics_of "$pod"
  done | awk -v metric="$SHADOW_READ_METRIC" -v results="$SHADOW_READ_RESULTS" '
    index($1, metric "{") == 1 {
      match($1, /result="[a-z]+"/)
      count[substr($1, RSTART + 8, RLENGTH - 9)] += $2
    }
    END {
      split(results, names, " ")
      for (i = 1; i in names; i++) printf "%s %d ", names[i], count[names[i]]
      print ""
    }'
}

# 견주기는 응답 뒤에 하고 처음 달랐던 것은 조금 뒤에 다시 견준다. 건수가 더 늘지 않을 때까지 기다려야 다 센다.
wait_until_compared() {
  local before="" now
  now=$(shadow_read_counts)
  until [ "$now" = "$before" ]; do
    sleep "$COMPARISON_QUIET_SECONDS"
    before=$now
    now=$(shadow_read_counts)
  done
}

# 앞뒤로 읽은 두 줄의 차이를 낸다.
shadow_reads_between() {
  echo "$1 $2" | awk '{ half = NF / 2; for (i = 1; i <= half; i += 2) printf "%s %d ", $i, $(i + half + 1) - $(i + 1); print "" }'
}
