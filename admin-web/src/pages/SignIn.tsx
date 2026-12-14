import type { Source } from '../data/store';
import { SignInForm } from './Connect';

/** 처음 여는 화면. 실제 현장을 보려면 반장 계정으로 로그인한다. 시연 데이터는 사람이 고를 때만 연다. */
export function SignIn({ onConnect }: { onConnect: (s: Source) => void }) {
  return (
    <div className="signin">
      <div className="signin-box">
        <div className="brand">
          <span className="logo" aria-hidden>
            <svg viewBox="0 0 32 32" width="30" height="30">
              <circle cx="12" cy="16" r="7.5" fill="none" stroke="#FFC20E" strokeWidth="3.2" />
              <circle cx="20" cy="16" r="7.5" fill="none" stroke="#fff" strokeWidth="3.2" />
            </svg>
          </span>
          <span>
            <b>안전고리</b>
            <small>현장 관리</small>
          </span>
        </div>
        <h1>반장 로그인</h1>
        <p className="desc">맡은 현장의 출근, 호출, 위험 신고를 봅니다.</p>
        <SignInForm onConnect={onConnect} />
        <p className="signin-demo">
          <button type="button" className="link" onClick={() => onConnect({ kind: 'demo' })}>
            시연 데이터로 둘러보기
          </button>
          <span className="muted"> · 지어낸 현장이고 알림을 보내지 않아요</span>
        </p>
      </div>
    </div>
  );
}
