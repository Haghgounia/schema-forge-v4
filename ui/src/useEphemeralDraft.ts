import {useEffect, useState, type Dispatch, type SetStateAction} from 'react';

// Non-sensitive form preferences only. Module memory is discarded on page reload;
// credentials, uploaded files, JDBC tokens, and results must never be stored here.
const drafts = new Map<string, unknown>();
export function useEphemeralDraft<T>(key: string, initial: T): [T, Dispatch<SetStateAction<T>>] {
  const [value, setValue] = useState<T>(() => drafts.has(key) ? drafts.get(key) as T : initial);
  useEffect(() => { drafts.set(key, value); }, [key, value]);
  return [value, setValue];
}
