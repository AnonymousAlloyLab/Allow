import {useEffect,useRef,useState} from 'react';
import {ACCOUNT_REFRESH,cookieSession} from './api';

/** Let a returning visitor sign out without displaying an identity or allocating a workspace. @returns A compact action for an active AI session. */
export function AiSignOut() {
  const [state,setState]=useState<'hidden'|'active'|'busy'|'done'|'failed'>('hidden'),reading=useRef<AbortController|null>(null);
  /** Check the cookie on landing and when focus returns from another tab. @returns Observer cleanup. */
  function watch():void|(()=>void) {
    if(state==='busy') return;
    /** Discard older lookups if another tab changed the login. @returns Completion. */
    async function refresh():Promise<void> {
      reading.current?.abort();
      const control=reading.current=new AbortController();
      try {const active=await cookieSession('session',control.signal);if(!control.signal.aborted) setState(active?'active':'hidden');}
      catch { /* A failed background check cannot establish or dismiss a session. */ }
    }
    if(!reading.current) void refresh();
    window.addEventListener('focus',refresh);
    /** Prevent a late lookup from overriding an explicit sign-out. @returns Nothing. */
    function cleanup():void {reading.current?.abort();window.removeEventListener('focus',refresh);}
    return cleanup;
  }
  useEffect(watch,[state]);
  /** Complete sign-out even if the visitor starts a workspace while it is in flight. @returns Completion. */
  async function logout():Promise<void> {
    reading.current?.abort();setState('busy');
    try {await cookieSession('logout');setState('done');window.dispatchEvent(new Event(ACCOUNT_REFRESH));}
    catch {setState('failed');}
  }
  if(state==='hidden') return null;
  if(state==='done') return <p role="status">Signed out of AI.</p>;
  return <><button className="ai-sign-out" disabled={state==='busy'} onClick={logout}>{state==='busy'?'Signing out…':'Sign out of AI'}</button>
    {state==='failed'&&<p role="alert">Could not confirm AI sign-out. Please try again.</p>}</>;
}
