import {createContext,useCallback,useEffect,useRef,useState} from 'react';
import {ACCOUNT_REFRESH,call} from './api';
import {object,text} from './checks';

export interface AiAccount {
  readonly username:string|null;
  readonly expiresAt:string|null;
  readonly question:string;
  readonly dailyLimit:number;
  readonly remaining:number;
}
type Status=AiAccount|null|'checking'|'unavailable';
type Action='register'|'login'|'logout';
export const AccountContext=createContext<Status>(null);

/** Validate display-only account data. A disabled installation keeps its existing access path. @param value Server data. @returns Account status or null for legacy access. */
function checked(value:unknown):AiAccount|null {
  if(value&&typeof value==='object'&&'enabled' in value&&value.enabled===false) {object(value,['enabled']);return null;}
  const data=object(value,['enabled','username','expiresAt','question','dailyLimit','remaining']);
  const {dailyLimit,remaining}=data,username=data.username===null?null:text(data.username,32);
  const expiresAt=data.expiresAt===null?null:text(data.expiresAt,64);
  if(data.enabled!==true||typeof dailyLimit!=='number'||!Number.isSafeInteger(dailyLimit)||dailyLimit<1
    ||typeof remaining!=='number'||!Number.isSafeInteger(remaining)||remaining<0||remaining>dailyLimit
    ||(username===null?expiresAt!==null||remaining!==0:!username||!expiresAt||!Number.isFinite(Date.parse(expiresAt)))) {
    throw new Error('Invalid AI account.');
  }
  return {username,expiresAt,question:text(data.question,2048),dailyLimit,remaining};
}

/** Show fixed errors without reflecting credentials or network details. @param error Failed action. @returns Safe recovery guidance. */
function message(error:unknown):string {
  switch(error instanceof Error?error.message:'') {
    case 'INVALID_REQUEST':return 'Check the format of each field and try again.';
    case 'REGISTRATION_FAILED':return 'Could not create the account. Check the answer or choose another username.';
    case 'LOGIN_FAILED':return 'Check your username and password and try again.';
    case 'RATE_LIMITED':return 'Too many attempts. Wait a few minutes before trying again.';
    default:return 'Could not confirm your AI account status. Check your connection and try again.';
  }
}

/** Refresh the current browser account on tab return, expiry and UTC rollover. @param refresh Read-only server check. @param expiry Current session expiry. @returns Listener and timer cleanup. */
function watch(refresh:()=>void,expiry:string|null):()=>void {
  /** Reconcile another tab's login when this page returns to the foreground. @returns Nothing. */
  function visible():void {if(!document.hidden) refresh();}
  window.addEventListener(ACCOUNT_REFRESH,refresh);
  window.addEventListener('focus',visible);
  document.addEventListener('visibilitychange',visible);
  const tomorrow=new Date().setUTCHours(24,0,0,0);
  const timer=expiry?window.setTimeout(refresh,Math.max(1000,Date.parse(expiry)-Date.now()+100)):undefined;
  const midnight=expiry&&tomorrow<Date.parse(expiry)?window.setTimeout(refresh,tomorrow-Date.now()+100):undefined;
  /** Remove all account observers on session change. @returns Nothing. */
  function cleanup():void {
    window.clearTimeout(timer);
    window.clearTimeout(midnight);
    window.removeEventListener(ACCOUNT_REFRESH,refresh);
    window.removeEventListener('focus',visible);
    document.removeEventListener('visibilitychange',visible);
  }
  return cleanup;
}

/** Own AI login independently of the editor. Undefined selects the private launch profile. @param token Temporary workspace authority. @returns Account state, retry and explicit actions. */
export function useAccount(token:string|undefined) {
  const [status,setStatus]=useState<Status>(token===undefined?null:'checking'),[error,setError]=useState('');
  const [busy,setBusy]=useState(false),request=useRef<AbortController|null>(null),writing=useRef(false);
  /** Reconcile the cookie without submitting or repeating an action. @returns Completion. */
  async function read():Promise<void> {
    if(!token||writing.current) return;
    request.current?.abort();
    const control=request.current=new AbortController();
    try {const data=checked(await call(token,'/account',undefined,control.signal));if(!control.signal.aborted) setStatus(data);}
    catch {if(!control.signal.aborted) setStatus(readFailed);}
  }
  const refresh=useCallback(read,[token]);
  /** Retire pending requests when a workspace expires or is replaced. @returns Cleanup. */
  function start():()=>void {
    void refresh();
    /** Abort a retired workspace's account lookup. @returns Nothing. */
    function cleanup():void {request.current?.abort();}
    return cleanup;
  }
  useEffect(start,[refresh]);
  const expiry=typeof status==='object'?status?.expiresAt??null:null;
  /** Attach cross-tab listeners only to temporary account sessions. @returns Active cleanup when needed. */
  function observe():void|(()=>void) {if(token&&status!==null) return watch(refresh,expiry);}
  useEffect(observe,[refresh,expiry,status===null]);
  const change=mutate.bind(null,{token,request,writing,setStatus,setBusy,setError});
  return {status:token===''?'checking' as const:status,busy,error,refresh,change,clear:setError.bind(null,'')};
}

/** Keep a known live account through a transient quota lookup failure. @param status Previous server result. @returns Retained status or explicit retry. */
function readFailed(status:Status):Status {
  if(typeof status==='object'&&(!status?.expiresAt||Date.parse(status.expiresAt)>Date.now())) return status;
  return 'unavailable';
}

interface AccountOwner {
  token:string|undefined;
  request:{current:AbortController|null};
  writing:{current:boolean};
  setStatus:(value:Status)=>void;
  setBusy:(value:boolean)=>void;
  setError:(value:string)=>void;
}

/** Submit one explicit action. Only the browser receives and retains the session cookie. @param owner Current workspace. @param action Closed action. @param body Transient form values. @returns Completion. */
async function mutate(owner:AccountOwner,action:Action,body:Record<string,string>):Promise<void> {
  const {token,request,writing,setStatus,setBusy,setError}=owner;
  if(!token||writing.current) return;
  request.current?.abort();
  const control=request.current=new AbortController();
  writing.current=true;setBusy(true);setError('');
  try {
    const data=checked(await call(token,'/account/'+action,body,control.signal));
    if(!data||(action==='logout'?data.username!==null:!data.username)) throw new Error('Invalid AI account.');
    if(!control.signal.aborted) setStatus(data);
  } catch(error) {
    if(!control.signal.aborted) setError(message(error));
  } finally {
    writing.current=false;
    if(!control.signal.aborted) setBusy(false);
  }
}
