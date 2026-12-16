import http from 'k6/http';
import exec from 'k6/execution';
import { config, intEnv, runIdEnv } from '../../test-storage/load-generator/k6/lib/config.js';

// 팀 스크립트의 기본 주소는 팀 측정 환경이다. 로컬 측정이 그리로 가지 않게 주소를 꼭 받는다.
if (!__ENV.BASE_URL) {
  throw new Error('BASE_URL 환경변수가 없다. 로컬 측정 환경의 주소를 준다');
}

const RUN_ID = runIdEnv('RUN_ID');
const REPEATS = intEnv('REPEATS');
const TIMEOUT_SECONDS = intEnv('TIMEOUT_SECONDS');
const WARMUP_REPEATS = 2;
const OK = 200;
const KST_OFFSET_MS = 9 * 60 * 60 * 1000;
const PATHS = {
  usage: (month) => `/v1/usage?month=${month}`,
  draft_invoices: (month) => `/v1/invoices/draft?month=${month}`,
  usage_search: (month) => `/v1/usage/search?month=${month}`,
  dashboard: () => '/v1/dashboard',
  events_page: () => '/v1/events?size=20',
};
const READS = (__ENV.READS || 'usage,draft_invoices').split(',');
if (READS.some((read) => !(read in PATHS))) {
  throw new Error(`READS 값이 잘못됐다: ${__ENV.READS}`);
}

const durationOf = (read) => `http_req_duration{name:${read}}`;
const failedOf = (read) => `http_req_failed{name:${read}}`;

export const options = {
  summaryTrendStats: ['min', 'med', 'p(95)', 'max'],
  setupTimeout: `${TIMEOUT_SECONDS * WARMUP_REPEATS * Object.keys(PATHS).length}s`,
  scenarios: {
    // 조회끼리 서로 느리게 하지 않도록 한 번에 하나씩 보낸다.
    read: { executor: 'per-vu-iterations', vus: 1, iterations: REPEATS * READS.length, maxDuration: '6h' },
  },
  // 조회별 값이 요약에 나오게 하려고 늘 통과하는 조건을 건다.
  thresholds: Object.fromEntries(READS.flatMap((read) => [[durationOf(read), ['max>=0']], [failedOf(read), ['rate>=0']]])),
};

// 사용량 조회와 같은 KST 기준의 달이다.
function currentMonth() {
  return new Date(Date.now() + KST_OFFSET_MS).toISOString().slice(0, 7);
}

function get(read, month, name) {
  return http.get(`${config.baseUrl}${PATHS[read](month)}`, {
    headers: config.headers,
    tags: { name },
    timeout: `${TIMEOUT_SECONDS}s`,
    responseCallback: http.expectedStatuses(OK),
  });
}

// JVM과 DB 캐시가 식은 첫 요청은 재지 않는다.
export function setup() {
  const month = currentMonth();
  for (let repeat = 0; repeat < WARMUP_REPEATS; repeat += 1) {
    READS.forEach((read) => get(read, month, 'warmup'));
  }
  return { month, startedAt: new Date().toISOString() };
}

export default function (data) {
  const read = READS[exec.scenario.iterationInTest % READS.length];
  get(read, data.month, read);
}

function line(data, read) {
  const duration = data.metrics[durationOf(read)].values;
  const failedCount = data.metrics[failedOf(read)].values.passes;
  const millis = (value) => `${value.toFixed(1)}ms`;
  return `${read}: 최소 ${millis(duration.min)}, 중앙값 ${millis(duration.med)}, p95 ${millis(duration['p(95)'])}, 최대 ${millis(duration.max)}, 실패 ${failedCount}/${REPEATS}`;
}

export function handleSummary(data) {
  const metadata = { repeats: REPEATS, reads: READS, month: data.setup_data?.month ?? null, started_at: data.setup_data?.startedAt ?? null, ended_at: new Date().toISOString() };
  return {
    stdout: `${READS.map((read) => line(data, read)).join('\n')}\n`,
    [`${config.resultDir}/${RUN_ID}-read-latency.json`]: JSON.stringify({ run_id: RUN_ID, metadata, k6: data }, null, 2),
  };
}
