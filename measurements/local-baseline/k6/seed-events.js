import http from 'k6/http';
import exec from 'k6/execution';
import { Counter } from 'k6/metrics';
import { config, intEnv, runIdEnv } from '../../test-storage/load-generator/k6/lib/config.js';
import { loadCustomerIds } from '../../test-storage/load-generator/k6/lib/customers.js';
import { buildEvent, transactionId } from '../../test-storage/load-generator/k6/lib/events.js';

// 팀 스크립트의 기본 주소는 팀 측정 환경이다. 로컬 데이터가 그리로 가지 않게 주소를 꼭 받는다.
if (!__ENV.BASE_URL) {
  throw new Error('BASE_URL 환경변수가 없다. 로컬 측정 환경의 주소를 준다');
}

const REQUEST = 'POST /v1/event-batches';
const STEP = 'seed';
const RUN_ID = runIdEnv('RUN_ID');
const TOTAL_EVENTS = intEnv('TOTAL_EVENTS');
const SENDERS = intEnv('SENDERS');
const EVENTS_PER_BATCH = 100;
const ACCEPTED = 202;
const KST_OFFSET_MS = 9 * 60 * 60 * 1000;

if (TOTAL_EVENTS % EVENTS_PER_BATCH !== 0) {
  throw new Error(`TOTAL_EVENTS는 ${EVENTS_PER_BATCH}의 배수여야 한다: ${TOTAL_EVENTS}`);
}

const accepted = new Counter('events_accepted');
const refused = new Counter('events_refused');

export const options = {
  summaryTrendStats: ['med', 'p(99)', 'max'],
  setupTimeout: '300s',
  scenarios: {
    seed: {
      executor: 'shared-iterations',
      vus: SENDERS,
      iterations: TOTAL_EVENTS / EVENTS_PER_BATCH,
      maxDuration: '6h',
    },
  },
};

// 사용량 조회와 같은 KST 기준으로 이번 달이 시작한 시각이다.
function monthStartMs(nowMs) {
  const kst = new Date(nowMs + KST_OFFSET_MS);
  return Date.UTC(kst.getUTCFullYear(), kst.getUTCMonth(), 1) - KST_OFFSET_MS;
}

export function setup() {
  const nowMs = Date.now();
  return {
    customerIds: loadCustomerIds(config.headers),
    windowStartMs: monthStartMs(nowMs),
    windowEndMs: nowMs,
    startedAt: new Date(nowMs).toISOString(),
  };
}

// 이벤트가 이번 달 첫날부터 지금까지 고르게 퍼지도록 순번으로 발생 시각을 정한다.
function occurredAt(data, sequence) {
  const span = data.windowEndMs - data.windowStartMs;
  return new Date(data.windowStartMs + Math.floor((sequence / TOTAL_EVENTS) * span)).toISOString();
}

function seedEvent(data, sequence) {
  const event = buildEvent(data.customerIds, transactionId(RUN_ID, STEP, sequence), sequence);
  return { ...event, timestamp: occurredAt(data, sequence) };
}

function countResults(res) {
  if (res.status !== ACCEPTED) {
    refused.add(EVENTS_PER_BATCH);
    console.log(`FAILED_BATCH status=${res.status} error_code=${res.error_code} body=${res.body}`);
    return;
  }
  const acceptedCount = res.json('results').filter((result) => result.result === 'accepted').length;
  accepted.add(acceptedCount);
  refused.add(EVENTS_PER_BATCH - acceptedCount);
}

export default function (data) {
  const firstSequence = exec.scenario.iterationInTest * EVENTS_PER_BATCH;
  const events = Array.from({ length: EVENTS_PER_BATCH }, (_, offset) => seedEvent(data, firstSequence + offset));
  const res = http.post(`${config.baseUrl}/v1/event-batches`, JSON.stringify({ events }), {
    headers: config.headers,
    tags: { name: REQUEST },
    timeout: '60s',
  });
  countResults(res);
}

export function handleSummary(data) {
  const metadata = {
    total_events: TOTAL_EVENTS,
    senders: SENDERS,
    events_per_batch: EVENTS_PER_BATCH,
    started_at: data.setup_data?.startedAt ?? null,
    ended_at: new Date().toISOString(),
  };
  const accepted_events = data.metrics.events_accepted?.values.count ?? 0;
  const refused_events = data.metrics.events_refused?.values.count ?? 0;
  const seconds = data.state.testRunDurationMs / 1000;
  return {
    stdout: `받은 건수 ${accepted_events}, 받지 못한 건수 ${refused_events}, ${seconds.toFixed(1)}초\n`,
    [`${config.resultDir}/${RUN_ID}-seed.json`]: JSON.stringify({ run_id: RUN_ID, metadata, k6: data }, null, 2),
  };
}
