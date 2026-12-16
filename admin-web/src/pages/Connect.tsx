import { useState } from 'react';
import { foremanSites, login } from '../data/live';
import { DEFAULT_API_URL, type Source } from '../data/store';
import { Card, Note, PageHead } from '../components/ui';

type SiteOpt = { id: string; name: string; code: string };

/** 반장 계정으로 서버에 로그인하는 칸. 처음 화면(SignIn)과 데이터 연결 화면이 같이 쓴다. */
export function SignInForm({ initialUrl, onConnect }: { initialUrl?: string; onConnect: (s: Source) => void }) {
  const [baseUrl, setBaseUrl] = useState(initialUrl ?? DEFAULT_API_URL);
  const [showUrl, setShowUrl] = useState(false);
  const [email, setEmail] = useState('');
  const [password, setPassword] = useState('');
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const [token, setToken] = useState<string | null>(null);
  const [sites, setSites] = useState<SiteOpt[] | null>(null);

  const submit = async (e: React.FormEvent) => {
    e.preventDefault();
    setBusy(true);
    setError(null);
    try {
      const r = await login(baseUrl, email, password);
      setPassword('');
      const list = await foremanSites(baseUrl, r.accessToken);
      if (!list.length) throw new Error('이 계정이 반장인 현장이 없어요. 관리자 화면은 현장 반장만 볼 수 있어요.');
      setToken(r.accessToken);
      setSites(list);
      if (list.length === 1) onConnect({ kind: 'live', baseUrl, token: r.accessToken, siteId: list[0].id });
    } catch (err) {
      setError(err instanceof Error ? err.message : String(err));
    } finally {
      setBusy(false);
    }
  };

  return (
    <>
      <form className="form" onSubmit={submit}>
        <label className="field">
          <span>반장 이메일</span>
          <input type="email" autoComplete="username" value={email} onChange={(e) => setEmail(e.target.value)} required />
        </label>
        <label className="field">
          <span>비밀번호</span>
          <input type="password" autoComplete="current-password" value={password} onChange={(e) => setPassword(e.target.value)} required minLength={12} maxLength={20} />
        </label>
        {showUrl ? (
          <label className="field">
            <span>서버 주소</span>
            <input value={baseUrl} onChange={(e) => setBaseUrl(e.target.value)} />
          </label>
        ) : (
          <p className="fine">
            서버 {baseUrl}{' '}
            <button type="button" className="link" onClick={() => setShowUrl(true)}>
              바꾸기
            </button>
          </p>
        )}
        {error && <Note tone="danger">{error}</Note>}
        <button className="btn full" disabled={busy}>
          {busy ? '로그인 중…' : '로그인'}
        </button>
      </form>
      {sites && sites.length > 1 && token && (
        <div className="site-pick">
          <p>볼 현장을 고르세요.</p>
          {sites.map((s) => (
            <button key={s.id} className="btn-ghost full" onClick={() => onConnect({ kind: 'live', baseUrl, token, siteId: s.id })}>
              {s.name} <span className="muted">{s.code}</span>
            </button>
          ))}
        </div>
      )}
      <p className="fine">로그인 토큰은 이 브라우저에 7일 동안 남아요. 공용 PC에서는 다 본 뒤 로그아웃하세요.</p>
    </>
  );
}

export function Connect({ source, onChange, onSignOut }: { source: Source; onChange: (s: Source) => void; onSignOut: () => void }) {
  return (
    <>
      <PageHead title="데이터 연결" desc="반장 계정으로 서버에 로그인해 실제 현장을 봅니다. 시연 데이터는 소개할 때만 씁니다." />
      <div className="grid-2">
        <Card title="서버 연결" sub="현장 반장 계정으로 로그인합니다.">
          {source.kind === 'live' ? (
            <Note tone="ok">
              서버에 연결됨 · {source.baseUrl}{' '}
              <button className="link" onClick={onSignOut}>
                로그아웃
              </button>
            </Note>
          ) : (
            <SignInForm onConnect={onChange} />
          )}
        </Card>
        <Card title="시연 데이터" sub="지어낸 현장·이름·시간. 다른 사람에게 알림을 보내지 않아요.">
          <p className="muted">소개하거나 연습할 때만 씁니다. 쓰는 동안 왼쪽 메뉴 아래에 시연 데이터라고 늘 표시돼요. 시연 숫자는 현장 성능이 아니에요.</p>
          {source.kind === 'demo' ? (
            <button className="btn-ghost full" onClick={onSignOut}>
              시연 끝내기
            </button>
          ) : (
            <button className="btn-ghost full" onClick={() => onChange({ kind: 'demo' })}>
              시연 데이터로 보기
            </button>
          )}
        </Card>
      </div>
    </>
  );
}
