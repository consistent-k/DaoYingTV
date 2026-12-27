/* global createPhoneSession, phonePairProof, document, setInterval */
'use strict';

const $ = (id) => document.getElementById(id);
const session = createPhoneSession('dy-phone-search-token');
const disconnected = '电视配对已断开，请在电视重新打开手机扫码搜索。';
let pending = false,
    polling = false,
    failures = 0,
    finished = false;

function message(text, bad = false) {
    $('message').textContent = text;
    $('message').className = bad ? 'bad' : '';
}
function pairPage(error) {
    session.clear();
    $('pair').hidden = false;
    $('search').hidden = true;
    message(error, true);
}
function showSearch() {
    failures = 0;
    $('pair').hidden = true;
    $('search').hidden = false;
    message('已连接电视，请输入搜索关键词');
}
async function pair(proof) {
    if (pending || finished) return;
    pending = true;
    try {
        await session.pair(proof);
        showSearch();
    } catch (e) {
        pairPage(e.status ? '配对失败，请核对电视当前地址和最新配对码。' : disconnected);
    } finally {
        pending = false;
    }
}
async function reconnect() {
    pending = true;
    try {
        await session.request('/api/session');
        showSearch();
    } catch (_) {
        pairPage(disconnected);
    } finally {
        pending = false;
    }
}
async function submit() {
    if (pending || finished) return;
    const query = $('query').value.trim();
    if (!query || query.length > 120) {
        message('请输入 1～120 个字符的搜索词。', true);
        return;
    }
    pending = true;
    $('submit').disabled = true;
    try {
        const result = await session.request('/api/search', { query });
        if (!result.submitted) throw new Error('提交未确认');
        finished = true;
        session.clear();
        $('search').hidden = $('pair').hidden = true;
        message('搜索词已提交，请查看电视。需要再次搜索时，请在电视重新打开扫码页。');
    } catch (e) {
        if (e.status === 401 || e.status === 404) pairPage(disconnected);
        else message(e.status ? e.message : '未能确认搜索是否已提交。请查看电视，必要时重新扫码。', true);
    } finally {
        pending = false;
        $('submit').disabled = false;
    }
}
$('pair-form').addEventListener('submit', (event) => {
    event.preventDefault();
    pair($('pin').value.trim());
    $('pin').value = '';
});
$('search-form').addEventListener('submit', (event) => {
    event.preventDefault();
    submit();
});
const qr = phonePairProof();
if (qr) pair(qr);
else if (session.key) reconnect();
setInterval(async () => {
    if (finished || !session.key || pending || polling || document.hidden) return;
    const checkingKey = session.key;
    polling = true;
    try {
        await session.request('/api/session');
        if (session.key === checkingKey) failures = 0;
    } catch (e) {
        if (session.key === checkingKey && !pending && (e.status === 401 || ++failures >= 2)) pairPage(disconnected);
    } finally {
        polling = false;
    }
}, 4000);
