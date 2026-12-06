import {useEffect, useRef, useState} from 'react';

type Confirmation = {title: string; description: string; confirmLabel: string; danger: boolean};
type ModalProps = {confirmation: Confirmation; onDecision: (accepted: boolean) => void; returnFocus: HTMLElement | null};
/** Native modal keeps background inert and Tab within the dialog, without a custom focus trap. */
function ConfirmationModal({confirmation, onDecision, returnFocus}: ModalProps) {
  const modalRef = useRef<HTMLDialogElement>(null);
  const cancelRef = useRef<HTMLButtonElement>(null);
  useEffect(() => {
    const modal = modalRef.current;
    if (!modal) return;
    modal.showModal();
    cancelRef.current?.focus();
    return () => {
      if (modal.open) modal.close();
      if (returnFocus?.isConnected) returnFocus.focus({preventScroll: true});
    };
  }, [returnFocus]);
  return <dialog ref={modalRef} className="sf-confirm-dialog" dir="rtl" role="alertdialog"
    aria-modal="true" aria-labelledby="sf-confirm-title" aria-describedby="sf-confirm-description"
    onCancel={event => {event.preventDefault(); onDecision(false);}}
    onKeyDown={event => {if (event.key === 'Escape') {event.preventDefault(); onDecision(false);}}}>
    <h3 id="sf-confirm-title">{confirmation.title}</h3>
    <p id="sf-confirm-description">{confirmation.description}</p>
    <div className="form-actions">
      <button ref={cancelRef} type="button" className="btn secondary" onClick={() => onDecision(false)}>{'\u0627\u0646\u0635\u0631\u0627\u0641'}</button>
      <button type="button" className={confirmation.danger ? 'btn danger-outline' : 'btn primary'}
        onClick={() => onDecision(true)}>{confirmation.confirmLabel}</button>
    </div>
  </dialog>;
}

/** An in-memory, explicit confirmation; no secrets, persistence, or API side effects. */
export function useConfirmationDialog() {
  const [pending, setPending] = useState<Confirmation | null>(null);
  const resolver = useRef<((accepted: boolean) => void) | null>(null);
  const returnFocus = useRef<HTMLElement | null>(null);
  useEffect(() => () => { resolver.current?.(false); resolver.current = null; }, []);
  function ask(description: string, title = 'تأیید عملیات', confirmLabel = 'ادامه', danger = true): Promise<boolean> {
    if (resolver.current) return Promise.resolve(false);
    return new Promise(resolve => {
      resolver.current = resolve;
      returnFocus.current = document.activeElement instanceof HTMLElement ? document.activeElement : null;
      setPending({title, description, confirmLabel, danger});
    });
  }
  function decide(accepted: boolean) {
    const resolve = resolver.current;
    resolver.current = null;
    setPending(null);
    resolve?.(accepted);
  }
  const dialog = pending && <ConfirmationModal confirmation={pending} onDecision={decide}
    returnFocus={returnFocus.current}/>;
  return {ask, dialog};
}
