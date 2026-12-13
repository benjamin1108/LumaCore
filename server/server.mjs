import { createServer } from 'node:http';
import { createCipheriv, createDecipheriv, createHash, randomBytes, randomInt, timingSafeEqual } from 'node:crypto';
import { mkdirSync, existsSync, writeFileSync, readFileSync, renameSync, rmSync } from 'node:fs';
import { join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';

const random = () => randomBytes(18).toString('base64url');
const hash = value => createHash('sha256').update(value).digest();
const ttl = 300_000;
const fields = ['tmdb', 'fanartPersonal', 'fanart', 'omdb', 'api', 'image'];
const providers = ['jyhui', 'bugutv', 'xunlei'];
const keyPattern = /^[A-Za-z0-9_-]{43}$/;
const staticFiles = new Map([['/', 'index.html'], ['/app.js', 'app.js'], ['/style.css', 'style.css']]);
const types = { html: 'text/html', js: 'text/javascript', css: 'text/css' };

class Fault extends Error {
  constructor(status, code) { super(code); this.status = status; }
}
function check(ok, code = 'bad_request') {
  if (!ok) throw new Fault(400, code);
}
function object(value, keys) {
  check(value && typeof value === 'object' && !Array.isArray(value)
    && Object.keys(value).every(key => keys.includes(key)));
}
function string(value, max) {
  check(typeof value === 'string' && value.length <= max && value.trim().length > 0
    && !/[\u0000-\u001f\u007f]/.test(value));
  return value;
}
export function baseUrl(input) {
  check(typeof input === 'string' && /^https:\/\/[a-z0-9.\-]+(?::\d+)?(?:\/[a-zA-Z0-9_-]+)*\/?$/i.test(input)
    && input.length <= 240, 'https_required');
  const url = new URL(input);
  if (!url.pathname.endsWith('/')) url.pathname += '/';
  return url;
}
function mirror(input) {
  let url;
  try { url = baseUrl(input); } catch { throw new Fault(400, 'bad_mirror'); }
  check(url.pathname === '/', 'bad_mirror');
  return url.origin;
}

// The only disk record is an authenticated ciphertext. Never reset a damaged vault.
function vault(folder, key) {
  mkdirSync(folder, { recursive: true, mode: 0o700 });
  const path = join(folder, 'config.enc');
  const aad = Buffer.from('lumacore.config.v1');
  function load() {
    if (!existsSync(path)) return { revision: random(), devices: [], metadata: {}, accounts: {}, qr: {} };
    const data = readFileSync(path);
    const cipher = createDecipheriv('aes-256-gcm', key, data.subarray(0, 12));
    cipher.setAAD(aad);
    cipher.setAuthTag(data.subarray(12, 28));
    return JSON.parse(Buffer.concat([cipher.update(data.subarray(28)), cipher.final()]).toString());
  }
  const state = load();
  return {
    state,
    edit(action) {
      const next = structuredClone(state);
      action(next);
      const iv = randomBytes(12);
      const cipher = createCipheriv('aes-256-gcm', key, iv);
      cipher.setAAD(aad);
      const content = Buffer.concat([cipher.update(JSON.stringify(next), 'utf8'), cipher.final()]);
      const tmp = path + '.' + random();
      try {
        writeFileSync(tmp, Buffer.concat([iv, cipher.getAuthTag(), content]), { mode: 0o600, flag: 'wx', flush: true });
        renameSync(tmp, path);
        for (const key of Object.keys(state)) if (!Object.hasOwn(next, key)) delete state[key];
        Object.assign(state, next);
      } finally { rmSync(tmp, { force: true }); }
    }
  };
}

function changeProfile(next, patch) {
  object(patch, ['revision', 'metadata', 'accounts', 'qr']);
  if (next.revision !== patch.revision) throw new Fault(409, 'changed');
  object(patch.metadata, fields);
  object(patch.accounts, providers);
  object(patch.qr, ['xunlei', 'quark']);
  for (const [key, value] of Object.entries(patch.metadata)) {
    if (value === null) { delete next.metadata[key]; continue; }
    string(value, 4096);
    check(/^[!-~]+$/.test(value), 'bad_key');
    next.metadata[key] = key === 'api' || key === 'image' ? mirror(value) : value;
  }
  if (patch.metadata.tmdb === null) { delete next.metadata.api; delete next.metadata.image; }
  check(next.metadata.tmdb || !(next.metadata.api || next.metadata.image), 'mirror_requires_tmdb');
  for (const [id, account] of Object.entries(patch.accounts)) {
    if (account === null) {
      delete next.accounts[id];
      if (id === 'xunlei') delete next.thunderDevice;
      continue;
    }
    object(account, ['username', 'password']);
    const username = string(account.username, 256).trim();
    const password = string(account.password, 512);
    const old = next.accounts[id];
    if (old?.username !== username || old?.password !== password)
      next.accounts[id] = { username, password, revision: random() };
  }
  for (const [id, enable] of Object.entries(patch.qr)) {
    check(typeof enable === 'boolean');
    next.qr[id] = enable;
  }
  check(Buffer.byteLength(JSON.stringify([next.accounts, next.metadata])) <= 24 * 1024, 'too_large');
  next.revision = random();
}

function summary(state) {
  return { revision: state.revision, keys: Object.keys(state.metadata), accounts: Object.keys(state.accounts),
    qr: state.qr, devices: state.devices.map(({ id, name, since }) => ({
      id, name, since, thunder: id === state.thunderDevice
    })) };
}
function deviceRevision(state, device) {
  return device.id === state.thunderDevice
    ? hash(state.revision + ':' + device.id).subarray(0, 18).toString('base64url') : state.revision;
}
function forDevice(state, device) {
  const accounts = { ...state.accounts };
  if (device.id !== state.thunderDevice) delete accounts.xunlei;
  return { version: 1, revision: deviceRevision(state, device), metadata: state.metadata, accounts, qr: state.qr };
}

async function readBody(req) {
  if (req.headers['content-type']?.split(';')[0].trim() !== 'application/json')
    throw new Fault(415, 'json_required');
  const parts = [];
  let size = 0;
  for await (const part of req) {
    size += part.length;
    if (size > 32 * 1024) throw new Fault(413, 'too_large');
    parts.push(part);
  }
  try { return JSON.parse(Buffer.concat(parts).toString('utf8')); }
  catch { throw new Fault(400, 'bad_json'); }
}

export function createConfigService({ origin, key, adminHash, folder, now = Date.now }) {
  const base = baseUrl(origin);
  if (!keyPattern.test(key) || Buffer.from(key, 'base64url').length !== 32
      || !/^[0-9a-f]{64}$/.test(adminHash)) throw new Error('invalid setup');
  const db = vault(folder, Buffer.from(key, 'base64url'));
  const { state } = db;
  const admin = Buffer.from(adminHash, 'hex');
  const pending = new Map();
  const limits = new Map();
  function limit(id, max, period) {
    const stamp = now();
    let counter = limits.get(id);
    if (!counter || counter.until <= stamp) {
      if (limits.size >= 2048) {
        for (const [k, v] of limits) if (v.until <= stamp) limits.delete(k);
        if (limits.size >= 2048) throw new Fault(429, 'slow_down');
      }
      limits.set(id, counter = { count: 0, until: stamp + period });
    }
    if (++counter.count > max) throw new Fault(429, 'slow_down');
  }
  function dispatch(route, raw, body, ip) {
    for (const [id, p] of pending) if (p.expires <= now()) pending.delete(id);
    if (!keyPattern.test(raw)) throw new Fault(401, 'unauthorized');
    const digest = hash(raw);
    if (route.startsWith('/admin/')) {
      if (!timingSafeEqual(digest, admin)) {
        limit('auth:' + ip, 8, 60_000);
        throw new Fault(401, 'unauthorized');
      }
      if (route === '/admin/save') db.edit(next => changeProfile(next, body));
      else if (route === '/admin/approve') {
        object(body, ['code', 'name', 'thunder']);
        check(typeof body.code === 'string' && /^[0-9]{8}$/.test(body.code));
        check(typeof body.thunder === 'boolean');
        const p = pending.get(body.code);
        if (!p) { limit('wrongCode', 8, 60_000); throw new Fault(404, 'expired_code'); }
        const label = body.name ? string(body.name, 50).trim() : p.name;
        db.edit(next => {
          check(next.devices.length < 32, 'device_limit');
          const device = { id: random(), name: label, since: now(), digest: p.digest };
          if (body.thunder) {
            check(next.accounts.xunlei, 'missing_account');
            check(!next.thunderDevice, 'already_assigned');
            next.thunderDevice = device.id;
          }
          next.devices.push(device);
        });
        pending.delete(body.code);
      } else if (route === '/admin/revoke' || route === '/admin/thunder') {
        object(body, route === '/admin/revoke' ? ['id'] : ['id', 'grant']);
        const target = state.devices.find(d => d.id === body.id);
        if (!target) throw new Fault(404, 'device_gone');
        db.edit(next => {
          if (route === '/admin/revoke') {
            next.devices = next.devices.filter(d => d.id !== target.id);
            if (next.thunderDevice === target.id) delete next.thunderDevice;
          } else {
            check(next.accounts.xunlei, 'missing_account');
            check(!next.thunderDevice || next.thunderDevice === target.id, 'already_assigned');
            check(typeof body.grant === 'boolean');
            if (body.grant) next.thunderDevice = target.id;
            else delete next.thunderDevice;
          }
        });
      } else if (route !== '/admin/status') throw new Fault(404, 'not_found');
      return [200, summary(state)];
    }
    // The TV generates its own random secret. Only the hash is ever stored here.
    if (timingSafeEqual(digest, admin)) throw new Fault(403, 'wrong_role');
    const fingerprint = digest.toString('hex');
    const device = state.devices.find(d => d.digest === fingerprint);
    if (route === '/v1/pair') {
      limit('pair:' + ip, 12, 60_000);
      object(body, ['name']);
      const name = string(body.name, 50);
      if (device) throw new Fault(409, 'already_paired');
      for (const [code, p] of pending)
        if (p.digest === fingerprint) return [200, { code, ttl: Math.ceil((p.expires - now()) / 1000) }];
      if (pending.size >= 256) throw new Fault(429, 'slow_down');
      let code;
      do { code = String(randomInt(100_000_000)).padStart(8, '0'); } while (pending.has(code));
      pending.set(code, { digest: fingerprint, name, expires: now() + ttl });
      return [200, { code, ttl: ttl / 1000 }];
    }
    if (route === '/v1/sync') {
      limit('sync:' + ip, 180, 60_000);
      object(body, ['revision']);
      if (!device) {
        if ([...pending.values()].some(p => p.digest === fingerprint)) return [202, { pending: true }];
        throw new Fault(401, 'unpaired');
      }
      return body.revision === deviceRevision(state, device) ? [204] : [200, forDevice(state, device)];
    }
    if (route === '/v1/leave') {
      if (device) db.edit(next => {
        next.devices = next.devices.filter(d => d.id !== device.id);
        if (next.thunderDevice === device.id) delete next.thunderDevice;
      });
      for (const [code, p] of pending) if (p.digest === fingerprint) pending.delete(code);
      return [204];
    }
    throw new Fault(404, 'not_found');
  }

  const files = new Map([...staticFiles].map(([route, name]) => [route, {
    mime: types[name.split('.').pop()] + '; charset=utf-8', body: readFileSync(new URL('./public/' + name, import.meta.url))
  }]));
  // Bind to a local reverse proxy. The proxy overwrites Host, X-Forwarded-Proto and X-Real-IP.
  const server = createServer(async (req, res) => {
    res.setHeader('Cache-Control', 'no-store');
    res.setHeader('Referrer-Policy', 'no-referrer');
    res.setHeader('X-Content-Type-Options', 'nosniff');
    res.setHeader('X-Frame-Options', 'DENY');
    res.setHeader('Content-Security-Policy', "default-src 'none'; script-src 'self'; style-src 'self'; connect-src 'self'; img-src 'self'; base-uri 'none'; frame-ancestors 'none'; form-action 'none'");
    res.setHeader('Content-Type', 'application/json; charset=utf-8');
    try {
      if (req.headers.host?.toLowerCase() !== base.host || req.headers['x-forwarded-proto'] !== 'https'
        || (req.headers.origin && req.headers.origin !== base.origin)) throw new Fault(403, 'bad_origin');
      const file = files.get(req.url);
      if (req.method === 'GET' && file) {
        res.setHeader('Content-Type', file.mime);
        res.end(file.body);
        return;
      }
      if (req.method !== 'POST') throw new Fault(404, 'not_found');
      const auth = req.headers.authorization?.match(/^Bearer ([\w-]{43})$/);
      if (!auth) throw new Fault(401, 'unauthorized');
      const ip = (req.headers['x-real-ip'] || req.socket.remoteAddress || '').slice(0, 64);
      const [status, result] = dispatch(req.url, auth[1], await readBody(req), ip);
      res.statusCode = status;
      res.end(result ? JSON.stringify(result) : undefined);
    } catch (e) {
      res.statusCode = e instanceof Fault ? e.status : 500;
      res.end(JSON.stringify({ error: e instanceof Fault ? e.message : 'server_error' }));
    }
  });
  server.requestTimeout = 15_000;
  server.headersTimeout = 10_000;
  return server;
}

if (process.argv[1] && resolve(process.argv[1]) === fileURLToPath(import.meta.url)) {
  const env = process.env;
  try {
    const app = createConfigService({ origin: env.LUMA_ORIGIN, key: env.LUMA_KEY,
      adminHash: env.LUMA_ADMIN_SHA256, folder: env.LUMA_DATA || './data' });
    app.on('error', () => { console.error('流光配置服务无法监听，请检查端口。'); process.exitCode = 1; });
    const port = Number(env.LUMA_PORT || '8787');
    if (!Number.isSafeInteger(port) || port < 1 || port > 65535) throw new Error('invalid port');
    app.listen(port, env.LUMA_BIND || '127.0.0.1', () => console.log('流光配置服务已启动。'));
  } catch {
    console.error('无法启动。检查 HTTPS 地址、初始化参数、数据权限和加密密钥。');
    process.exitCode = 1;
  }
}
