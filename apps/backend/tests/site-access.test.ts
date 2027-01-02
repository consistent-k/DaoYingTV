import assert from 'node:assert/strict';
import { devNull } from 'node:os';
import { test } from 'node:test';

Object.assign(process.env, {
    DOTENV_CONFIG_PATH: devNull,
    DAOYINGTV_LOG_TO_FILE: 'false',
    DAOYINGTV_SITE_PASSWORD: 'fixture-password-only',
    DAOYINGTV_AUTH_SECRET: 'fixture-secret-not-for-production-000000',
    VERCEL: '0',
    DAOYINGTV_VERCEL_ENTRY: '0',
    NODE_ENV: 'production',
    REDIS_URL: '',
    TMDB_API_TOKEN: ''
});
const { default: app } = await import('../src/app');
const prefix = '/api/daoyingtv';

test('configured HTTP sites require passwords and issue seven-day Web and TV sessions', async (t) => {
    const now = Date.parse('2026-01-01T00:00:00Z');
    const week = 7 * 24 * 60 * 60;
    t.mock.timers.enable({ apis: ['Date'], now });
    assert.equal((await app.request(`${prefix}/config`)).status, 401);
    const login = (client: string, password: string) =>
        app.request(`${prefix}/auth/login`, {
            method: 'POST',
            headers: { 'Content-Type': 'application/json', 'X-DaoYingTV-Browser': '1' },
            body: JSON.stringify({ client, password })
        });
    const invalid = await login('tv', 'incorrect');
    assert.equal(invalid.status, 401);
    const tv = await login('tv', 'fixture-password-only');
    assert.equal(tv.status, 200);
    const { token, expiresAt } = (await tv.json()) as { token: string; expiresAt: number };
    assert(token);
    assert.equal(expiresAt, now / 1000 + week);
    assert.equal(JSON.parse(Buffer.from(token.split('.')[1], 'base64url').toString()).exp, expiresAt);
    assert.equal((await app.request(`${prefix}/config`, { headers: { Authorization: `Bearer ${token}` } })).status, 200);
    const web = await login('web', 'fixture-password-only');
    assert.equal(web.status, 200);
    const cookieHeader = web.headers.get('Set-Cookie');
    assert(cookieHeader);
    assert.match(cookieHeader, new RegExp(`(?:^|;\\s*)Max-Age=${week}(?:;|$)`, 'i'));
    const cookie = cookieHeader.split(';')[0];
    const webToken = cookie.slice(cookie.indexOf('=') + 1);
    assert.equal(JSON.parse(Buffer.from(webToken.split('.')[1], 'base64url').toString()).exp, expiresAt);
    assert.equal((await app.request(`${prefix}/config`, { headers: { Cookie: cookie } })).status, 200);
    t.mock.timers.setTime(now + week * 1000 - 1000);
    assert.equal((await app.request(`${prefix}/config`, { headers: { Cookie: cookie } })).status, 200);
    assert.equal((await app.request(`${prefix}/config`, { headers: { Authorization: `Bearer ${token}` } })).status, 200);
    t.mock.timers.setTime(now + week * 1000);
    assert.equal((await app.request(`${prefix}/config`, { headers: { Cookie: cookie } })).status, 401);
    assert.equal((await app.request(`${prefix}/config`, { headers: { Authorization: `Bearer ${token}` } })).status, 401);
});
