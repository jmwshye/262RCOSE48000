// 시험 서버에 아무도 받지 않는 호출을 하나 만들고 "응답 없음"이 될 때까지 기다린다(재호출 화면 확인용).
// 비밀번호·토큰은 출력하지 않는다.
import { randomUUID } from 'node:crypto';
import { readFileSync } from 'node:fs';

const a = JSON.parse(readFileSync(new URL('./accounts.json', import.meta.url), 'utf8'));
const who = process.argv[2] ?? '정수진';
const token = a.tokens[who];
async function api(method, path, body) {
  const res = await fetch(a.base + path, {
    method,
    headers: { 'Content-Type': 'application/json', Authorization: `Bearer ${token}` },
    body: body === undefined ? undefined : JSON.stringify(body),
  });
  const json = await res.json().catch(() => ({}));
  if (!res.ok) throw new Error(`${method} ${path} → ${res.status} ${json?.error?.code ?? ''}`);
  return json;
}
const boss = a.accounts.find((x) => x.role === 'foreman');
const asBoss = (path) => fetch(a.base + path, { headers: { Authorization: `Bearer ${a.tokens[boss.name]}` } }).then((r) => r.json());
const shift = (await asBoss(`/sites/${a.site.id}/workers`)).workers.find((w) => w.name === who);
const center = (await asBoss('/sites/mine')).sites.find((x) => x.id === a.site.id)?.center;
const { incident } = await api('POST', '/incidents', {
  siteId: a.site.id,
  requestId: randomUUID(),
  source: 'abnormal_movement',
  location: { latitude: center.latitude, longitude: center.longitude, accuracyMeters: 12 },
  detectedAt: new Date().toISOString(),
  attendanceId: shift.attendanceId,
  peakG: 5.1,
});
console.log('created', incident.id, incident.status);
const start = Date.now();
let last = '';
while (Date.now() - start < 9 * 60_000) {
  await new Promise((r) => setTimeout(r, 5000));
  const { incident: i } = await api('GET', `/incidents/${incident.id}`);
  if (i.status !== last) console.log(Math.round((Date.now() - start) / 1000) + 's', i.status, (i.recipients ?? []).length, 'recipients');
  last = i.status;
  if (i.status === 'unanswered' || i.status === 'closed') break;
}
