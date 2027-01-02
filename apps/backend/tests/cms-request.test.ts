import assert from 'node:assert/strict';
import { test, mock } from 'node:test';

import axios from 'axios';
import type { AxiosRequestConfig } from 'axios';

// No outbound network: intercept the client at construction and inspect its options.
let options: AxiosRequestConfig | undefined;
let lastSignal: AbortSignal | undefined;
let hits = 0;
let release!: () => void;
const gate = new Promise<void>((resolve) => {
    release = resolve;
});
mock.method(axios, 'create', (config: AxiosRequestConfig) => {
    options = config;
    return {
        get: async (_url: string, request: AxiosRequestConfig) => {
            hits++;
            lastSignal = request.signal as AbortSignal;
            await gate;
            return { data: { code: 1 } };
        }
    };
});
const { default: request } = await import('../src/utils/cms/request');

test('CMS client bounds response size, deadline and simultaneous requests', async () => {
    assert.equal(options?.timeout, 12_000);
    assert.equal(options?.maxContentLength, 4 * 1024 * 1024);
    const controller = new AbortController();
    const requests = Array.from({ length: 32 }, () => request.get('https://cms.example.invalid', { signal: controller.signal }));
    try {
        assert.equal(hits, 32);
        await assert.rejects(request.get('https://cms.example.invalid'), /capacity exceeded/);
        assert(lastSignal && !lastSignal.aborted);
        controller.abort();
        assert(lastSignal.aborted);
    } finally {
        release();
        await Promise.allSettled(requests);
    }
    await request.get('https://cms.example.invalid');
    assert.equal(hits, 33);
});
