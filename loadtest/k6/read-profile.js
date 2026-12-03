import http from 'k6/http';
import { check } from 'k6';
import { BASE_URL, randomInt, shareKeyOf } from './common.js';

// Spike·Soak은 데이터 상태를 바꾸지 않는 공개 펀딩 상세 조회만 사용한다.
// 스케일 아웃 반응과 장시간 연결·메모리 안정성을 같은 읽기 경로로 비교할 수 있다.
const PROFILE = __ENV.READ_PROFILE;
const PEAK_VUS = Number(__ENV.SPIKE_PEAK_VUS || 500);
const SOAK_VUS = Number(__ENV.SOAK_VUS || 100);
const SOAK_DURATION = __ENV.SOAK_DURATION || '1h';
const WARMUP_VUS = Math.min(50, PEAK_VUS);

if (!['spike', 'soak'].includes(PROFILE)) {
    throw new Error('READ_PROFILE은 spike 또는 soak이어야 합니다.');
}

if (!Number.isInteger(PEAK_VUS) || PEAK_VUS < 1 || !Number.isInteger(SOAK_VUS) || SOAK_VUS < 1) {
    throw new Error('SPIKE_PEAK_VUS와 SOAK_VUS는 1 이상의 정수여야 합니다.');
}

const spikeScenario = {
    executor: 'ramping-vus',
    startVUs: 0,
    stages: [
        { duration: '15s', target: WARMUP_VUS },
        { duration: '10s', target: PEAK_VUS },
        { duration: '60s', target: PEAK_VUS },
        { duration: '15s', target: WARMUP_VUS },
        { duration: '10s', target: 0 },
    ],
    gracefulRampDown: '15s',
};

const soakScenario = {
    executor: 'constant-vus',
    vus: SOAK_VUS,
    duration: SOAK_DURATION,
    gracefulStop: '30s',
};

export const options = {
    scenarios: { [PROFILE]: PROFILE === 'spike' ? spikeScenario : soakScenario },
    thresholds: {
        http_req_duration: ['p(95)<300'],
        http_req_failed: ['rate<0.01'],
    },
    summaryTrendStats: ['avg', 'med', 'p(95)', 'p(99)', 'max'],
};

export default function () {
    const response = http.get(`${BASE_URL}/api/fundings/share/${shareKeyOf(randomInt(1, 5000))}`, {
        tags: { name: 'GET /api/fundings/share/{shareKey}', profile: PROFILE },
    });
    check(response, { 'status 200': (result) => result.status === 200 });
}

export function handleSummary(data) {
    const duration = data.metrics.http_req_duration?.values || {};
    const failed = data.metrics.http_req_failed?.values || {};
    const count = data.metrics.http_reqs?.values?.count || 0;
    const table = [
        '| 프로필 | 요청 수 | 평균(ms) | p95(ms) | p99(ms) | 실패율 |',
        '|---|---|---|---|---|---|',
        `| ${PROFILE} | ${count} | ${(duration.avg || 0).toFixed(1)} | ${(duration['p(95)'] || 0).toFixed(1)} | ${(duration['p(99)'] || 0).toFixed(1)} | ${((failed.rate || 0) * 100).toFixed(2)}% |`,
    ].join('\n');

    return { stdout: `\n${table}\n`, [__ENV.SUMMARY_FILE || `${PROFILE}-summary.md`]: table };
}
