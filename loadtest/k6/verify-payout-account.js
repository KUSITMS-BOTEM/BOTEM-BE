import http from 'k6/http';
import { check } from 'k6';
import { BASE_URL, accessTokenOf } from './common.js';

// seed.sql의 고정 계좌 암호문이 현재 lab 앱의 키로 복호화되는지 확인한다.
export const options = { vus: 1, iterations: 1 };

export default function () {
    const response = http.get(`${BASE_URL}/api/users/me/payout-accounts`, {
        headers: { Authorization: `Bearer ${accessTokenOf(1)}` },
        tags: { name: 'GET /api/users/me/payout-accounts (seed verification)' },
    });

    check(response, {
        'seeded payout account is decryptable': (result) => result.status === 200 && result.json('data.0.accountNumber') !== '',
    });
}
