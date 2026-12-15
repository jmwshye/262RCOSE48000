// 작업 구역은 작업자가 글자로 적는다("A동 2층", "a동 3층 슬래브", "101동 계단").
// 가장 가까운 동료·같은 작업동 동료를 찾을 때는 층·세부 위치를 빼고 동만 비교한다.
// 글자에 "…동"이 없으면 공백·대소문자만 맞춘 전체 글자로 비교한다.
export function buildingOf(zone: string | null | undefined): string | null {
  const text = normalized(zone);
  if (!text) return null;
  return namedBuilding(text) ?? text.replace(/\s/g, '');
}

/** 글자에 "…동"이 있을 때만 그 작업동("A동", "101동"). 없으면 null. */
export function namedBuilding(zone: string | null | undefined): string | null {
  // '동' 뒤가 끝·공백·숫자일 때만 작업동으로 본다('A동 2층', 'A동2층'). '자동문'의 '동'은 아니다.
  const match = normalized(zone).match(
    /(?:^|\s)([0-9A-Z]+|[가-힣]{1,4}) ?동(?=$|\s|[0-9])/,
  );
  return match ? match[1] + '동' : null;
}

function normalized(zone: string | null | undefined) {
  return (zone ?? '')
    .normalize('NFC')
    .toUpperCase()
    .trim()
    .replace(/\s+/g, ' ');
}

export function sameBuilding(
  a: string | null | undefined,
  b: string | null | undefined,
) {
  const left = buildingOf(a);
  return left !== null && left === buildingOf(b);
}
