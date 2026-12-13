import { createHash, randomBytes } from 'node:crypto';
import { existsSync, writeFileSync } from 'node:fs';
import { baseUrl } from './server.mjs';

const origin = baseUrl(process.argv[2]).href;
const adminPath = '.luma-admin.txt';
if (['.env', adminPath, 'data/config.enc'].some(p => existsSync(p))) {
  console.error('发现已有配置。请保留原来的 .env 和数据，禁止重新初始化。');
  process.exit(1);
}
const secret = () => randomBytes(32).toString('base64url');
const admin = secret();
const digest = createHash('sha256').update(admin).digest('hex');
const options = { flag: 'wx', mode: 0o600 };
writeFileSync(adminPath, admin + '\n', options);
writeFileSync('.env', ['LUMA_ORIGIN=' + origin, 'LUMA_KEY=' + secret(),
  'LUMA_ADMIN_SHA256=' + digest, ''].join('\n'), options);
console.log('管理密钥已保存至 .luma-admin.txt，请将其移入密码管理器。请另行保管 .env，勿将它们放在网站目录内。');
