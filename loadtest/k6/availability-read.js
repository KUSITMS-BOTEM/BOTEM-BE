import http from 'k6/http';
import { check } from 'k6';
import { BASE_URL, shareKeyOf } from './common.js';

// 장애 주입 중에도 공개 펀딩 상세 요청을 계속 보내 앱 경로의 성공률과 지연을 관찰한다.
const VUS = Number(__ENV.AVAILABILITY_VUS || 10);
const DURATION = __ENV.AVAILABILITY_DURATION || '5m';
const FUNDING_ID = Number(__ENV.PROBE_FUNDING_ID || 1);

if (!Number.isInteger(VUS) || VUS < 1 || !Number.isInteger(FUNDING_ID) || FUNDING_ID < 1) {
    throw new Error('AVAILABILITY_VUS와 PROBE_FUNDING_ID는 1 이상의 정수여야 합니다.');
}

export const options = {
    scenarios: {
        availability: {
            executor: 'constant-vus',
            vus: VUS,
            duration: DURATION,
            gracefulStop: '10s',
        },
    },
    summaryTrendStats: ['avg', 'med', 'p(95)', 'p(99)', 'max'],
};

export default function () {
    const response = http.get(`${BASE_URL}/api/fundings/share/${shareKeyOf(FUNDING_ID)}`, {
        tags: { name: 'GET /api/fundings/share/{shareKey}', test: 'availability' },
    });
    check(response, { 'status 200': (result) => result.status === 200 });
}
