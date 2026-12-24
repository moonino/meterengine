import http from 'k6/http';
import exec from 'k6/execution';
import { Counter, Trend } from 'k6/metrics';
import { config, intEnv, runIdEnv } from '../../test-storage/load-generator/k6/lib/config.js';
import { loadCustomerIds } from '../../test-storage/load-generator/k6/lib/customers.js';
import { buildEvent, isResend, transactionId } from '../../test-storage/load-generator/k6/lib/events.js';

// 팀 스크립트의 기본 주소는 팀 측정 환경이다. 부하가 그리로 가지 않게 주소를 꼭 받는다.
if (!__ENV.BASE_URL) {
  throw new Error('BASE_URL 환경변수가 없다. 부하를 걸 주소를 준다');
}

const RUN_ID = runIdEnv('RUN_ID');
const DURATION_SECONDS = intEnv('DURATION_SECONDS');
const INGESTS_PER_SECOND = intEnv('INGESTS_PER_SECOND');
const READS_PER_SECOND = intEnv('READS_PER_SECOND');
// 수집 요청 몇 건마다 한 건을 앞서 보낸 이벤트로 다시 보낼지다. 0이면 다시 보내지 않는다.
const RESEND_PERIOD = countEnv('RESEND_PERIOD');
// 처음 보낸 뒤 몇 초 지난 이벤트를 다시 보낼지다. 0이면 바로 앞의 것을 다시 보낸다.
const RESEND_DELAY_SECONDS = countEnv('RESEND_DELAY_SECONDS');
// 수집 요청 몇 건마다 한 건을 등록되지 않은 고객으로 보낼지다. 0이면 그렇게 보내지 않는다.
const UNKNOWN_CUSTOMER_PERIOD = countEnv('UNKNOWN_CUSTOMER_PERIOD');
// 등록되지 않은 고객의 번호는 이 앞부분에 순번을 붙여 만든다. 버전 4 UUID의 꼴이라 형식 검사는 지난다.
const UNKNOWN_CUSTOMER_PREFIX = '00000000-0000-4000-8000-';
const UUID_NODE_DIGITS = 12;
const STEP = 'steady';
// 서버가 멈춘 동안의 요청이 오래 매달리지 않고 실패로 세어지게 짧게 둔다.
const TIMEOUT_SECONDS = 5;
const ACCEPTED = 202;
const OK = 200;
const KINDS = ['ingest', 'read'];

const MILLISECONDS_PER_SECOND = 1000;

function countEnv(name) {
  const value = Number(__ENV[name] || 0);
  if (!Number.isInteger(value) || value < 0) {
    throw new Error(`${name} 값이 잘못됐다: ${__ENV[name]}`);
  }
  return value;
}

const resent = new Counter('ingest_resent');
const unknownCustomer = new Counter('ingest_unknown_customer');
const sent = Object.fromEntries(KINDS.map((kind) => [kind, new Counter(`${kind}_sent`)]));
const failed = Object.fromEntries(KINDS.map((kind) => [kind, new Counter(`${kind}_failed`)]));
// 실패가 난 시각(시작 뒤 몇 초)의 최소와 최대가 끊긴 구간의 처음과 끝이다.
const failedAtSeconds = Object.fromEntries(KINDS.map((kind) => [kind, new Trend(`${kind}_failed_at_seconds`)]));

function steadyRate(perSecond, functionName) {
  return {
    executor: 'constant-arrival-rate',
    exec: functionName,
    rate: perSecond,
    timeUnit: '1s',
    duration: `${DURATION_SECONDS}s`,
    // 응답이 없는 동안에도 정한 속도로 보내려면 대기 시간만큼의 요청이 겹쳐 떠 있을 수 있어야 한다.
    preAllocatedVUs: perSecond * TIMEOUT_SECONDS,
  };
}

export const options = {
  summaryTrendStats: ['min', 'max'],
  setupTimeout: '300s',
  scenarios: {
    ingest: steadyRate(INGESTS_PER_SECOND, 'ingest'),
    read: steadyRate(READS_PER_SECOND, 'read'),
  },
};

export function setup() {
  return { customerIds: loadCustomerIds(config.headers), startedAtMs: Date.now() };
}

function record(kind, res, expectedStatus, data) {
  sent[kind].add(1);
  if (res.status !== expectedStatus) {
    failed[kind].add(1);
    failedAtSeconds[kind].add((Date.now() - data.startedAtMs) / 1000);
  }
}

