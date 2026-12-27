/* global AbortController, URLSearchParams, clearTimeout, fetch, history, location, sessionStorage, setTimeout */
'use strict';

globalThis.createPhoneSession = (storageKey) => {
    let key = '';
    try {
        key = sessionStorage.getItem(storageKey) || '';
    } catch (_) {
        // Pairing still works in memory when browser storage is blocked.
    }
    async function request(path, body) {
        const headers = {};
        if (key) headers.Authorization = 'Bearer ' + key;
        if (body !== undefined) headers['Content-Type'] = 'application/json';
        const controller = new AbortController(),
            timer = setTimeout(() => controller.abort(), 8000);
        let response, json;
        try {
            response = await fetch(path, {
                method: body === undefined ? 'GET' : 'POST',
                headers,
                body: body === undefined ? undefined : JSON.stringify(body),
                cache: 'no-store',
                credentials: 'omit',
                redirect: 'error',
                signal: controller.signal
            });
            json = await response.json();
        } finally {
            clearTimeout(timer);
        }
        if (!response.ok) {
            const error = new Error(json.error || '请求未完成');
            error.status = response.status;
            throw error;
        }
        return json;
    }
    async function pair(proof) {
        key = (await request('/api/pair', { proof })).token;
        try {
            sessionStorage.setItem(storageKey, key);
        } catch (_) {
            // Pairing still works in memory when browser storage is blocked.
        }
    }
    function clear() {
        key = '';
        try {
            sessionStorage.removeItem(storageKey);
        } catch (_) {
            // Pairing still works in memory when browser storage is blocked.
        }
    }
    return {
        get key() {
            return key;
        },
        request,
        pair,
        clear
    };
};

globalThis.phonePairProof = () => {
    const qr = new URLSearchParams(location.hash.slice(1)).get('pair');
    if (location.hash) history.replaceState(null, '', location.pathname);
    return qr;
};
