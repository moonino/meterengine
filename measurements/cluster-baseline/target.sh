# 클러스터(deploy/kubernetes)를 재는 대상 설정. local-baseline의 스크립트에 TARGET으로 준다.
export BASE_URL="${BASE_URL:-http://localhost:28080}"
export API_KEY="${API_KEY:-me_test_wiCp766QYNqhyYm4Z7Xq9wYosNvQCeVC}"
source "$(cd "$(dirname "${BASH_SOURCE[0]:-$0}")/../.." && pwd)/deploy/kubernetes/scripts/env.sh"

event_count() {
  kubectl -n "$NAMESPACE" exec postgres-0 -- psql -U meterengine -d meterengine -Atc 'SELECT count(*) FROM event'
}
