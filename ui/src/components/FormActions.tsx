import type {ReactNode} from 'react';
type Props = {busy?: boolean; disabled?: boolean; label: string; busyLabel?: string; children?: ReactNode};
export default function FormActions({busy = false, disabled = false, label, busyLabel = 'در حال پردازش…', children}: Props) {
  return <div className="form-actions">
    <button type="submit" className="btn primary" disabled={busy || disabled} aria-busy={busy}>
      {busy ? busyLabel : label}
    </button>{children}
  </div>;
}
