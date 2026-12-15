// 시험용 PostgreSQL 18. 이 폴더(data/)에만 저장한다. 실제 서비스용 아님.
import EmbeddedPostgres from 'embedded-postgres';
import { randomBytes } from 'node:crypto';
import { existsSync, readFileSync, writeFileSync } from 'node:fs';
import { fileURLToPath } from 'node:url';

// DB 비밀번호는 처음 한 번 만들어 .pw에 둔다(git 제외)
const pwFile = new URL('./.pw', import.meta.url);
if (!existsSync(pwFile)) writeFileSync(pwFile, randomBytes(18).toString('base64url'));
const password = readFileSync(pwFile, 'utf8').trim();
const pg = new EmbeddedPostgres({
  databaseDir: fileURLToPath(new URL('./data', import.meta.url)),
  initdbFlags: ['--locale=C', '--encoding=EUC_KR'],
  user: 'postgres',
  password,
  port: 5433,
  persistent: true,
});
const fresh = !existsSync(new URL('./data/PG_VERSION', import.meta.url));
if (fresh) await pg.initialise();
await pg.start();
if (fresh) {
  // 윈도 사용자 이름에 한글이 있으면 UTF8 틀이 실패해 기본 틀은 EUC_KR. 앱 DB는 UTF8로 따로 만든다.
  const c = pg.getPgClient();
  await c.connect();
  await c.query("CREATE DATABASE safeloop TEMPLATE template0 ENCODING 'UTF8' LC_COLLATE 'C' LC_CTYPE 'C'");
  await c.end();
}
console.log('READY postgres on 127.0.0.1:5433');
const stop = async () => { await pg.stop(); process.exit(0); };
process.on('SIGINT', stop);
process.on('SIGTERM', stop);
setInterval(() => {}, 1 << 30);
