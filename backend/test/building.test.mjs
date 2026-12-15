import assert from 'node:assert/strict';
import { test } from 'node:test';
import { buildingOf, sameBuilding } from '../dist/incidents/building.js';

test('작업 구역 글자에서 동만 비교', () => {
  assert.equal(buildingOf('A동 2층'), 'A동');
  assert.equal(buildingOf('a동 3층 슬래브'), 'A동');
  assert.equal(buildingOf('101동 계단'), '101동');
  assert.equal(buildingOf(' 102 동 옥상'), '102동');
  assert.equal(buildingOf('지하 주차장'), '지하주차장');
  assert.equal(buildingOf(''), null);
  assert.ok(sameBuilding('A동 2층', 'A동 5층 슬래브'));
  assert.ok(sameBuilding('101동', '101동 계단'));
  assert.ok(!sameBuilding('101동', '102동'));
  assert.ok(!sameBuilding('A동', 'B동'));
  assert.ok(!sameBuilding(null, null));
  // '자동문' 같은 낱말의 '동'은 작업동으로 읽지 않는다.
  assert.equal(buildingOf('자동문 앞'), '자동문앞');
});

test('호출 구역: 같은 동 + 100m 안, 동을 알 수 없으면 현장 전체', async () => {
  const { inCallArea, callAreaOf } =
    await import('../dist/incidents/call-area.js');
  const now = new Date('2026-12-10T03:00:30Z');
  const capturedAt = '2026-12-10T03:00:20Z';
  const at = (latitude) => ({
    latitude,
    longitude: 128,
    accuracyMeters: 5,
    capturedAt,
  });
  const incident = {
    zone: 'D동 1층',
    location: at(37),
    createdAt: new Date('2026-12-10T03:00:25Z'),
  };
  // 같은 동이면 위치가 없어도 들어간다.
  assert.ok(inCallArea(incident, { zone: 'd동 옥상', location: null }, now));
  // 다른 동이어도 100m 안이면 들어가고, 멀거나 위치가 없으면 빠진다.
  assert.ok(inCallArea(incident, { zone: 'E동', location: at(37.0005) }, now));
  assert.ok(!inCallArea(incident, { zone: 'E동', location: at(37.002) }, now));
  assert.ok(!inCallArea(incident, { zone: 'E동', location: null }, now));
  // 오래된 위치는 거리로 쓰지 않는다.
  assert.ok(
    !inCallArea(
      incident,
      {
        zone: 'E동',
        location: { ...at(37.0001), capturedAt: '2026-12-10T02:50:00Z' },
      },
      now,
    ),
  );
  // 동을 쓰지 않는 현장은 현장 전체가 호출 구역이다.
  assert.equal(callAreaOf('3층 슬래브'), 'site');
  assert.equal(callAreaOf('A동 3층'), 'building');
  assert.ok(
    inCallArea(
      { ...incident, zone: '3층 슬래브' },
      { zone: '지하 주차장', location: null },
      now,
    ),
  );
});
