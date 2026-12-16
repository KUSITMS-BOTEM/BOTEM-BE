import http from 'k6/http';
import { check } from 'k6';
import { Counter } from 'k6/metrics';
import { BASE_URL } from './common.js';

// dev 전용 테스트 펀딩 하나에 동시에 비회원 보태기를 보낸다.
// 요청 제한을 일시 상향한 dev 환경에서만 실행하며, 실제 사용자 펀딩에는 사용하지 않는다.
const FUNDING_SHARE_KEY = __ENV.FUNDING_SHARE_KEY;
const CONTRIBUTION_COUNT = positiveInteger('CONTRIBUTION_COUNT', 20);
const CONCURRENCY = positiveInteger('CONCURRENCY', 20);
const DUPLICATE_ATTEMPTS = positiveInteger('DUPLICATE_ATTEMPTS', 10);
const CONTRIBUTION_AMOUNT = positiveInteger('CONTRIBUTION_AMOUNT', 1000);

const created = new Counter('contribution_created');
const duplicatedName = new Counter('contribution_duplicated_name');
const rateLimited = new Counter('contribution_rate_limited');
const unexpected = new Counter('contribution_unexpected_response');

if (!FUNDING_SHARE_KEY) {
    throw new Error('FUNDING_SHARE_KEY에 dev 전용 테스트 펀딩 공유 키가 필요합니다.');
}

function positiveInteger(name, defaultValue) {
    const value = Number(__ENV[name] || defaultValue);
    if (!Number.isInteger(value) || value < 1) {
        throw new Error(`${name}은 1 이상의 정수여야 합니다.`);
    }
    return value;
}

export const options = {
    scenarios: {
        distinct_guests: {
            executor: 'shared-iterations',
            vus: Math.min(CONCURRENCY, CONTRIBUTION_COUNT),
            iterations: CONTRIBUTION_COUNT,
            exec: 'distinctGuest',
        },
        same_name_guests: {
            executor: 'shared-iterations',
            vus: Math.min(CONCURRENCY, DUPLICATE_ATTEMPTS),
            iterations: DUPLICATE_ATTEMPTS,
            exec: 'sameNameGuest',
            startTime: '15s',
        },
    },
    thresholds: {
        'contribution_created{scenario:distinct_guests}': [`count==${CONTRIBUTION_COUNT}`],
        'contribution_created{scenario:same_name_guests}': ['count==1'],
        'contribution_duplicated_name{scenario:same_name_guests}': [`count==${DUPLICATE_ATTEMPTS - 1}`],
        contribution_rate_limited: ['count==0'],
        contribution_unexpected_response: ['count==0'],
    },
    summaryTrendStats: ['avg', 'med', 'p(95)', 'p(99)', 'max'],
};

export function setup() {
    return { runId: __ENV.RUN_ID || Date.now().toString(36) };
}

function contribute(participantName, requestKey) {
    const response = http.post(
        `${BASE_URL}/api/fundings/share/${FUNDING_SHARE_KEY}/contributions`,
        JSON.stringify({
            requestKey,
            participantName,
            amount: CONTRIBUTION_AMOUNT,
            message: 'dev 부하 테스트 보탬입니다.',
            paperTemplateCode: 'LIME_DOT_GRID',
            guestPassword: '1234',
        }),
        {
            headers: { 'Content-Type': 'application/json' },
            // 동일 이름 경쟁에서 발생하는 409은 이 시나리오의 기대 결과다. 세부 오류 코드는 아래에서 별도로 검증한다.
            responseCallback: http.expectedStatuses(201, 409),
            tags: { name: 'POST /api/fundings/share/{shareKey}/contributions' },
        },
    );

    if (response.status === 201) {
        created.add(1);
    } else if (response.status === 409 && response.json('error.code') === 'FUNDING_032') {
        duplicatedName.add(1);
    } else if (response.status === 429) {
        rateLimited.add(1);
    } else {
        unexpected.add(1);
    }
    return response;
}

function shortHash(value, seed) {
    let hash = seed;
    for (let index = 0; index < value.length; index += 1) {
        hash ^= value.charCodeAt(index);
        hash = Math.imul(hash, 0x01000193);
    }
    return (hash >>> 0).toString(16).padStart(8, '0');
}

function participantRunToken(data) {
    // 전체 실행 ID를 두 개의 짧은 해시로 축약한다. 그룹 시각과 회차 접미사가 모두 반영되어,
    // 같은 날 반복 실행해도 50자 이름 제한 안에서 이전 비회원 이름과 충돌하지 않는다.
    return `${shortHash(data.runId, 0x811c9dc5)}${shortHash(data.runId, 0x01000193)}`;
}

export function distinctGuest(data) {
    // participantName은 최대 50자다. 실행별 토큰과 VU·iteration을 조합해 반복 회차 간 충돌을 피한다.
    const response = contribute(
        `부하-${participantRunToken(data)}-${__VU}-${__ITER}`,
        `${data.runId}-distinct-${__VU}-${__ITER}`,
    );
    check(response, { 'distinct guest created': (result) => result.status === 201 });
}

export function sameNameGuest(data) {
    const response = contribute(`중복-${participantRunToken(data)}`, `${data.runId}-duplicate-${__VU}-${__ITER}`);
    check(response, { 'same name is created or rejected': (result) => result.status === 201 || result.status === 409 });
}

export function handleSummary(data) {
    const duration = data.metrics.http_req_duration?.values || {};
    const failed = data.metrics.http_req_failed?.values || {};
    const createdCount = data.metrics.contribution_created?.values?.count || 0;
    const duplicatedCount = data.metrics.contribution_duplicated_name?.values?.count || 0;
    const rateLimitedCount = data.metrics.contribution_rate_limited?.values?.count || 0;
    const unexpectedCount = data.metrics.contribution_unexpected_response?.values?.count || 0;
    const table = [
        '| 생성 성공 | 중복 거부 | 요청 제한 | 예상 밖 응답 | 평균(ms) | p95(ms) | p99(ms) | HTTP 실패율 |',
        '|---|---|---|---|---|---|---|---|',
        `| ${createdCount} | ${duplicatedCount} | ${rateLimitedCount} | ${unexpectedCount} | ${(duration.avg || 0).toFixed(1)} | ${(duration['p(95)'] || 0).toFixed(1)} | ${(duration['p(99)'] || 0).toFixed(1)} | ${((failed.rate || 0) * 100).toFixed(2)}% |`,
    ].join('\n');

    return {
        stdout: `\n${table}\n`,
        [__ENV.SUMMARY_FILE || 'contribution-concurrency-summary.md']: table,
    };
}
