import {useLayoutEffect,useRef,useState,type FormEvent,type SyntheticEvent} from 'react';
import type {useAccount} from './account';
import './account.css';

type Controls=ReturnType<typeof useAccount>;

/** Show the current access path in the persistent workbench header. @param props Workspace sign-in controls. @returns Access link, credentials dialog or signed-in identity. */
export function AccountControls(props:Controls) {
  const {status,error,busy,refresh,change,clear}=props,[open,setOpen]=useState(false);
  /** Close and forget form errors when leaving the guest state. @returns Nothing. */
  function reset():void {if(typeof status!=='object'||!status||status.username) setOpen(false);}
  useLayoutEffect(reset,[status]);
  /** Open only after a deliberate action. @returns Nothing. */
  function show():void {clear();setOpen(true);}
  /** Forget credentials and validation errors on dismissal. @returns Nothing. */
  function close():void {clear();setOpen(false);}
  if(status===null) return <a className="app-link" href="/request-ai-access" target="_blank" rel="noopener noreferrer" title="Opens in a new tab so this session and any unsaved draft stay open">Request AI access ↗</a>;
  if(status==='checking') return null;
  if(status==='unavailable') return <button type="button" onClick={refresh}>Retry AI account status</button>;
  if(status.username) return <div className="ai-identity">
    <a className="app-link ai-jump" href="#model-assistant">Model assistant ↓</a>
    <span role="status"><strong>{status.username}</strong> · {status.remaining} of {status.dailyLimit} AI sends left today</span>
    <button type="button" onClick={change.bind(null,'logout',{})} disabled={busy}>{busy?'Signing out…':'Sign out'}</button>
    {error&&<span role="alert">{error}</span>}
  </div>;
  return <><button type="button" className="ai-login" aria-haspopup="dialog" onClick={show}>Sign in for AI</button>
    {open&&<SignIn {...props} question={status.question} close={close}/>}</>;
}

/** Render a native modal with browser focus management and no editor shortcuts. @param props Account actions and public question. @returns Credentials form. */
function SignIn(props:Controls&{question:string;close:()=>void}) {
  const {busy,error,question,close,clear,change}=props,[register,setRegister]=useState(false),dialog=useRef<HTMLDialogElement>(null);
  /** Enter the top layer while the dialog is mounted. @returns Cleanup restoring focus. */
  function show():()=>void {const element=dialog.current!;element.showModal();return element.close.bind(element);}
  useLayoutEffect(show,[]);
  /** Drop all typed credentials when changing actions. @returns Nothing. */
  function switchMode():void {clear();setRegister(!register);}
  /** Prevent dismissal while the browser processes an account mutation. @param event Native dialog dismissal. @returns Nothing. */
  function cancel(event:SyntheticEvent):void {if(busy) event.preventDefault();else close();}
  /** Submit transient fields once, then erase the password and answer. @param event Native form submit. @returns Nothing. */
  function submit(event:FormEvent<HTMLFormElement>):void {
    event.preventDefault();if(busy) return;
    const form=event.currentTarget,values=new FormData(form),username=String(values.get('username')).trim(),password=String(values.get('password'));
    for(const input of Array.from(form.querySelectorAll<HTMLInputElement>('input:not([name=username])'))) input.value='';
    if(register) void change('register',{username,password,answer:String(values.get('answer'))});
    else void change('login',{username,password});
  }
  return <dialog className="ai-dialog" ref={dialog} aria-labelledby="ai-dialog-title" onCancel={cancel}>
    <header><h2 id="ai-dialog-title">{register?'Create an AI account':'Sign in for AI'}</h2>
      <button className="ghost" type="button" aria-label="Close" disabled={busy} onClick={close}>×</button></header>
    <p>Use the model assistant to explain Alloy or propose an edit. You review each request before sending.</p>
    <Credentials key={String(register)} register={register} question={question} submit={submit} switchMode={switchMode} error={error} busy={busy}/>
    <p className="ai-footnote">Sign-in lasts up to 12 hours across workspaces in this browser. Your workspace still expires after 30 minutes. Sign out on shared devices.</p>
  </dialog>;
}

/** Keep visible labels, browser validation and password manager hints aligned with the selected action. @param props Selected action and submit handler. @returns Credential fields. */
function Credentials(props:{register:boolean;question:string;submit:(event:FormEvent<HTMLFormElement>)=>void;switchMode:()=>void;error:string;busy:boolean}) {
  const {register,question,submit,switchMode,error,busy}=props;
  return <form method="post" onSubmit={submit}><fieldset disabled={busy}>
    <label>Username<input name="username" required autoFocus autoComplete="username" autoCapitalize="none" spellCheck={false}
      pattern="[A-Za-z0-9][A-Za-z0-9._\-]{2,31}" maxLength={32} aria-describedby={register?'ai-name-hint':undefined}/></label>
    {register&&<small id="ai-name-hint">Use 3–32 characters. Start with A–Z, a–z or 0–9. You can also use periods, underscores and hyphens after the first character.</small>}
    <label>Password<input name="password" type="password" required minLength={15} maxLength={256} pattern=".{15,128}" title="Use 15–128 characters."
      autoComplete={register?'new-password':'current-password'} aria-describedby={register?'ai-password-hint':undefined}/></label>
    {register&&<><small id="ai-password-hint">Use 15–128 characters. Keep your password safe, as there is no reset option.</small>
      <label>{question}<input name="answer" required maxLength={256} autoComplete="off"/></label></>}
    {error&&<p role="alert">{error}</p>}
    <div className="ai-actions">
      <button className="primary" type="submit">{busy?'Please wait…':register?'Create account':'Sign in'}</button>
      <button type="button" className="ghost" onClick={switchMode}>{register?'Back to sign in':'Create account'}</button>
    </div>
  </fieldset></form>;
}
