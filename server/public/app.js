'use strict';
const el = id => document.getElementById(id);
const node = (tag, text, css) => {
  const n = document.createElement(tag);
  if (text) n.textContent = text;
  if (css) n.className = css;
  return n;
};
const errors = {
  unauthorized: '管理密钥不正确', bad_mirror: '镜像请填写 HTTPS 主机地址，不带路径',
  mirror_requires_tmdb: '请同时设置 TMDB 密钥', bad_key: '密钥不能包含空格或中文字符',
  expired_code: '配对码已失效或输入有误，请核对电视', device_limit: '设备数已达上限，请先撤销旧设备',
  already_assigned: '请先关闭另一台电视的迅雷密码授权', missing_account: '请先保存迅雷账号',
  changed: '配置已在其他页面更新，请刷新后重新填写', device_gone: '设备已解除配对，请刷新页面',
  bad_request: '请检查输入内容和长度', slow_down: '请求过于频繁，请稍后再试',
  too_large: '配置内容过长，请检查密钥', incomplete: '请输入完整的账号和密码',
  bad_code: '请输入电视上显示的八位数字'
};
let token = '', revision = '', busy = false, toast, logout;
const fields = [];
function note(message, error = false) {
  clearTimeout(toast);
  el('notice').textContent = message;
  el('notice').className = error ? 'error' : '';
  el('notice').hidden = false;
  toast = setTimeout(() => { el('notice').hidden = true; }, 5200);
}
function lock() {
  clearTimeout(logout);
  token = revision = '';
  el('profile').reset();
  el('pair').reset();
  el('login').reset();
  el('devices').replaceChildren();
  el('dashboard').hidden = el('exit').hidden = true;
  el('auth').hidden = false;
}
function touch() {
  clearTimeout(logout);
  if (token) logout = setTimeout(lock, 15 * 60_000);
}
window.addEventListener('pagehide', lock);
document.addEventListener('input', touch);
el('exit').onclick = lock;
el('copy').textContent = new URL('./', location.href).href;
el('copy').onclick = async () => {
  try { await navigator.clipboard.writeText(el('copy').textContent); note('服务器地址已复制'); }
  catch { note('请手动复制服务器地址'); }
};
async function run(action) {
  if (busy) return;
  busy = true;
  const buttons = Array.from(document.querySelectorAll('button:not(#exit)'));
  buttons.forEach(b => { b.disabled = true; });
  try { await action(); }
  catch (e) {
    if (e.message === 'unauthorized') lock();
    note(errors[e.message] || '操作未确认，请检查连接后刷新', true);
  } finally {
    buttons.forEach(b => { b.disabled = false; });
    busy = false;
  }
}
async function api(path, body = {}) {
  touch();
  const current = token;
  const response = await fetch('./admin/' + path, {
    method: 'POST', credentials: 'omit', redirect: 'error', cache: 'no-store',
    headers: { Authorization: 'Bearer ' + current, 'Content-Type': 'application/json' },
    body: JSON.stringify(body), signal: AbortSignal.timeout(15000)
  });
  const data = await response.json();
  if (current !== token) throw Error('unauthorized');
  if (!response.ok) throw Error(data.error);
  return data;
}
function button(label, action, css = 'sub') {
  const b = node('button', label, css);
  b.type = 'button';
  b.onclick = action;
  return b;
}
function createField(group, key, title, account = false) {
  const item = node('div', '', account ? 'cred' : '');
  const head = node('div', '', 'itemHead');
  const label = node('label', title);
  label.htmlFor = 'input-' + key;
  const clear = button('撤下', () => {
    field.removed = !field.removed;
    clear.textContent = field.removed ? '撤销移除' : '撤下';
    inputs.forEach(i => { i.disabled = field.removed; });
  }, 'remove');
  head.append(label, clear);
  item.append(head);
  const inputs = [];
  const field = { key, account, inputs, clear, removed: false };
  const row = account ? node('div', '', 'grid') : item;
  if (account) item.append(row);
  for (const type of account ? ['text', 'password'] : [group === 'hosts' ? 'url' : 'password']) {
    const i = node('input');
    i.type = type;
    i.id = label.htmlFor + (inputs.length ? '-password' : '');
    i.maxLength = account ? (inputs.length ? 512 : 256) : type === 'url' ? 240 : 4096;
    i.autocomplete = type === 'password' ? 'new-password' : 'off';
    i.spellcheck = false;
    if (account) {
      const name = node('label', inputs.length ? '密码' : '账号');
      name.append(i);
      row.append(name);
    } else row.append(i);
    inputs.push(i);
  }
  fields.push(field);
  el(group).append(item);
}
createField('keys', 'tmdb', 'TMDB API 密钥或读取令牌');
createField('keys', 'omdb', 'OMDb API 密钥');
createField('keys', 'fanart', 'Fanart.tv 项目密钥');
createField('keys', 'fanartPersonal', 'Fanart.tv 个人密钥');
createField('hosts', 'api', '资料镜像');
createField('hosts', 'image', '图片镜像');
createField('sites', 'jyhui', '极影会', true);
createField('sites', 'bugutv', '布谷 TV', true);
createField('cloud', 'xunlei', '迅雷', true);
function render(data, reset = true) {
  if (reset) {
    revision = data.revision;
    for (const field of fields) {
      const stored = (field.account ? data.accounts : data.keys).includes(field.key);
      field.clear.hidden = !stored;
      field.clear.textContent = '撤下';
      field.removed = false;
      for (const i of field.inputs) {
        i.disabled = false;
        i.value = '';
        i.placeholder = stored ? '已保存，留空保留' : i.type === 'url' ? 'https://…' : '未设置';
      }
    }
    for (const k of ['xunlei', 'quark']) el(k).checked = !!data.qr[k];
  }
  const canAssign = data.accounts.includes('xunlei') && !data.devices.some(d => d.thunder);
  el('assignment').hidden = !canAssign;
  el('grant').checked = false;
  el('count').textContent = String(data.devices.length);
  const list = el('devices');
  list.replaceChildren();
  if (!data.devices.length) list.append(node('p', '暂无配对电视'));
  for (const d of data.devices) {
    const card = node('div', '', 'device');
    const actions = node('div', '', 'actions');
    const change = (path, message) => run(async () => {
      if (!confirm(message)) return;
      const result = await api(path, path === 'thunder' ? { id: d.id, grant: !d.thunder } : { id: d.id });
      render(result, false);
      note('设备授权已更新');
    });
    if (d.thunder || canAssign) actions.append(button(d.thunder ? '停止下发迅雷密码' : '授权迅雷密码',
      () => change('thunder', d.thunder ? '停止向这台电视发送迅雷密码？' : '确认仅向「' + d.name + '」发送迅雷密码？')));
    actions.append(button('撤销配对', () => change('revoke', '停止向「' + d.name + '」发送配置？电视已有设置会保留。'), 'remove'));
    card.append(node('strong', d.name), node('p', new Date(d.since).toLocaleDateString() + ' 配对'), actions);
    list.append(card);
  }
}
function submit(id, action) {
  el(id).onsubmit = e => { e.preventDefault(); run(action); };
}
submit('login', async () => {
  token = el('admin').value.trim();
  el('admin').value = '';
  if (!/^[\w-]{43}$/.test(token)) throw Error('unauthorized');
  render(await api('status'));
  el('auth').hidden = true;
  el('exit').hidden = el('dashboard').hidden = false;
});
submit('pair', async () => {
  const code = el('code').value.replace(/\s/g, '');
  if (!/^\d{8}$/.test(code)) throw Error('bad_code');
  render(await api('approve', { code, name: el('deviceName').value.trim(), thunder: el('grant').checked }), false);
  el('pair').reset();
  note('已授权，电视将自动同步');
});
submit('profile', async () => {
  const metadata = {}, accounts = {}, qr = { xunlei: el('xunlei').checked, quark: el('quark').checked };
  for (const { key, account, inputs, removed } of fields) {
    if (removed) { (account ? accounts : metadata)[key] = null; continue; }
    const [value, password] = inputs.map(i => i.value);
    if (!value.trim() && !password) continue;
    if (!account) metadata[key] = value.trim();
    else {
      if (!value.trim() || !password) throw Error('incomplete');
      accounts[key] = { username: value.trim(), password };
    }
  }
  if (fields.some(f => f.removed) && !confirm('撤下的项目将从服务器删除，已同步到电视的设置会保留。继续保存？')) return;
  render(await api('save', { revision, metadata, accounts, qr }));
  note('已保存，可在电视上选择「立即同步」');
});
