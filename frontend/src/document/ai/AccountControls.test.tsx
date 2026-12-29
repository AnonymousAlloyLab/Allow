// @vitest-environment jsdom
import {act} from 'react';
import {createRoot,type Root} from 'react-dom/client';
import {afterEach,expect,test,vi} from 'vitest';
import {AllowApp} from '../../AllowApp';
import {call} from './api';

const guest={enabled:true,question:'What color is the sky?',dailyLimit:2,username:null,remaining:0,expiresAt:null};
const member={...guest,username:'reader',remaining:2,expiresAt:new Date(Date.now()+43200000).toISOString()};
const token='test-workspace';
let root:Root;
let responses:Response[];
let calls:{url:string;options:RequestInit}[];

/** Return closed synthetic API data. @param data Response payload. @param status Actual status. @param code Error category. @returns Mock response. */
function reply(data:unknown,status=200,code='OK'):Response {return new Response(JSON.stringify({protocol:1,status:code,data}),{status});}

/** Reconcile the actual editor with an isolated API. @param path Browser URL. @param options Request metadata. @returns Programmed outcome. */
async function fetcher(path:RequestInfo|URL,options:RequestInit):Promise<Response> {
  const url=String(path);
  if(url==='/api/v1/documents') return reply({documents:[{documentId:'demo',title:'Test',headRevision:1}]});
  if(url==='/api/v1/documents/demo') {
    const artifact={artifactId:'artifact',mode:'TEXT_ONLY',source:'sig Person {}',sourceHash:'base',module:null,occurrences:[],trivia:[],analysisDescriptors:[],policyVersion:'policy',dependencyHash:'dependency'};
    return reply({documentId:'demo',revision:1,headRevision:1,artifact,provenance:null});
  }
  calls.push({url,options});
  if(url.endsWith('/config')) return reply({mode:'FIXTURE',model:'fixture',termsVersion:'fixture-v1'});
  return responses.shift()??reply({},503,'UNAVAILABLE');
}

/** Mount a browser workbench without a real account or server. @param status Initial account data. @param temporary Public workspace selection. @returns Completion. */
async function mount(status:unknown=guest,temporary=true):Promise<void> {
  vi.stubGlobal('IS_REACT_ACT_ENVIRONMENT',true);vi.stubGlobal('fetch',fetcher);
  HTMLDialogElement.prototype.showModal=vi.fn();HTMLDialogElement.prototype.close=vi.fn();
  responses=[reply(status)];calls=[];
  document.body.innerHTML='<div id="root"></div>';
  root=createRoot(document.getElementById('root')!);
  /** Render the full workbench with real account discovery. @returns Nothing. */
  function render():void {root.render(<AllowApp token={token} anonymous={temporary}/>);}
  await act(render);
}
/** Unmount all effects before restoring browser stubs. @returns Completion. */
async function cleanup():Promise<void> {await act(root.unmount.bind(root));document.body.replaceChildren();vi.unstubAllGlobals();}
afterEach(cleanup);

