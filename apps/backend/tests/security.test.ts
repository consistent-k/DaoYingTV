import assert from 'node:assert/strict';
import { createServer } from 'node:http';
import { devNull } from 'node:os';
import { test } from 'node:test';
import { setTimeout as delay } from 'node:timers/promises';

import type { MatchRequest } from '@daoyingtv/shared';

// Tests must never load a developer's dotenv, Redis or TMDB credentials.
Object.assign(process.env, {
    DOTENV_CONFIG_PATH: devNull,
    DAOYINGTV_LOG_TO_FILE: 'false',
    DAOYINGTV_SITE_PASSWORD: '',
    DAOYINGTV_AUTH_SECRET: '',
    VERCEL: '0',
    DAOYINGTV_VERCEL_ENTRY: '0',
    REDIS_URL: '',
    TMDB_API_TOKEN: ''
});
const { default: app } = await import('../src/app');
const { default: request } = await import('../src/utils/cms/request');
const { cmsOutbound } = await import('../src/utils/cms/outbound');
const { matchAll, matchStream } = await import('../src/utils/match');
const prefix = '/api/daoyingtv';
const post = (path: string, body: unknown) => app.request(`${prefix}${path}`, { method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify(body) });
const matchRequest = (size: number, url = 'https://cms.example.invalid'): MatchRequest => ({
    title: 'Fixture',
    originalTitle: 'Fixture',
    mediaType: 'movie',
    tmdbId: 1,
    sources: Array.from({ length: size }, (_, index) => ({ id: `source-${index}`, name: `Source ${index}`, url }))
});

test('passwordless Node mode blocks local CMS requests from both API routes', async () => {
    let hits = 0;
    const fixture = createServer((_req, res) => {
        hits++;
        res.setHeader('Content-Type', 'application/json');
        res.end(JSON.stringify({ code: 1, class: [], list: [] }));
    });
    await new Promise<void>((resolve) => fixture.listen(0, '127.0.0.1', resolve));
    try {
        const address = fixture.address();
        assert(address && typeof address !== 'string');
        const url = `http://127.0.0.1:${address.port}`;
        const cms = await app.request(`${prefix}/cms/proxy`, { headers: { 'x-proxy-target': url, 'x-proxy-action': 'home' } });
        assert.notEqual(((await cms.json()) as { code: number }).code, 0);
        const match = await post('/match', matchRequest(1, url));
        assert.equal(match.status, 200);
        assert.deepEqual(((await match.json()) as { data: { results: unknown[] }[] }).data[0].results, []);
        assert.equal(hits, 0);
    } finally {
        await new Promise<void>((resolve) => fixture.close(() => resolve()));
    }
});

test('outbound policy preserves HTTP and HTTPS but never follows redirects or system proxies', () => {
    for (const url of ['http://cms.example.invalid', 'https://cms.example.invalid']) {
        const options = cmsOutbound(url);
        assert(options.httpAgent && options.httpsAgent);
        assert.equal(options.maxRedirects, 0);
        assert.equal(options.proxy, false);
    }
    assert.throws(() => cmsOutbound('file:///tmp/fixture'));
    assert.throws(() => cmsOutbound('https://user:pass@cms.example.invalid'));
});

test('match rejects invalid and oversized input before starting CMS requests', async (t) => {
    const get = t.mock.method(request, 'get', async () => {
        throw new Error('unexpected request');
    });
    assert.equal((await post('/match', matchRequest(201))).status, 400);
    assert.equal((await post('/match/stream', { ...matchRequest(1), sources: [{}] })).status, 400);
    assert.equal((await post('/match', { ...matchRequest(1), extra: 'x'.repeat(600_000) })).status, 413);
    assert.equal(get.mock.callCount(), 0);
});

test('batch and SSE matching bound concurrency and retain per-source results', async (t) => {
    let active = 0;
    let peak = 0;
    let calls = 0;
    t.mock.method(request, 'get', async () => {
        calls++;
        active++;
        peak = Math.max(active, peak);
        await delay(5);
        active--;
        return { code: 1, list: [{ vod_name: 'Fixture', vod_id: 1, vod_pic: '' }] };
    });
    const body = matchRequest(21);
    body.title = 'Fixture batch';
    body.originalTitle = 'Fixture';
    const batch = await matchAll(body);
    assert.equal(batch.results.length, 21);
    assert.deepEqual(
        batch.results.map((result) => result.sourceId),
        body.sources.map((source) => source.id)
    );
    assert.equal(peak, 8);
    assert.equal(calls, 21);
    body.title = 'Fixture SSE';
    const streamed: string[] = [];
    const stream = await matchStream(body, (result) => {
        streamed.push(result.sourceId);
    });
    assert.equal(stream.summary.totalSources, 21);
    assert.equal(new Set(streamed).size, 21);
    assert.equal(peak, 8);
    assert.equal(calls, 42);
    body.title = 'Fixture SSE route';
    const response = await post('/match/stream', body);
    assert.equal(response.status, 200);
    const text = await response.text();
    assert.equal(text.match(/event: match/g)?.length, 21);
    assert.match(text, /event: complete/);
});

test('matching admission limits concurrent batches', async (t) => {
    let unlock!: () => void;
    const gate = new Promise<void>((resolve) => {
        unlock = resolve;
    });
    t.mock.method(request, 'get', async () => {
        await gate;
        return { code: 1, list: [] };
    });
    const batches = Array.from({ length: 3 }, (_, i) => matchAll({ ...matchRequest(1), title: `Concurrent fixture ${i}` }));
    try {
        await assert.rejects(matchAll({ ...matchRequest(1), title: 'Rejected fixture' }), /capacity exceeded/);
    } finally {
        unlock();
        await Promise.allSettled(batches);
    }
    assert.equal((await matchAll({ ...matchRequest(1), title: 'Recovery fixture' })).summary.totalSources, 1);
});

test('cancellation stops queued matching work', async (t) => {
    const controller = new AbortController();
    let calls = 0;
    t.mock.method(request, 'get', async () => {
        calls++;
        if (calls === 1) controller.abort();
        await delay(5);
        return { code: 1, list: [] };
    });
    const body = matchRequest(50);
    body.title = 'Cancellation fixture';
    await assert.rejects(matchStream(body, () => {}, controller.signal));
    assert(calls <= 8);
});

test('retired summary endpoint is unavailable and config exposes only TMDB', async () => {
    const response = await app.request(`${prefix}/config`);
    assert.equal(response.status, 200);
    assert.deepEqual(Object.keys((await response.json()) as object), ['tmdb']);
    assert.equal((await post('/ai/summarize', { title: 'Fixture', content: 'Fixture' })).status, 404);
});
