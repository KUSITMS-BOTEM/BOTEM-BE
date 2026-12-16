import http from 'k6/http';
import { check } from 'k6';
import { Trend } from 'k6/metrics';
import { BASE_URL, randomInt } from './common.js';

const PROFILE = __ENV.READ_PROFILE;
const SHARE_KEYS = (__ENV.SHARE_KEYS || '')
    .split(',')
    .map((shareKey) => shareKey.trim())
    .filter(Boolean);
const BASELINE_RPS = positiveInteger('BASELINE_RPS', 10);
const BASELINE_DURATION = __ENV.BASELINE_DURATION || '5m';
const LOAD_RPS = positiveInteger('LOAD_RPS', 30);
const STEP_RPS = positiveIntegerList('STEP_RPS', '10,20,30,40,50');
const STRESS_RPS = positiveIntegerList('STRESS_RPS', '50,75,100,150,200');
const STEP_DURATION = __ENV.STEP_DURATION || '1m';
const LOAD_DURATION = __ENV.LOAD_DURATION || '30m';
const SOAK_DURATION = __ENV.SOAK_DURATION || '1h';
const SPIKE_RPS = positiveInteger('SPIKE_RPS', 100);
const PRE_ALLOCATED_VUS = positiveInteger('PRE_ALLOCATED_VUS', 20);
const MAX_VUS = positiveInteger('MAX_VUS', 200);

const requestLatency = new Trend('loadtest_request_latency', true);

if (!['baseline', 'step-load', 'load', 'stress', 'spike', 'soak'].includes(PROFILE)) {
    throw new Error('READ_PROFILE은 baseline, step-load, load, stress, spike, soak 중 하나여야 합니다.');
}

if (SHARE_KEYS.length === 0) {
    throw new Error('SHARE_KEYS에 dev 테스트용 공개 펀딩 공유 키를 쉼표로 구분해 입력해야 합니다.');
}

function positiveInteger(name, defaultValue) {
    const value = Number(__ENV[name] || defaultValue);
    if (!Number.isInteger(value) || value < 1) {
        throw new Error(`${name}은 1 이상의 정수여야 합니다.`);
    }
    return value;
}

function positiveIntegerList(name, defaultValue) {
    const values = (__ENV[name] || defaultValue).split(',').map((value) => Number(value.trim()));
    if (values.length === 0 || values.some((value) => !Number.isInteger(value) || value < 1)) {
        throw new Error(`${name}은 쉼표로 구분한 1 이상의 정수여야 합니다.`);
    }
    return values;
}

function arrivalRateScenario(rate, duration) {
    return {
        executor: 'constant-arrival-rate',
        rate,
        timeUnit: '1s',
        duration,
        preAllocatedVUs: PRE_ALLOCATED_VUS,
        maxVUs: MAX_VUS,
    };
}

function rampingArrivalRateScenario(rates) {
    return {
        executor: 'ramping-arrival-rate',
        startRate: rates[0],
        timeUnit: '1s',
        preAllocatedVUs: PRE_ALLOCATED_VUS,
        maxVUs: MAX_VUS,
        stages: rates.map((target) => ({ target, duration: STEP_DURATION })),
    };
}

function scenarioForProfile() {
    switch (PROFILE) {
        case 'baseline':
            return arrivalRateScenario(BASELINE_RPS, BASELINE_DURATION);
        case 'step-load':
            return rampingArrivalRateScenario(STEP_RPS);
        case 'load':
            return arrivalRateScenario(LOAD_RPS, LOAD_DURATION);
        case 'stress':
            return rampingArrivalRateScenario(STRESS_RPS);
        case 'spike':
            return {
                executor: 'ramping-arrival-rate',
                startRate: BASELINE_RPS,
                timeUnit: '1s',
                preAllocatedVUs: PRE_ALLOCATED_VUS,
                maxVUs: MAX_VUS,
                stages: [
                    { target: BASELINE_RPS, duration: '30s' },
                    { target: SPIKE_RPS, duration: '10s' },
                    { target: SPIKE_RPS, duration: '60s' },
                    { target: BASELINE_RPS, duration: '30s' },
                ],
            };
        case 'soak':
            return arrivalRateScenario(BASELINE_RPS, SOAK_DURATION);
        default:
            throw new Error(`지원하지 않는 프로필입니다: ${PROFILE}`);
    }
}

export const options = {
    scenarios: { [PROFILE]: scenarioForProfile() },
    thresholds: {
        http_req_failed: ['rate<0.01'],
        http_req_duration: ['p(95)<300'],
    },
    summaryTrendStats: ['avg', 'med', 'p(95)', 'p(99)', 'max'],
};

export default function () {
    const shareKey = SHARE_KEYS[randomInt(0, SHARE_KEYS.length - 1)];
    const response = http.get(`${BASE_URL}/api/fundings/share/${shareKey}`, {
        tags: { name: 'GET /api/fundings/share/{shareKey}', profile: PROFILE },
    });

    requestLatency.add(response.timings.duration);
    check(response, { 'status 200': (result) => result.status === 200 });
}

export function handleSummary(data) {
    const duration = data.metrics.http_req_duration?.values || {};
    const failed = data.metrics.http_req_failed?.values || {};
    const requests = data.metrics.http_reqs?.values || {};
    const table = [
        '| 프로필 | 요청 수 | RPS | 평균(ms) | p95(ms) | p99(ms) | 실패율 |',
        '|---|---|---|---|---|---|---|',
        `| ${PROFILE} | ${requests.count || 0} | ${(requests.rate || 0).toFixed(2)} | ${(duration.avg || 0).toFixed(1)} | ${(duration['p(95)'] || 0).toFixed(1)} | ${(duration['p(99)'] || 0).toFixed(1)} | ${((failed.rate || 0) * 100).toFixed(2)}% |`,
    ].join('\n');

    return {
        stdout: `\n${table}\n`,
        [__ENV.SUMMARY_FILE || `${PROFILE}-summary.md`]: table,
    };
}
