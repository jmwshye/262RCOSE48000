import type { ReactNode } from 'react';

export type Tone = 'neutral' | 'brand' | 'ok' | 'warn' | 'danger';

export function Badge({ tone = 'neutral', children }: { tone?: Tone; children: ReactNode }) {
  return <span className={`badge badge-${tone}`}>{children}</span>;
}

/** 시스템 추정과 사람 확인을 늘 다른 모양으로 구분한다(앱과 같은 규칙). */
export function Basis({ kind }: { kind: 'system' | 'person' | 'auto' }) {
  if (kind === 'system') return <span className="basis basis-system">시스템 추정</span>;
  if (kind === 'auto') return <span className="basis basis-auto">자동 기록</span>;
  return <span className="basis basis-person">사람 확인</span>;
}

export function Card({ title, sub, action, children, className = '' }: { title?: ReactNode; sub?: ReactNode; action?: ReactNode; children: ReactNode; className?: string }) {
  return (
    <section className={`card ${className}`}>
      {(title || action) && (
        <header className="card-head">
          <div>
            {title && <h2>{title}</h2>}
            {sub && <p className="sub">{sub}</p>}
          </div>
          {action}
        </header>
      )}
      {children}
    </section>
  );
}

export function Stat({ label, value, unit, foot, tone = 'neutral', meter }: { label: string; value: ReactNode; unit?: string; foot?: ReactNode; tone?: Tone; meter?: number }) {
  return (
    <div className={`stat stat-${tone}`}>
      <div className="stat-label">{label}</div>
      <div className="stat-value">
        {value}
        {unit && <small>{unit}</small>}
      </div>
      {meter !== undefined && (
        <div className="meter">
          <i style={{ width: `${Math.min(100, Math.max(0, meter * 100))}%` }} />
        </div>
      )}
      {foot && <div className="stat-foot">{foot}</div>}
    </div>
  );
}

export function PageHead({ eyebrow, title, desc, right }: { eyebrow?: ReactNode; title: string; desc?: ReactNode; right?: ReactNode }) {
  return (
    <div className="page-head">
      <div>
        {eyebrow && <div className="eyebrow">{eyebrow}</div>}
        <h1>{title}</h1>
        {desc && <p className="desc">{desc}</p>}
      </div>
      {right && <div className="page-actions">{right}</div>}
    </div>
  );
}

export function Empty({ children }: { children: ReactNode }) {
  return <div className="empty">{children}</div>;
}

export function Note({ children, tone = 'neutral' }: { children: ReactNode; tone?: Tone }) {
  return <p className={`note note-${tone}`}>{children}</p>;
}
