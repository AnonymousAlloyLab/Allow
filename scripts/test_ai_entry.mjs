/** Exercise the public activation script with tab storage and mocked same-origin HTTP. */
import assert from 'node:assert/strict';
import {readFile} from 'node:fs/promises';
import vm from 'node:vm';

const source = await readFile(new URL('../backend/src/main/resources/ai-entry/entry.js', import.meta.url), 'utf8');
const workspace = 'w'.repeat(40);

/** Build a mock response. @param {number} status HTTP status. @param {object} data Response body. @returns {object} Fetch response. */
function response(status, data) {
  return {status, ok: status >= 200 && status < 300, json: read};
  /** Return the configured JSON body. @returns {Promise<object>} Body. */
  async function read() { return data; }
}

/** Make a node with a listener registry. @param {string} id Element ID. @param {object} listeners Shared registry. @returns {object} Mock element. */
function element(id, listeners) {
  return {disabled: true, hidden: id === 'continue', value: '', textContent: '', addEventListener: listen};
  /** Register one event handler. @param {string} name Event type. @param {Function} callback Handler. @returns {void} Completion. */
  function listen(name, callback) { listeners[`${id}:${name}`] = callback; }
}

/** Create a server with controllable entitlement and response loss. @param {object} state Mutable fixture state. @param {Array} calls Request log. @returns {Function} Fetch mock. */
function server(state, calls) {
  return fetch;
  /** Process one mock request. @param {string} path Endpoint. @param {object} options Fetch options. @returns {Promise<object>} Response. */
  async function fetch(path, options) {
    calls.push({path, options});
    if (path === '/api/public/workspaces/current') return response(200, {});
    if (path === '/api/public/workspaces') return response(201, {token: workspace});
    if (path === '/api/ai/v1/config') return state.granted ? response(200, {status: 'OK', data: {mode: 'FIXTURE'}}) : response(403, {});
    if (path === '/api/ai/v1/access/redeem') { state.granted = true; if (state.lost) throw new Error('lost response'); return response(200, {}); }
    throw new Error('Unexpected endpoint');
  }
}

/** Make an isolated tab with controllable server state. @param {object} options Initial state. @returns {Promise<object>} Tab controls. */
async function tab({existing = false, granted = false, lost = false} = {}) {
  const nodes = {}, listeners = {}, storage = new Map(), calls = [];
  if (existing) storage.set('allow.public.session', workspace);
  for (const id of ['status', 'start', 'activate', 'token', 'submit', 'continue']) nodes[id] = element(id, listeners);
  const context = {document: {getElementById}, fetch: server({granted, lost}, calls),
    sessionStorage: {getItem, setItem, removeItem}, window: {location: {assign}}};
  vm.runInNewContext(source, context);
  await new Promise(setImmediate);
  return {nodes, listeners, storage, calls};
  /** Find a mock element. @param {string} id Element ID. @returns {object} Element. */
  function getElementById(id) { return nodes[id]; }
  /** Read tab storage. @param {string} key Storage key. @returns {string} Stored value. */
  function getItem(key) { return storage.get(key); }
  /** Write tab storage. @param {string} key Storage key. @param {string} value Stored value. @returns {void} Completion. */
  function setItem(key, value) { storage.set(key, value); }
  /** Remove tab storage. @param {string} key Storage key. @returns {void} Completion. */
  function removeItem(key) { storage.delete(key); }
  /** Capture navigation. @param {string} path Target path. @returns {void} Completion. */
  function assign(path) { calls.push({path: 'navigate', target: path}); }
}

/** Match a redemption request. @param {object} call Recorded request. @returns {boolean} Match. */
function isRedemption(call) { return call.path === '/api/ai/v1/access/redeem'; }
/** Match a workspace allocation request. @param {object} call Recorded request. @returns {boolean} Match. */
function isAllocation(call) { return call.path === '/api/public/workspaces'; }
/** Prevent the fixture form's default navigation. @returns {void} Completion. */
function preventDefault() {}

/** Submit one token and check its transport and non-persistence. @param {object} t Tab. @returns {Promise<void>} Completion. */
async function redeem(t) {
  t.nodes.token.value = 'allow_ai_example';
  await t.listeners['activate:submit']({preventDefault});
  const request = t.calls.find(isRedemption);
  assert.equal(request.options.headers.Authorization, `Bearer ${workspace}`);
  assert.deepEqual(JSON.parse(request.options.body), {token: 'allow_ai_example'});
  assert.equal(t.nodes.token.value, '');
  assert.equal([...t.storage.values()].includes('allow_ai_example'), false);
}

const existing = await tab({existing: true});
assert.equal(existing.nodes.submit.disabled, false);
await redeem(existing);
assert.equal(existing.calls.at(-1).target, '/');
const fresh = await tab();
assert.equal(fresh.nodes.start.disabled, false);
assert.equal(fresh.calls.some(isAllocation), false);
await fresh.listeners['start:click']();
assert.equal(fresh.storage.get('allow.public.session'), workspace);
await redeem(fresh);
const revisited = await tab({existing: true, granted: true});
assert.equal(revisited.nodes.continue.hidden, false);
assert.equal(revisited.nodes.activate.hidden, true);
const recovery = await tab({existing: true, lost: true});
await redeem(recovery);
assert.equal(recovery.nodes.continue.hidden, false);
assert.equal(recovery.nodes.activate.hidden, true);
assert.equal(recovery.calls.filter(isRedemption).length, 1);
console.log('AI entry existing, new, revisit, and lost-response flows passed.');