/** Find a visible form control by its text. @param name Button caption. @returns Completion. */
async function click(name:string):Promise<void> {
  for(const button of Array.from(document.querySelectorAll('button'))) {
    if(button.textContent===name) {await act(button.click.bind(button));return;}
  }
  throw new Error('Missing button '+name);
}
/** Get a credentials input. @param name Field name. @returns Typed field. */
function field(name:string):HTMLInputElement {return document.querySelector('dialog [name="'+name+'"]')!;}
/** Fill synthetic form fields without persisting values. @returns Nothing. */
function fill():void {field('username').value='reader';field('password').value='example-only-password';}
/** Open a supplied text model through the production editor controls. @returns Completion. */
async function open():Promise<void> {
  const select=document.querySelector<HTMLSelectElement>('.document-navigation select')!;
  /** Choose a model with a browser change event. @returns Nothing. */
  function choose():void {select.value='demo';select.dispatchEvent(new Event('change',{bubbles:true}));}
  await act(choose);await click('Open model');
}
/** Exercise pre-model signup, quota changes and logout without replacing the editor. @returns Completion. */
async function flow():Promise<void> {
  const storage={setItem:vi.fn()};vi.stubGlobal('localStorage',storage);vi.stubGlobal('sessionStorage',storage);
  await mount();expect(calls[0].url).toBe('/api/ai/v1/account');
  await click('Sign in for AI');await click('Create account');
  expect(document.querySelector('dialog')!.textContent).toContain(guest.question);
  fill();field('answer').value='blue';responses.push(reply(member));await click('Create account');
  expect(JSON.parse(String(calls[1].options.body))).toEqual({username:'reader',password:'example-only-password',answer:'blue'});
  expect(calls[1].url).toBe('/api/ai/v1/account/register');
  expect(document.querySelector('dialog')).toBeNull();expect(document.body.textContent).toContain('2 of 2 AI sends');
  await open();expect(document.querySelector('.document-assistant')).toBeTruthy();
  const editor=document.querySelector('.block-workspace');expect(editor).toBeTruthy();
  responses.push(reply({}),reply({...member,remaining:1}));await act(disclose);
  expect(document.body.textContent).toContain('1 of 2 AI sends');
  responses.push(reply(guest));await click('Sign out');
  expect(calls.at(-1)!.url).toBe('/api/ai/v1/account/logout');
  expect(document.querySelector('.document-assistant')).toBeNull();
  expect(document.querySelector('.block-workspace')).toBe(editor);
  expect(document.body.textContent).toContain('Sign in for AI');
  for(const {options} of calls) expect(options).toMatchObject({credentials:'same-origin',redirect:'error',headers:{Authorization:'Bearer '+token}});
  expect(storage.setItem).not.toHaveBeenCalled();
}
/** Simulate a signed-in dispatch through the shared disclosure client. @returns Completion. */
async function disclose():Promise<void> {await call(token,'/jobs/id/disclosure',{});}
/** Test a sign-in error, later success, and expiry during an editing session. @returns Completion. */
async function recovery():Promise<void> {
  await mount();await open();expect(calls).toHaveLength(1);
  await click('Sign in for AI');fill();
  responses.push(reply({},403,'LOGIN_FAILED'));await click('Sign in');
  expect(document.querySelector('dialog [role=alert]')!.textContent).toContain('username and password');
  expect(field('password').value).toBe('');expect(calls[1].url).toBe('/api/ai/v1/account/login');
  expect(JSON.parse(String(calls[1].options.body))).toEqual({username:'reader',password:'example-only-password'});
  expect(document.querySelector('.document-assistant')).toBeNull();
  fill();responses.push(reply(member));await click('Sign in');
  expect(document.querySelector('.document-assistant')).toBeTruthy();
  responses.push(reply(guest));await act(focus);
  expect(document.querySelector('.document-assistant')).toBeNull();
  expect(document.body.textContent).toContain('Sign in for AI');
  expect(calls.at(-1)!.url).toBe('/api/ai/v1/account');
}
/** Return to the current browser tab after sign-out elsewhere. @returns Nothing. */
function focus():void {window.dispatchEvent(new Event('focus'));}
/** Keep token-activated access functional without account prompts. @returns Completion. */
async function legacy():Promise<void> {
  await mount({enabled:false});await open();
  expect(document.querySelector('.document-assistant')).toBeTruthy();
  expect(document.body.textContent).toContain('Request AI access');
  expect(document.body.textContent).not.toContain('Sign in for AI');
}
/** Keep private launch authority separate. @returns Completion. */
async function privateMode():Promise<void> {
  await mount(guest,false);expect(calls).toHaveLength(0);
  expect(document.body.textContent).toContain('Request AI access');
  expect(document.body.textContent).not.toContain('Sign in for AI');
}
test('signup before opening a model, quota refresh and logout preserve the editor',flow);
test('login failure clears secrets and a later expired sign-in hides the assistant',recovery);
test('pass-only workspaces retain the existing assistant',legacy);
test('private launch never queries the account endpoint',privateMode);
/** Recheck usage at UTC midnight and retire the login at its independent deadline. @returns Completion. */
async function expiry():Promise<void> {
  vi.useFakeTimers();
  const start=Date.parse('2026-12-29T23:59:59Z');
  vi.setSystemTime(start);
  const live={...member,expiresAt:new Date(start+5000).toISOString()};
  try {
    await mount({...live,remaining:0});await open();
    expect(document.body.textContent).toContain('0 of 2 AI sends');
    responses.push(reply(live));await act(advance.bind(null,1500));
    expect(document.body.textContent).toContain('2 of 2 AI sends');
    responses.push(reply(guest));await act(advance.bind(null,4000));
    expect(document.body.textContent).toContain('Sign in for AI');
    expect(document.querySelector('.document-assistant')).toBeNull();
  } finally {vi.useRealTimers();}
}
/** Advance browser timers inside the React boundary. @param milliseconds Elapsed time. @returns Completion. */
async function advance(milliseconds:number):Promise<void> {await vi.advanceTimersByTimeAsync(milliseconds);}
test('daily rollover and account expiry independently refresh a still-open model',expiry);
