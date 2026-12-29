// @vitest-environment jsdom
import {act} from 'react';
import {createRoot,type Root} from 'react-dom/client';
import {afterEach,expect,test,vi} from 'vitest';
import {PublicApp} from '../../PublicApp';

const session='/api/ai/v1/account/session',logout='/api/ai/v1/account/logout';
let root:Root;
let calls:{url:string;options:RequestInit}[];
let responses:Response[];

/** Simulate session-only access without actual login credentials. @param path Relative URL. @param options Browser options. @returns Programmed response. */
async function fetcher(path:RequestInfo|URL,options:RequestInit):Promise<Response> {
  const url=String(path);calls.push({url,options});
  if(url==='/api/v1/documents') return reply({documents:[]});
  if(url==='/api/ai/v1/account') return reply({enabled:true,username:'reader',expiresAt:new Date(Date.now()+3600000).toISOString(),question:'Question?',dailyLimit:3,remaining:3});
  return responses.shift()??new Response('{}',{status:503});
}
/** Build a protocol reply. @param data Nonsecret view. @returns Browser response. */
function reply(data:unknown):Response {return new Response(JSON.stringify({protocol:1,status:'OK',data}));}
/** Mount the public entry point with a synthetic tab. @param token Optional workspace token. @param results Scripted responses. @returns Completion. */
async function mount(token:string,...results:Response[]):Promise<void> {
  vi.stubGlobal('sessionStorage',{getItem:vi.fn().mockReturnValue(token),removeItem:vi.fn()});
  vi.stubGlobal('IS_REACT_ACT_ENVIRONMENT',true);vi.stubGlobal('fetch',fetcher);
  document.body.innerHTML='<div id="root"></div>';
  root=createRoot(document.getElementById('root')!);calls=[];responses=results;
  /** Render the complete public workspace lifecycle. @returns Nothing. */
  function render():void {root.render(<PublicApp/>);}
  await act(render);
}
/** Unmount components before removing stubs. @returns Completion. */
async function cleanup():Promise<void> {await act(root.unmount.bind(root));document.body.replaceChildren();vi.unstubAllGlobals();}
afterEach(cleanup);
/** Activate exactly the intended action through the rendered header. @param name Expected label. @returns Completion. */
async function click(name:string):Promise<void> {
  for(const button of Array.from(document.querySelectorAll('.public-session button'))) {
    if(button.textContent===name) {await act((button as HTMLButtonElement).click.bind(button));return;}
  }
  throw new Error('Missing action '+name);
}
/** Confirm cookie-only transport and the absence of any extra workspace request. @returns Nothing. */
function checked():void {
  expect(calls).toHaveLength(2);
  expect(calls[0]).toMatchObject({url:session,options:{method:'GET',credentials:'same-origin',cache:'no-store',redirect:'error'}});
  expect(calls[1]).toMatchObject({url:logout,options:{method:'POST',body:'{}',credentials:'same-origin',cache:'no-store',redirect:'error'}});
  for(const {options} of calls) expect(options.headers).toEqual({'Content-Type':'application/json'});
  expect(document.body.textContent).toContain('Signed out of AI.');
  expect(document.body.textContent).not.toContain('reader');
}
/** Sign out from a fresh landing without allocating a workspace. @returns Completion. */
async function landing():Promise<void> {
  await mount('',reply({signedIn:true}),reply({signedIn:false}));
  await click('Sign out of AI');checked();
}
/** Retain access to sign-out after ending the currently active workspace. @returns Completion. */
async function ended():Promise<void> {
  const workspace=new Response(JSON.stringify({expiresAt:new Date(Date.now()+1800000).toISOString(),lifetimeSeconds:1800}));
  await mount('a'.repeat(43),workspace);
  expect(document.body.textContent).toContain('reader');
  expect(document.body.textContent).not.toContain('Sign out of AI');
  responses.push(new Response(null,{status:204}),reply({signedIn:true}),reply({signedIn:false}));
  await click('End workspace');expect(document.body.textContent).not.toContain('reader');
  calls=calls.slice(-1);await click('Sign out of AI');checked();
}
/** Continue to permit sign-out if workspace resumption fails. @returns Completion. */
async function unavailable():Promise<void> {
  await mount('b'.repeat(43),new Response('{}',{status:503}),reply({signedIn:true}),reply({signedIn:false}));
  expect(document.body.textContent).toContain('Retry workspace status');
  calls=calls.slice(1);await click('Sign out of AI');checked();
}
/** Keep account controls absent on ordinary guest landings. @returns Completion. */
async function guest():Promise<void> {
  await mount('',reply({signedIn:false}));
  expect(document.body.textContent).not.toContain('Sign out of AI');
  expect(document.body.textContent).toContain('Start temporary workspace');
  expect(calls).toHaveLength(1);
}
/** Reject an ambiguous sign-out without making a new request automatically. @returns Completion. */
async function failure():Promise<void> {
  await mount('',reply({signedIn:true}),new Response('{}',{status:503}));
  await click('Sign out of AI');
  expect(document.body.textContent).toContain('Could not confirm AI sign-out');
  expect(document.body.textContent).toContain('Sign out of AI');expect(calls).toHaveLength(2);
}
test('a fresh tab can sign out of AI without allocating a workspace',landing);
test('ending a workspace retains a separate sign-out action',ended);
test('unavailable workspace status does not prevent AI sign-out',unavailable);
test('a guest sees no AI identity or sign-out action',guest);
test('failed sign-out keeps the explicit retry action',failure);
