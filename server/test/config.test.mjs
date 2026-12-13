import { test } from 'node:test';
import assert from 'node:assert/strict';
import { createHash, randomBytes } from 'node:crypto';
import { readFileSync, mkdtempSync, rmSync, writeFileSync } from 'node:fs';
import { request } from 'node:http';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { once } from 'node:events';
import { createConfigService, baseUrl } from '../server.mjs';

const secret = () => randomBytes(32).toString('base64url');
const host = 'test.example';
const origin = 'https://' + host;

async function fixture(t) {
  const folder = mkdtempSync(join(tmpdir(), 'luma-config-'));
  const admin = secret();
  let clock = Date.now(), server;
  const opts = { origin, key: secret(), folder, now: () => clock,
    adminHash: createHash('sha256').update(admin).digest('hex') };
  async function start() {
    server = createConfigService(opts);
    server.listen(0, '127.0.0.1');
    await once(server, 'listening');
  }
  async function stop() {
    if (server.listening) await new Promise(resolve => server.close(resolve));
  }
  t.after(async () => { await stop(); rmSync(folder, { recursive: true, force: true }); });
  await start();
  async function call(route, credential, body = {}, status = 200, extra = {}) {
    const method = credential ? 'POST' : 'GET';
    const headers = { Host: host, 'X-Forwarded-Proto': 'https', 'Content-Type': 'application/json', ...extra };
    if (credential) headers.Authorization = 'Bearer ' + credential;
    const result = await new Promise((resolve, reject) => {
      const req = request({ host: '127.0.0.1', port: server.address().port, method, path: '/' + route, headers },
        res => {
          let raw = '';
          res.setEncoding('utf8');
          res.on('data', text => { raw += text; });
          res.on('end', () => resolve({ status: res.statusCode, headers: res.headers, raw }));
        });
      req.on('error', reject);
      req.end(credential ? JSON.stringify(body) : undefined);
    });
    assert.equal(result.status, status, route);
    assert.equal(result.headers['cache-control'], 'no-store');
    return result.raw && result.headers['content-type'].includes('json') ? JSON.parse(result.raw) : result.raw;
  }
  const manage = (route, body, status) => call('admin/' + route, admin, body, status);
  const pair = async (tv, thunder = false) => {
    const { code } = await call('v1/pair', tv, { name: '电视' });
    return manage('approve', { code, thunder });
  };
  return { call, admin, manage, pair, opts, start, stop, advance: ms => { clock += ms; } };
}

test('HTTPS only, no cross-site posts, no public environment or vault', async t => {
  const { call, admin } = await fixture(t);
  for (const p of ['', 'app.js', 'style.css']) assert.ok((await call(p)).length > 100);
  for (const p of ['.env', '.luma-admin.txt', 'data/config.enc', '?token=x']) await call(p, null, {}, 404);
  for (const headers of [{ Origin: 'https://other.example' }, { Host: 'other.example' }, { 'X-Forwarded-Proto': 'http' }])
    await call('admin/status', admin, {}, 403, headers);
  await call('v1/sync', admin, {}, 403);
  await call('admin/status', secret(), {}, 401);
  assert.equal(baseUrl(origin + '/tv').href, origin + '/tv/');
  for (const url of ['http://a', 'https://a?x=3', 'https://a#b', 'https://a:1@b', origin + '/..']) assert.throws(() => baseUrl(url));
});

test('pending, one-use approval, timeout, revocation and leave', async t => {
  const { call, manage, advance, pair } = await fixture(t);
  const tv = secret();
  const request = await call('v1/pair', tv, { name: '客厅' });
  assert.match(request.code, /^\d{8}$/);
  await call('v1/sync', tv, {}, 202);
  await call('v1/sync', secret(), {}, 401);
  advance(300000);
  await manage('approve', { code: request.code, thunder: false }, 404);
  await call('v1/sync', tv, {}, 401);
  const { code } = await call('v1/pair', tv, { name: '客厅' });
  const { devices } = await manage('approve', { code, thunder: false });
  await manage('approve', { code, thunder: false }, 404);
  assert.deepEqual(Object.keys(devices[0]).sort(), ['id', 'name', 'since', 'thunder']);
  await manage('revoke', { id: devices[0].id });
  await call('v1/sync', tv, {}, 401);
  await pair(tv);
  await call('v1/leave', tv, {}, 204);
  await call('v1/sync', tv, {}, 401);
  assert.deepEqual((await manage('status')).devices, []);
});

test('encrypted persistence, no admin readback and device-specific cloud assignment', async t => {
  const { manage, call, pair, opts, start, stop } = await fixture(t);
  const tv = secret(), other = secret();
  const profile = { revision: (await manage('status')).revision,
    metadata: { tmdb: secret(), api: 'https://mirror.example' },
    accounts: { jyhui: { username: 'fictional', password: secret() }, xunlei: { username: 'demo', password: secret() } },
    qr: { quark: true } };
  const summary = await manage('save', profile);
  await manage('save', profile, 409);
  await pair(tv, true);
  const { devices } = await pair(other);
  await manage('thunder', { id: devices[1].id, grant: true }, 400);
  const first = await call('v1/sync', tv);
  assert.equal(first.accounts.xunlei.password, profile.accounts.xunlei.password);
  const second = await call('v1/sync', other);
  assert.equal(second.accounts.xunlei, undefined);
  assert.equal(second.qr.quark, true);
  await call('v1/sync', tv, { revision: first.revision }, 204);
  const path = join(opts.folder, 'config.enc');
  const encrypted = readFileSync(path);
  for (const value of [tv, other, profile.accounts.jyhui.password, profile.metadata.tmdb, 'fictional']) {
    assert.equal(encrypted.includes(value), false);
    assert.equal(JSON.stringify(summary).includes(value), false);
  }
  await stop();
  assert.throws(() => createConfigService({ ...opts, key: secret() }));
  await start();
  assert.deepEqual(await call('v1/sync', tv), first);
  await manage('thunder', { id: devices[0].id, grant: false });
  await manage('thunder', { id: devices[0].id, grant: false });
  await manage('thunder', { id: devices[1].id, grant: true });
  assert.equal((await call('v1/sync', tv, { revision: first.revision })).accounts.xunlei, undefined);
  assert.ok((await call('v1/sync', other, { revision: second.revision })).accounts.xunlei);
  await manage('save', { revision: summary.revision, metadata: { tmdb: null }, accounts: { xunlei: null }, qr: {} });
  const after = await call('v1/sync', other);
  assert.deepEqual(after.metadata, {});
  assert.equal(after.accounts.xunlei, undefined);
  assert.equal(after.accounts.jyhui.revision, first.accounts.jyhui.revision);
  await stop();
  encrypted[30] ^= 1;
  writeFileSync(path, encrypted);
  assert.throws(() => createConfigService(opts));
});

test('reject malformed profiles atomically and throttle requests', async t => {
  const { manage, call } = await fixture(t);
  const before = await manage('status');
  for (const bad of [{ accounts: { bugutv: { username: 'x' } } }, { accounts: { quark: {} } },
    { metadata: { api: origin } }, { metadata: { tmdb: 'x', image: 'http://bad' } }, { qr: { quark: 'true' } }])
    await manage('save', { revision: before.revision, accounts: {}, metadata: {}, qr: {}, ...bad }, 400);
  assert.deepEqual(await manage('status'), before);
  for (let i = 0; i < 8; i++) await call('admin/status', secret(), {}, 401);
  await call('admin/status', secret(), {}, 429);
});
