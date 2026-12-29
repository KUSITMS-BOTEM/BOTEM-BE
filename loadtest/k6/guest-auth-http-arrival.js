import http from 'k6/http';
import exec from 'k6/execution';
import { check } from 'k6';
import { Counter, Trend } from 'k6/metrics';

// 로컬 전용: 인증·공개 조회를 서로 독립된 일정 도착률로 실행한다.
const base = __ENV.BASE_URL || '';
if (!/^http:\/\/127\.0\.0\.1:\d+$/.test(base)) throw new Error('BASE_URL must be a loopback URL with a port');
const guests = JSON.parse(__ENV.GUESTS || '[]');
const readKey = __ENV.READ_SHARE_KEY;
const authRate = Number(__ENV.AUTH_RPS || 5);
const readRate = Number(__ENV.READ_RPS || 10);
const authUnit = __ENV.AUTH_TIME_UNIT || '1s';
const readUnit = __ENV.READ_TIME_UNIT || '1s';
const warmSeconds = Number(__ENV.WARMUP_SECONDS || 5);
const measureSeconds = Number(__ENV.MEASURE_SECONDS || 15);
if (!guests.length || !readKey || authRate <= 0 || readRate <= 0 || warmSeconds <= 0 || measureSeconds <= 0 || !['1s', '1m'].includes(authUnit) || !['1s', '1m'].includes(readUnit)) throw new Error('invalid test configuration');

const authDuration = new Trend('guest_auth_duration', true);
const readDuration = new Trend('public_detail_duration', true);
const authCount = new Counter('guest_auth_responses');
const readCount = new Counter('public_detail_responses');
const failures = new Counter('unexpected_responses');
const scenario = (fn, rate, duration, startTime, vus, timeUnit = '1s') => ({
    executor: 'constant-arrival-rate', exec: fn, rate, timeUnit, duration: `${duration}s`,
    startTime: `${startTime}s`, preAllocatedVUs: vus, maxVUs: 200,
});
export const options = {
    scenarios: {
        warmAuth: scenario('warmAuth', Math.min(authRate, 5), warmSeconds, 0, 15),
        warmRead: scenario('warmRead', Math.min(readRate, 5), warmSeconds, 0, 15),
        auth: scenario('auth', authRate, measureSeconds, warmSeconds, 100, authUnit),
        read: scenario('read', readRate, measureSeconds, warmSeconds, 30, readUnit),
    },
    thresholds: { unexpected_responses: ['count==0'], dropped_iterations: ['count==0'] },
};
function runAuth(measured) {
    const guest = guests[exec.scenario.iterationInTest % guests.length];
    const result = http.post(`${base}/api/fundings/share/${guest.key}/contributions/guest/access`,
        JSON.stringify({ participantName: guest.name, guestPassword: '1234' }),
        { headers: { 'Content-Type': 'application/json' }, timeout: '20s', tags: { api: 'guest_auth', phase: measured ? 'measured' : 'warmup' } });
    const ok = result.status === 200 && result.json('success') === true;
    check(result, { 'guest authentication succeeded': () => ok });
    if (!ok) failures.add(1, { api: 'guest_auth', status: String(result.status) });
    if (measured) { authDuration.add(result.timings.duration); authCount.add(1); }
}
function runRead(measured) {
    const result = http.get(`${base}/api/fundings/share/${readKey}`,
        { timeout: '20s', tags: { api: 'funding_detail', phase: measured ? 'measured' : 'warmup' } });
    const ok = result.status === 200 && result.json('success') === true;
    check(result, { 'public funding detail succeeded': () => ok });
    if (!ok) failures.add(1, { api: 'funding_detail', status: String(result.status) });
    if (measured) { readDuration.add(result.timings.duration); readCount.add(1); }
}
export function warmAuth() { runAuth(false); }
export function warmRead() { runRead(false); }
export function auth() { runAuth(true); }
export function read() { runRead(true); }
