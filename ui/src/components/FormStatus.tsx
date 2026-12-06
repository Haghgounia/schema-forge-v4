import {useEffect, useRef} from 'react';

/** Standardized feedback for REST-backed forms. */
type Props = {kind: 'error' | 'success' | 'neutral'; message: string; id?: string; focusOnError?: boolean};
export default function FormStatus({kind, message, id, focusOnError = false}: Props) {
  const noticeRef = useRef<HTMLParagraphElement>(null);
  useEffect(() => {
    if (focusOnError && kind === 'error' && message) noticeRef.current?.focus();
  }, [focusOnError, kind, message]);
  if (!message) return null;
  return <p ref={noticeRef} id={id} tabIndex={focusOnError && kind === 'error' ? -1 : undefined} role={kind === 'error' ? 'alert' : 'status'}
    aria-live={kind === 'error' ? 'assertive' : 'polite'} className={`message ${kind}`}>{message}</p>;
}
