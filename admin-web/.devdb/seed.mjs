// 시험 서버에 가짜 반장·작업자·출근·위험·호출을 만든다. 이름과 이메일은 모두 지어낸 값.
// 계정 정보는 이 폴더의 accounts.json에만 남긴다.
import { randomBytes, randomUUID } from 'node:crypto';
import { writeFileSync } from 'node:fs';

const BASE = process.env.API ?? 'http://127.0.0.1:3000';
const C = { latitude: 37.5418, longitude: 127.0565 };
const near = (e, n) => ({
  latitude: C.latitude + (n / 6_371_000) * (180 / Math.PI),
  longitude: C.longitude + (e / (6_371_000 * Math.cos((C.latitude * Math.PI) / 180))) * (180 / Math.PI),
  accuracyMeters: 10,
  capturedAt: new Date().toISOString(),
});
const tag = randomBytes(3).toString('hex');
const pw = () => randomBytes(9).toString('base64url'); // 12자

async function api(method, path, body, token) {
  const res = await fetch(BASE + path, {
    method,
    headers: { 'Content-Type': 'application/json', ...(token ? { Authorization: `Bearer ${token}` } : {}) },
    body: body === undefined ? undefined : JSON.stringify(body),
  });
  const json = await res.json().catch(() => ({}));
  if (!res.ok) throw new Error(`${method} ${path} → ${res.status} ${JSON.stringify(json)}`);
  return json;
}

async function account(name) {
  const email = `${tag}.${randomBytes(2).toString('hex')}@example.test`;
  const password = pw();
  await api('POST', '/auth/signup', { name, email, password });
  const { accessToken, user } = await api('POST', '/auth/login', { email, password });
  return { name, email, password, token: accessToken, id: user.id };
}

const accounts = [];
const foreman = await account('최현장');
accounts.push({ role: 'foreman', name: foreman.name, email: foreman.email, password: foreman.password });
const { site } = await api('POST', '/sites', { name: `시험 현장 ${tag}`, requestId: randomUUID(), center: { latitude: C.latitude, longitude: C.longitude } }, foreman.token);
console.log('site', site.name, site.code);

const plan = [
  ['김민수', '형틀 목공', '101동 3층', [-60, 40]],
  ['박철수', '설비', '102동 4층', [5, 42]],
  ['이영호', '설비', '102동 4층', [8, 38]],
  ['정수진', '전기', '103동 2층', [70, 20]],
  ['한지훈', '비계공', '101동 5층', [-62, 35]],
  ['오세영', '타일공', '지하주차장 램프', [-30, -20]],
];
const workers = [];
for (const [name, occupation, zone, [e, n]] of plan) {
  const w = await account(name);
  await api('POST', '/sites/lookup', { code: site.code }, w.token);
  await api('POST', `/sites/${site.id}/join`, { code: site.code }, w.token);
  await api('PUT', `/sites/${site.id}/profile`, { occupation, zone, expectedWage: null }, w.token);
  const { attendance } = await api('POST', '/attendances', { siteId: site.id, location: near(e, n) }, w.token);
  await api('PUT', `/attendances/${attendance.id}/safety-check`, { fallHazard: 'confirmed', floorAndGuardrail: 'confirmed', protectiveEquipment: name === '정수진' ? 'unknown' : 'confirmed' }, w.token);
  workers.push({ ...w, attendanceId: attendance.id, zone });
  accounts.push({ role: 'worker', name, email: w.email, password: w.password });
}
const by = (n) => workers.find((w) => w.name === n);

// 동료 짝: 같은 구역끼리
for (const [a, b] of [['박철수', '이영호'], ['김민수', '한지훈'], ['정수진', '오세영']]) {
  await api('PUT', `/sites/${site.id}/buddy-assignment`, { workerId: by(a).id, buddyId: by(b).id }, foreman.token);
  await api('PUT', `/sites/${site.id}/buddy-assignment`, { workerId: by(b).id, buddyId: by(a).id }, foreman.token);
}
// 교차 확인 몇 건
for (const [checker, target] of [['박철수', '이영호'], ['이영호', '박철수'], ['김민수', '한지훈']]) {
  await api('PUT', `/attendances/${by(target).attendanceId}/peer-check`, { outcome: 'checked' }, by(checker).token);
}
await api('PUT', `/attendances/${by('오세영').attendanceId}/peer-check`, { outcome: 'mismatch' }, by('정수진').token);

// 위험 신고
await api('POST', `/sites/${site.id}/risks`, { requestId: randomUUID(), category: 'fall', zone: '102동 4층 동측 개구부', anonymous: true, title: '4층 개구부 덮개 미설치', note: '덮개가 한쪽으로 밀려 있어요' }, by('김민수').token);
await api('POST', `/sites/${site.id}/risks`, { requestId: randomUUID(), category: 'trip', zone: '101동 3층 계단', anonymous: false, title: '계단참 자재 적치' }, by('한지훈').token);

// 충격 감지 호출(진행 중). FCM 설정이 없어 실제 푸시는 나가지 않는다.
const victim = by('이영호');
const { incident } = await api(
  'POST',
  '/incidents',
  { siteId: site.id, requestId: randomUUID(), source: 'abnormal_movement', location: { latitude: near(8, 38).latitude, longitude: near(8, 38).longitude, accuracyMeters: 9 }, detectedAt: new Date().toISOString(), attendanceId: victim.attendanceId, peakG: 6.8 },
  victim.token,
);
console.log('incident', incident.id, incident.status);

writeFileSync(new URL('./accounts.json', import.meta.url), JSON.stringify({ base: BASE, site, incidentId: incident.id, accounts, tokens: Object.fromEntries([foreman, ...workers].map((w) => [w.name, w.token])) }, null, 2));
console.log('saved accounts.json');
