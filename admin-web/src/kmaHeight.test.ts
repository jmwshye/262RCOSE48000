import { describe, expect, it } from 'vitest';
import { heightContradictsFloor, kmaHeightText, zoneFloor } from './kmaHeight';

describe('kmaHeightText', () => {
  it('출근한 곳 기준 범위로 말한다(앱과 같은 문구)', () => {
    expect(kmaHeightText({ status: 'ok', centerM: 10.44, errorM: 1.88 })).toBe('출근한 곳보다 약 8~13m 위');
    expect(kmaHeightText({ status: 'low_accuracy', centerM: 0.8, errorM: 1.7 })).toBe('출근한 곳보다 약 1m 아래~3m 위 · 정확도 낮음');
    expect(kmaHeightText({ status: 'ok', centerM: -4.5, errorM: 1.2 })).toBe('출근한 곳보다 약 3~6m 아래');
  });
  it('범위가 넓거나 계산하지 못하면 숫자를 말하지 않는다', () => {
    expect(kmaHeightText({ status: 'too_wide', centerM: null, errorM: null })).toBe('높이는 알 수 없어요');
    expect(kmaHeightText({ status: 'ok', centerM: 10, errorM: 7 })).toBe('높이는 알 수 없어요');
    expect(kmaHeightText({ status: 'unavailable', centerM: null, errorM: null })).toBeNull();
    expect(kmaHeightText(null)).toBeNull();
  });
});

describe('heightContradictsFloor', () => {
  const at = (centerM: number, errorM: number) => ({ status: 'ok', centerM, errorM });
  it('구역 층과 통째로 맞지 않을 때만 걸린다', () => {
    expect(heightContradictsFloor(at(-52, 6), 'A동 2층')).toBe(true);
    expect(heightContradictsFloor(at(40, 3), 'A동 2층')).toBe(true);
    expect(heightContradictsFloor(at(-4.5, 1.2), 'A동 2층')).toBe(false);
    expect(heightContradictsFloor(at(10, 2), 'A동 2층')).toBe(false);
    expect(heightContradictsFloor(at(-8, 2), '지하 1층')).toBe(false);
    expect(heightContradictsFloor(at(20, 2), '지하 1층')).toBe(true);
  });
  it('층을 모르거나 높이가 없으면 검사하지 않는다', () => {
    expect(heightContradictsFloor(at(-52, 6), '자재 야적장')).toBe(false);
    expect(heightContradictsFloor(at(-52, 6), null)).toBe(false);
    expect(heightContradictsFloor({ status: 'too_wide', centerM: null, errorM: null }, 'A동 2층')).toBe(false);
  });
  it('층 읽기', () => {
    expect(zoneFloor('A동 2층')).toBe(2);
    expect(zoneFloor('101동 1층 · 설비 작업')).toBe(1);
    expect(zoneFloor('B1층')).toBe(-1);
    expect(zoneFloor('B동 3층')).toBe(3);
    expect(zoneFloor('지하 2층')).toBe(-2);
  });
});
