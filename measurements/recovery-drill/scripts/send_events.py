"""이벤트를 100건씩 묶어 보낸다. 받지 않은 이벤트가 있으면 1로 끝난다.

쓰는 법: send_events.py <주소> <번호 앞부분> <첫 순번> <건수> <고객 번호>...
"""
import json
import os
import sys
import urllib.request
from datetime import datetime, timezone

BATCH_SIZE = 100
# local 프로파일이 넣는 데모 도입사 테스트 환경의 공개된 로컬 키다.
API_KEY = os.environ.get("API_KEY", "me_test_wiCp766QYNqhyYm4Z7Xq9wYosNvQCeVC")


def build_event(prefix, sequence, customer_ids):
    return {
        "transaction_id": f"{prefix}-{sequence}",
        "customer_id": customer_ids[sequence % len(customer_ids)],
        "type": "llm_request",
        "properties": {"model": "claude-opus-5-5", "input_tokens": 100 + sequence, "output_tokens": 50 + sequence},
        "timestamp": datetime.now(timezone.utc).isoformat(),
    }


def send(base_url, events):
    request = urllib.request.Request(
        f"{base_url}/v1/event-batches",
        data=json.dumps({"events": events}).encode(),
        headers={"Authorization": f"Bearer {API_KEY}", "Content-Type": "application/json"},
    )
    with urllib.request.urlopen(request, timeout=30) as response:
        results = json.load(response)["results"]
    refused = [result for result in results if result["result"] != "accepted"]
    if refused:
        raise SystemExit(f"받지 않은 이벤트가 {len(refused)}건 있다: {refused[0]}")


def main():
    base_url, prefix, first, count, *customer_ids = sys.argv[1:]
    sequences = range(int(first), int(first) + int(count))
    for start in range(0, len(sequences), BATCH_SIZE):
        send(base_url, [build_event(prefix, sequence, customer_ids) for sequence in sequences[start:start + BATCH_SIZE]])


if __name__ == "__main__":
    main()
