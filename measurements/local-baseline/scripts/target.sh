# 측정 대상의 주소와 키, 저장된 이벤트 수를 세는 방법. 키는 local 프로파일이 넣는 데모 도입사 테스트 환경의 공개된 로컬 키다.
export BASE_URL="${BASE_URL:-http://localhost:18080}"
export API_KEY="${API_KEY:-me_test_wiCp766QYNqhyYm4Z7Xq9wYosNvQCeVC}"
LOCAL_BASELINE_HOME="$(cd "$(dirname "${BASH_SOURCE[0]:-$0}")/.." && pwd)"

event_count() {
  docker compose -f "$LOCAL_BASELINE_HOME/compose.yml" exec -T postgres \
    psql -U meterengine -d meterengine -Atc 'SELECT count(*) FROM event'
}
