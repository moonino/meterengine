# 그림자 조회의 결과 건수를 읽는 함수. env.sh와 dual-write의 stores.sh를 먼저 읽어야 한다.
SHADOW_READ_METRIC=meterengine_metric_usage_shadow_read_total
SHADOW_READ_RESULTS="same different failed uncomputable"

# 조회는 api 파드가 받는다. 파드마다 따로 세므로 더한다. "same 12 different 0 failed 0 uncomputable 0" 꼴로 낸다.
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

# 앞뒤로 읽은 두 줄의 차이를 낸다.
shadow_reads_between() {
  echo "$1 $2" | awk '{ half = NF / 2; for (i = 1; i <= half; i += 2) printf "%s %d ", $i, $(i + half + 1) - $(i + 1); print "" }'
}
