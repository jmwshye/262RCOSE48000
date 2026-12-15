import {
  type MinuteReading,
  type StationInfo,
  msToKst,
  parseMinuteData,
  parseStations,
} from './kma-format.js';

export type Fetcher = (
  url: string,
  init: { signal: AbortSignal },
) => Promise<{
  ok: boolean;
  status: number;
  headers: { get(name: string): string | null };
  arrayBuffer(): Promise<ArrayBuffer>;
}>;

/** 문자셋을 모르거나 읽을 수 없으면 UTF-8로 읽는다 */
export function decode(body: ArrayBuffer, charset?: string) {
  try {
    return new TextDecoder(charset || 'utf-8').decode(body);
  } catch {
    return new TextDecoder('utf-8').decode(body);
  }
}

/**
 * 기상청 API허브 호출. 서버에서만 부른다. 인증키는 서버 환경변수(KMA_AUTH_KEY)에만 두고 기록에 남기지 않는다.
 * 보내는 값은 관측소 번호와 시각뿐이다.
 */
export class KmaClient {
  private readonly minuteCache = new Map<
    string,
    { until: number; rows: MinuteReading[] }
  >();
  private stationCache?: { until: number; rows: StationInfo[] };
  /** 기상청이 응답하지 않으면 이 시각까지 바로 실패로 본다. 한 번 실패에 16초 넘게 걸려 30초 작업이 몇 분씩 밀리지 않게 한다. */
  private downUntil = 0;

  constructor(
    private readonly authKey: string,
    private readonly baseUrl = 'https://apihub.kma.go.kr',
    private readonly fetcher: Fetcher = fetch,
    private readonly now: () => number = Date.now,
    private readonly sleep: (ms: number) => Promise<void> = (ms) =>
      new Promise((r) => setTimeout(r, ms)),
  ) {}

  private async get(path: string, params: Record<string, string>) {
    const query = new URLSearchParams({ ...params, authKey: this.authKey });
    const url = `${this.baseUrl}${path}?${query.toString()}`;
    if (this.now() < this.downUntil) throw new Error('KMA request failed');
    let last: unknown;
    for (let attempt = 0; attempt < 3; attempt++) {
      try {
        const res = await this.fetcher(url, {
          signal: AbortSignal.timeout(5000),
        });
        // 인증키가 든 주소는 오류에 담지 않는다.
        if (!res.ok) throw new Error(`KMA HTTP ${res.status}`);
        // 지점정보는 EUC-KR, 매분자료는 UTF-8로 온다(12/9 확인). 응답이 밝힌 문자셋으로 읽는다.
        const charset = /charset=([\w-]+)/i.exec(
          res.headers.get('content-type') ?? '',
        )?.[1];
        return decode(await res.arrayBuffer(), charset);
      } catch (error) {
        last = error;
        if (attempt < 2) await this.sleep(500 * 2 ** attempt);
      }
    }
    this.downUntil = this.now() + 30_000;
    throw last instanceof Error && last.message.startsWith('KMA HTTP')
      ? last
      : new Error('KMA request failed');
  }

  /**
   * 한 관측소의 매분자료(from~to). 한 관측소는 하루 안으로만 조회된다. 발표가 늦으면 최근 분이 비어 올 수 있다.
   * 모든 분이 채워졌거나 세 시간이 지난 구간은 더 바뀌지 않으니 오래 두고, 아니면 50초만 둔다.
   * 발표가 늦거나 빠진 분은 나중에 채워질 수 있어, 빈 답을 하루 동안 두면 그날 높이를 못 낸다.
   */
  async minutes(stn: number, from: number, to: number) {
    const tm1 = msToKst(from);
    const tm2 = msToKst(Math.min(to, from + 24 * 3600_000 - 60_000));
    const key = `${stn}:${tm1}:${tm2}`;
    const cached = this.minuteCache.get(key);
    if (cached && cached.until > this.now()) return cached.rows;
    const text = await this.get('/api/typ01/cgi-bin/url/nph-aws2_min', {
      tm1,
      tm2,
      stn: String(stn),
      disp: '1',
      help: '0',
    });
    const rows = parseMinuteData(text).filter((r) => r.stn === stn);
    const end = Math.min(to, from + 24 * 3600_000 - 60_000);
    const expected = Math.floor(end / 60_000) - Math.floor(from / 60_000) + 1;
    const settled =
      rows.filter((r) => r.pa !== null).length >= expected ||
      this.now() - end > 3 * 3600_000;
    this.minuteCache.set(key, {
      until: this.now() + (settled ? 24 * 3600_000 : 50_000),
      rows,
    });
    if (this.minuteCache.size > 500)
      this.minuteCache.delete(this.minuteCache.keys().next().value!);
    return rows;
  }

  /** AWS 지점 목록(좌표·기압계 높이). 하루 동안 둔다 */
  async stations() {
    if (this.stationCache && this.stationCache.until > this.now())
      return this.stationCache.rows;
    const text = await this.get('/api/typ01/url/stn_inf.php', {
      inf: 'AWS',
      help: '0',
    });
    const rows = parseStations(text);
    this.stationCache = { until: this.now() + 24 * 3600_000, rows };
    return rows;
  }
}
