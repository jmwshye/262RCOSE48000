import { useState } from 'react';

export type PickOption = { value: string; label: string; disabled?: boolean };

/** 목록에서 하나 고르고 보낸다. 성공하면 닫고, 실패하면 이유를 남긴다. */
export function Pick({
  options,
  initial = '',
  submit,
  onSubmit,
  onClose,
  hint,
}: {
  options: PickOption[];
  initial?: string;
  submit: string;
  onSubmit: (value: string) => Promise<void>;
  onClose: () => void;
  hint?: string;
}) {
  const [value, setValue] = useState(initial);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const send = async () => {
    setBusy(true);
    setError(null);
    try {
      await onSubmit(value);
      onClose();
    } catch (e) {
      setError(e instanceof Error ? e.message : String(e));
      setBusy(false);
    }
  };
  return (
    <div className="pick">
      <div className="pick-row">
        <select value={value} onChange={(e) => setValue(e.target.value)} disabled={busy} autoFocus>
          <option value="" disabled>
            선택
          </option>
          {options.map((o) => (
            <option key={o.value} value={o.value} disabled={o.disabled}>
              {o.label}
            </option>
          ))}
        </select>
        <button className="btn btn-sm" disabled={!value || value === initial || busy} onClick={send}>
          {busy ? '보내는 중…' : submit}
        </button>
        <button className="link" onClick={onClose} disabled={busy}>
          취소
        </button>
      </div>
      {hint && !error && <div className="pick-hint">{hint}</div>}
      {error && <div className="pick-err">{error}</div>}
    </div>
  );
}