// 다시 보낼 차례면 앞서 보낸 순번을, 아니면 제 순번을 준다.
function sequenceToSend(sequence) {
  if (RESEND_PERIOD === 0 || !isResend(sequence, RESEND_PERIOD)) {
    return sequence;
  }
  const earlier = sequence - Math.max(1, RESEND_DELAY_SECONDS * INGESTS_PER_SECOND);
  // 그 순번도 다시 보낼 차례였다면 제 번호로 보낸 적이 없다. 하나 앞의 것을 고른다.
  const original = isResend(earlier, RESEND_PERIOD) ? earlier - 1 : earlier;
  // 아직 그만큼 보내지 않은 처음에는 제 순번을 보낸다.
  return original < 0 ? sequence : original;
}

// 다시 보낸 요청이 처음 것과 글자까지 같도록 발생 시각을 보낸 때가 아니라 순번으로 정한다.
function occurredAt(sequence, data) {
  return new Date(data.startedAtMs + (sequence * MILLISECONDS_PER_SECOND) / INGESTS_PER_SECOND).toISOString();
}

function isForUnknownCustomer(sequence) {
  return UNKNOWN_CUSTOMER_PERIOD > 0 && sequence % UNKNOWN_CUSTOMER_PERIOD === 0;
}

function unknownCustomerId(sequence) {
  return UNKNOWN_CUSTOMER_PREFIX + String(sequence).padStart(UUID_NODE_DIGITS, '0');
}

function eventOf(sequence, data) {
  const event = { ...buildEvent(data.customerIds, transactionId(RUN_ID, STEP, sequence), sequence), timestamp: occurredAt(sequence, data) };
  return isForUnknownCustomer(sequence) ? { ...event, customer_id: unknownCustomerId(sequence) } : event;
}

export function ingest(data) {
  const iteration = exec.scenario.iterationInTest;
  const sequence = sequenceToSend(iteration);
  if (sequence !== iteration) {
    resent.add(1);
  }
  if (isForUnknownCustomer(sequence)) {
    unknownCustomer.add(1);
  }
  const event = eventOf(sequence, data);
  const res = http.post(`${config.baseUrl}/v1/events`, JSON.stringify(event), {
    headers: config.headers,
    tags: { name: 'ingest' },
    timeout: `${TIMEOUT_SECONDS}s`,
  });
  record('ingest', res, ACCEPTED, data);
}

export function read(data) {
  const res = http.get(`${config.baseUrl}/v1/events?size=20`, {
    headers: config.headers,
    tags: { name: 'read' },
    timeout: `${TIMEOUT_SECONDS}s`,
  });
  record('read', res, OK, data);
}

function outcomeOf(kind, metrics) {
  const failures = metrics[`${kind}_failed`]?.values.count ?? 0;
  const window = metrics[`${kind}_failed_at_seconds`]?.values;
  return {
    sent: metrics[`${kind}_sent`]?.values.count ?? 0,
    failed: failures,
    first_failure_at_seconds: failures > 0 ? window.min : null,
    last_failure_at_seconds: failures > 0 ? window.max : null,
  };
}

function lineOf(kind, outcome) {
  const window = outcome.failed > 0
    ? `, 실패 구간 ${outcome.first_failure_at_seconds.toFixed(1)}초~${outcome.last_failure_at_seconds.toFixed(1)}초`
    : '';
  return `${kind}: 보낸 요청 ${outcome.sent}, 실패 ${outcome.failed}${window}\n`;
}

export function handleSummary(data) {
  const outcomes = Object.fromEntries(KINDS.map((kind) => [kind, outcomeOf(kind, data.metrics)]));
  const dropped = data.metrics.dropped_iterations?.values.count ?? 0;
  const resentCount = data.metrics.ingest_resent?.values.count ?? 0;
  const unknownCustomerCount = data.metrics.ingest_unknown_customer?.values.count ?? 0;
  const metadata = {
    duration_seconds: DURATION_SECONDS,
    ingests_per_second: INGESTS_PER_SECOND,
    reads_per_second: READS_PER_SECOND,
    resend_period: RESEND_PERIOD,
    resend_delay_seconds: RESEND_DELAY_SECONDS,
    unknown_customer_period: UNKNOWN_CUSTOMER_PERIOD,
    timeout_seconds: TIMEOUT_SECONDS,
    started_at: data.setup_data ? new Date(data.setup_data.startedAtMs).toISOString() : null,
  };
  return {
    stdout: KINDS.map((kind) => lineOf(kind, outcomes[kind])).join('') + `다시 보낸 요청 ${resentCount}\n없는 고객으로 보낸 요청 ${unknownCustomerCount}\n보내지 못한 요청 ${dropped}\n`,
    [`${config.resultDir}/${RUN_ID}-steady.json`]: JSON.stringify({ run_id: RUN_ID, metadata, outcomes, resent: resentCount, unknown_customer: unknownCustomerCount, dropped }, null, 2),
  };
}
