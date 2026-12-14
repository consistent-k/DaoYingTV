/* global AbortController, FileReader, URLSearchParams, clearTimeout, document, fetch, history, location, sessionStorage, setInterval, setTimeout, window */
'use strict';
const $ = (id) => document.getElementById(id);
const tabs = [
    ['sources', '视频源'],
    ['service', '倒映TV 服务'],
    ['playback', '播放偏好'],
    ['appearance', '外观'],
    ['about', '关于']
];
let key = '',
    state = null,
    tab = 'sources',
    saving = false,
    polling = false,
    failures = 0,
    filter = '';
const disconnected = '电视配对已断开。请在电视重新打开扫码页；地址不变可在此填新配对码，地址变了就重新扫码。';
try {
    key = sessionStorage.getItem('dy-phone-token') || '';
} catch (_) {
    // Pairing still works in memory when browser storage is blocked.
}
function node(tag, text, cls) {
    const e = document.createElement(tag);
    if (text !== undefined) e.textContent = text;
    if (cls) e.className = cls;
    return e;
}
function message(text, bad = false) {
    $('message').textContent = text;
    $('message').className = bad ? 'bad' : '';
}
async function api(path, body) {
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
function pairPage(error) {
    key = '';
    state = null;
    try {
        sessionStorage.removeItem('dy-phone-token');
    } catch (_) {
        // Pairing still works in memory when browser storage is blocked.
    }
    $('pair').hidden = false;
    $('panel').hidden = $('tabs').hidden = $('reload').hidden = $('save-hint').hidden = true;
    if (error) message(error, true);
}
async function load(background = false) {
    try {
        const wasConnecting = !!state?.service.connecting;
        const next = await api('/api/settings');
        failures = 0;
        if (background && $('source-import')?.open) return;
        state = next;
        render();
        if (wasConnecting && !state.service.connecting) {
            const s = state.service;
            if (s.needsPassword) message('请验证站点密码，验证成功后才会保存服务地址。');
            else if (s.error) message(s.error, true);
            else if (s.connected) message('服务已连接，地址已保存到电视。');
        }
    } catch (e) {
        if (e.status === 401 || ++failures >= 3) pairPage(disconnected);
        else message('暂时连不上电视。请检查 Wi‑Fi，或按刷新重试。', true);
    }
}
async function pair(proof) {
    if (saving) return;
    saving = true;
    try {
        key = (await api('/api/pair', { proof })).token;
        try {
            sessionStorage.setItem('dy-phone-token', key);
        } catch (_) {
            // Pairing still works in memory when browser storage is blocked.
        }
        message('已连接电视');
        await load();
    } catch (e) {
        pairPage(e.status ? '配对失败，请核对电视当前地址和最新配对码。' : disconnected);
    } finally {
        saving = false;
    }
}
function importResult(text, bad = false) {
    const status = $('import-result');
    if (!status) return message(text, bad);
    status.textContent = text;
    status.className = bad ? 'bad' : '';
}
async function save(action, fields = {}, prompt) {
    if (saving || (prompt && !window.confirm(prompt))) return;
    saving = true;
    const importing = action === 'importJson';
    if (importing) importResult('正在保存到电视…');
    try {
        state = await api('/api/action', { action, ...fields });
        render();
        const info = ['importJson', 'importUrl', 'subscribe', 'refreshSubscription'].includes(action) && state.sourceFeedback;
        if (importing) {
            importResult(info || '已保存到电视。');
        } else if (action === 'connect' || action === 'login') {
            const s = state.service;
            if (s.connecting) message('电视正在连接，验证成功后才保存地址。');
            else if (s.needsPassword) message('请验证站点密码，验证成功后才保存地址。');
            else if (s.error) message(s.error, true);
            else if (s.connected) message('服务已连接，地址已保存到电视。');
        } else if (['scanSources', 'scanSource', 'cancelScan'].includes(action)) {
            message(action === 'cancelScan' ? '已取消检测。' : '已开始检测。');
        } else {
            message(info || (['importUrl', 'subscribe', 'refreshSubscription'].includes(action) ? '已提交，正在等待电视处理。' : '已保存到电视。'));
        }
    } catch (e) {
        if (e.status === 401) pairPage(disconnected);
        else (importing ? importResult : message)(e.status ? e.message : '无法保存。请确认电视和手机仍连在同一网络。', true);
    } finally {
        saving = false;
    }
}
function button(label, run, cls = '', disabled = false) {
    const b = node('button', label, cls);
    b.type = 'button';
    b.disabled = disabled;
    b.addEventListener('click', run);
    return b;
}
function field(form, title, { name, value = '', placeholder = '', type = 'text', required = false, max } = {}) {
    const label = node('label', title);
    const input = node(type === 'textarea' ? 'textarea' : 'input');
    input.name = name || '';
    input.value = value;
    input.placeholder = placeholder;
    if (type !== 'textarea') input.type = type;
    input.required = required;
    if (max) input.maxLength = max;
    if (type === 'url') {
        input.autocapitalize = 'none';
        input.spellcheck = false;
    }
    label.append(input);
    form.append(label);
    return input;
}
function card(title, description) {
    const box = node('div', undefined, 'card');
    box.append(node('h2', title));
    if (description) box.append(node('p', description));
    return box;
}
function formAt(box, submit, action) {
    const form = node('form');
    const b = node('button', submit, 'primary');
    b.type = 'submit';
    form.addEventListener('submit', (event) => {
        event.preventDefault();
        action();
    });
    box.append(form);
    return [form, b];
}
function entry(title, description) {
    const box = node('details', undefined, 'item'),
        top = node('summary', title);
    if (description) top.append(node('small', description));
    box.append(top);
    return box;
}
function sourceEditor(box, source) {
    const [form, b] = formAt(box, source ? '保存视频源' : '保存新视频源', () => save('saveSource', { id: source?.id || '', name: name.value, address: url.value }));
    const name = field(form, '名称', { value: source?.name || '', max: 96 });
    const url = field(form, '地址', { type: 'url', required: !source, max: 4096, placeholder: source ? '留空则不修改已有地址' : 'https://…' });
    form.append(b);
}
function sources(panel) {
    const tools = card('视频源', state.scan ? '检测进度：' + state.scan.completed + ' / ' + state.scan.total : state.sourceFeedback || '与电视上的顺序和启用状态同步。');
    const actions = node('div', undefined, 'row');
    actions.append(
        button(state.scan ? '取消检测' : '检测启用源', () => save(state.scan ? 'cancelScan' : 'scanSources'), '', !state.scan && !state.sources.some((s) => s.enabled)),
        button('按接口延迟排序', () => save('sortSources'), '', !state.canSort)
    );
    tools.append(actions);
    panel.append(tools);
    const add = entry('添加视频源');
    sourceEditor(add, null);
    panel.append(add);
    const importBox = entry('一次性导入', '从手机选 JSON 文件、粘贴 JSON，或填写链接');
    importBox.id = 'source-import';
    const result = node('p');
    result.id = 'import-result';
    result.setAttribute('role', 'status');
    let selectedJson = '';
    const [upload, submitFile] = formAt(importBox, '导入选中的文件', () => {
        if (selectedJson) save('importJson', { json: selectedJson });
    });
    const file = field(upload, '从手机选择 JSON 文件', { type: 'file' });
    file.accept = '.json,application/json';
    submitFile.disabled = true;
    const fileStatus = node('p');
    fileStatus.setAttribute('role', 'status');
    upload.append(fileStatus, submitFile, result);
    file.addEventListener('change', () => {
        const selected = file.files?.[0];
        if (!selected) return;
        file.disabled = submitFile.disabled = true;
        selectedJson = '';
        importResult('');
        fileStatus.className = '';
        fileStatus.textContent = '正在读取「' + selected.name + '」…';
        const fail = (text) => {
            file.value = '';
            file.disabled = false;
            fileStatus.className = 'bad';
            fileStatus.textContent = text;
        };
        if (selected.size > 1000000) return fail('视频源文件最多 1 MB。');
        const reader = new FileReader();
        const timer = setTimeout(() => reader.abort(), 10000);
        reader.addEventListener('loadend', () => clearTimeout(timer), { once: true });
        reader.addEventListener('error', () => fail('读不到文件，请先下载到手机，再重新选择。'));
        reader.addEventListener('abort', () => fail('读取超时，请先把文件下载到手机，再重新选择。'));
        reader.addEventListener('load', () => {
            if (typeof reader.result !== 'string' || !reader.result.trim()) return fail('文件内容为空，请重新选择。');
            selectedJson = reader.result;
            file.disabled = submitFile.disabled = false;
            fileStatus.textContent = '已读取「' + selected.name + '」，请点「导入选中的文件」。';
        });
        try {
            reader.readAsText(selected, 'UTF-8');
        } catch (_) {
            clearTimeout(timer);
            fail('读不到文件，请先下载到手机，再重新选择。');
        }
    });
    const [f1, b1] = formAt(importBox, '合并粘贴的 JSON', () => save('importJson', { json: j.value }));
    const j = field(f1, '粘贴视频源 JSON', { type: 'textarea', required: true, max: 1000000 });
    f1.append(b1);
    const [f2, b2] = formAt(importBox, '从链接导入', () => save('importUrl', { address: link.value }));
    const link = field(f2, 'JSON 链接', { type: 'url', required: true, max: 4096 });
    f2.append(b2);
    panel.append(importBox);
    const subs = entry('远程订阅', state.subscriptions.length + ' 个');
    const [sf, sb] = formAt(subs, '添加订阅', () => save('subscribe', { name: subName.value, address: subUrl.value }));
    const subName = field(sf, '订阅名称', { max: 96 });
    const subUrl = field(sf, '订阅地址', { type: 'url', required: true, max: 4096 });
    sf.append(sb);
    for (const sub of state.subscriptions) {
        const box = entry(sub.name, sub.host),
            row = node('div', undefined, 'row');
        row.append(
            button('刷新', () => save('refreshSubscription', { id: sub.id })),
            button('移除订阅', () => save('removeSubscription', { id: sub.id }, '移除订阅和它带来的视频源？'), 'danger')
        );
        box.append(row);
        subs.append(box);
    }
    panel.append(subs);
    const list = node('div', undefined, 'items');
    const find = field(panel, '筛选视频源', { value: filter, placeholder: '名称或域名' });
    function rows() {
        list.replaceChildren();
        state.sources.forEach((source, i) => {
            if (filter && !(source.name + ' ' + source.host).toLowerCase().includes(filter.toLowerCase())) return;
            const meta = [source.host, source.selected ? '当前' : '', source.enabled ? '' : '已停用', source.health].filter(Boolean);
            const box = entry(i + 1 + '. ' + source.name, meta.join(' · ')),
                controls = node('div', undefined, 'row');
            const forId = { id: source.id };
            controls.append(
                button('设为当前', () => save('selectSource', forId), '', !source.enabled || source.selected),
                button(source.enabled ? '停用' : '启用', () => save('toggleSource', forId)),
                button('检测', () => save('scanSource', forId), '', !!state.scan),
                button('上移', () => save('moveSource', { ...forId, direction: -1 }), '', i === 0),
                button('下移', () => save('moveSource', { ...forId, direction: 1 }), '', i === state.sources.length - 1)
            );
            if (!source.subscribed) controls.append(button('移除', () => save('removeSource', forId, '移除这个视频源？'), 'danger'));
            box.append(controls);
            if (!source.subscribed) sourceEditor(box, source);
            list.append(box);
        });
    }
    find.addEventListener('input', () => {
        filter = find.value.trim();
        rows();
    });
    rows();
    panel.append(list);
}
function service(panel) {
    const s = state.service,
        box = card('倒映TV 服务', s.connecting ? '正在连接…' : s.connected ? '已连接' : '未连接。无需连接也能使用 CMS。');
    const aiStatus = !s.connected ? '未连接服务' : s.ai == null ? '未报告状态，可手动尝试' : s.ai ? '已启用' : '未启用';
    box.append(node('p', 'TMDB：' + (s.tmdb ? '已启用' : '未启用') + ' · AI 总结：' + aiStatus));
    if (s.savedAddress) box.append(node('p', '电视已保存的地址：' + s.savedAddress));
    if (s.needsPassword) box.append(node('p', '这个服务需要站点密码，验证成功后才保存地址。'));
    if (s.error) box.append(node('p', s.error, 'bad'));
    const [f, b] = formAt(box, '连接并保存', () => save('connect', { address: url.value }));
    const url = field(f, '服务地址', { value: s.address, type: 'url', required: true, max: 4096 });
    b.disabled = s.connecting;
    f.append(b);
    if (s.needsPassword && s.address) {
        const auth = card('验证站点密码', '只在可信 Wi‑Fi 上输入。手机和电视之间使用 HTTP，密码不加密，不保存或回显。');
        auth.append(node('p', '登录地址：' + s.address));
        const [login, submit] = formAt(auth, '验证并连接', () => {
            const password = pass.value;
            pass.value = '';
            save('login', { address: s.address, password });
        });
        login.setAttribute('autocomplete', 'off');
        const pass = field(login, '站点密码', { type: 'password', required: true, max: 256 });
        pass.setAttribute('autocomplete', 'off');
        pass.autocapitalize = 'none';
        pass.spellcheck = false;
        submit.disabled = s.connecting;
        login.append(submit);
        box.append(auth);
    }
    if (s.connected || s.address) box.append(button('断开服务', () => save('disconnect', {}, '断开服务？视频源和观看记录仍保留在电视。'), 'danger'));
    panel.append(box);
}
function playback(panel) {
    const p = state.playback,
        box = card('播放偏好');
    const [f, b] = formAt(box, '保存播放偏好', () => save('playback', { autoplay: autoplay.checked, autoNext: next.checked, rate: Number(speed.value) }));
    function check(title, on) {
        const label = node('label'),
            x = node('input');
        x.type = 'checkbox';
        x.checked = on;
        label.append(x, document.createTextNode(title));
        f.append(label);
        return x;
    }
    const autoplay = check('进入播放页后自动播放', p.autoplay),
        next = check('自动播放下一集', p.autoNext);
    const label = node('label', '默认倍速'),
        speed = node('select');
    for (const rate of [0.5, 1, 1.25, 1.5, 2]) {
        const o = node('option', rate + '×');
        o.value = rate;
        o.selected = p.rate === rate;
        speed.append(o);
    }
    label.append(speed);
    f.append(label, b);
    panel.append(box);
}
function appearance(panel) {
    const box = card('外观', '点选即保存到电视；手机设置页保持深色。'),
        row = node('div', undefined, 'row');
    row.append(
        button('浅色', () => save('appearance', { dark: false }), state.appearance.dark ? '' : 'primary'),
        button('深色', () => save('appearance', { dark: true }), state.appearance.dark ? 'primary' : '')
    );
    box.append(row);
    panel.append(box);
}
function about(panel) {
    const box = card('关于倒映TV', '版本 ' + state.about.version);
    const repo = node('a', '开源仓库和发布说明');
    repo.href = state.about.repository;
    repo.target = '_blank';
    repo.rel = 'noreferrer';
    box.append(repo, node('p', '倒映TV 是播放器，不提供视频内容。请仅添加你有权访问的来源。'), node('p', '这个设置网页只在电视扫码页开启期间有效。'));
    panel.append(box);
}
function render() {
    $('pair').hidden = true;
    $('panel').hidden = $('tabs').hidden = $('reload').hidden = $('save-hint').hidden = false;
    $('tabs').replaceChildren(
        ...tabs.map(([id, label]) => {
            const b = button(label, () => {
                tab = id;
                render();
            });
            b.setAttribute('aria-pressed', String(tab === id));
            return b;
        })
    );
    const importOpen = $('source-import')?.open;
    $('panel').replaceChildren();
    ({ sources, service, playback, appearance, about })[tab]($('panel'));
    if (tab === 'sources' && importOpen) $('source-import').open = true;
}
$('reload').addEventListener('click', () => load());
$('pair-form').addEventListener('submit', (e) => {
    e.preventDefault();
    pair($('pin').value.trim());
    $('pin').value = '';
});
const qr = new URLSearchParams(location.hash.slice(1)).get('pair');
if (location.hash) history.replaceState(null, '', location.pathname);
if (qr) pair(qr);
else if (key) load();
setInterval(async () => {
    if (!key || !state || saving || polling || document.hidden) return;
    const checkingKey = key;
    polling = true;
    try {
        await api('/api/session');
        if (key !== checkingKey) return;
        failures = 0;
        if (!$('source-import')?.open && !['INPUT', 'TEXTAREA', 'SELECT'].includes(document.activeElement?.tagName) && (state.scan || state.service.connecting || state.sourceBusy)) await load(true);
    } catch (e) {
        if (key === checkingKey && (e.status === 401 || ++failures >= 2)) pairPage(disconnected);
    } finally {
        polling = false;
    }
}, 4000);
