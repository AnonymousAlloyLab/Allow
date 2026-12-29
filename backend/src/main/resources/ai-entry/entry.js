'use strict';

const storageKey = 'allow.public.session';
const status = document.getElementById('status');
const start = document.getElementById('start');
const form = document.getElementById('activate');
const input = document.getElementById('token');
const submit = document.getElementById('submit');
const next = document.getElementById('continue');
let bearer = '';

/** Send a same-origin request without browser credentials or caching.
 * @param {string} url Endpoint on the workbench origin.
 * @param {RequestInit} options Request options.
 * @returns {Promise<Response>} Server response.
 */
function send(url, options = {}) {
  return fetch(url, {...options, cache: 'no-store', credentials: 'omit'});
}

/** Show the continuation after the server has confirmed workspace AI access. @returns {void} Updates the form. */
function showContinuation() {
  next.hidden = false;
  form.hidden = true;
  status.textContent = 'AI access is active for this workspace.';
}

/** Check whether this workspace currently has enabled AI access.
 * @returns {Promise<boolean>} Confirmed entitlement.
 */
async function entitled() {
  const response = await send('/api/ai/v1/config', {headers: {Authorization: `Bearer ${bearer}`}});
  if (response.status === 403) return false;
  if (!response.ok) throw new Error('Workspace configuration unavailable');
  const data = await response.json();
  return data.status === 'OK' && ['FIXTURE', 'REMOTE_ASSISTED'].includes(data.data?.mode);
}

/** Offer token entry or continuation according to the current grant. @returns {Promise<void>} Completion. */
async function ready() {
  if (await entitled()) {
    showContinuation();
  } else {
    submit.disabled = false;
    status.textContent = 'Ready to activate this workspace.';
  }
}

/** Resume the tab capability without silently creating a replacement. @returns {Promise<void>} Completion. */
async function check() {
  try {
    bearer = sessionStorage.getItem(storageKey) || '';
    if (!bearer) {
      start.disabled = false;
      status.textContent = 'Start a temporary workspace to activate AI access.';
      return;
    }
    const response = await send('/api/public/workspaces/current', {headers: {Authorization: `Bearer ${bearer}`}});
    if (response.status === 401) {
      sessionStorage.removeItem(storageKey);
      bearer = '';
      start.disabled = false;
      status.textContent = 'The previous workspace expired. Start a new workspace to continue.';
      return;
    }
    if (!response.ok) throw new Error('Workspace unavailable');
    await ready();
  } catch {
    status.textContent = 'Workspace status or tab storage is unavailable. Reload to retry.';
  }
}

/** Create a workspace only after explicit user action. @returns {Promise<void>} Completion. */
async function create() {
  start.disabled = true;
  try {
    const response = await send('/api/public/workspaces', {
      method: 'POST', headers: {'Content-Type': 'application/json'}, body: '{}'
    });
    if (!response.ok) throw new Error('Workspace creation denied');
    const data = await response.json();
    if (typeof data.token !== 'string' || data.token.length < 32) throw new Error('Invalid workspace response');
    sessionStorage.setItem(storageKey, data.token);
    bearer = data.token;
    await ready();
  } catch {
    status.textContent = 'Could not start or retain a workspace. Reload to retry.';
  }
}

/** Recheck the grant before offering a retry after an ambiguous response. @returns {Promise<void>} Completion. */
async function recover() {
  try {
    if (await entitled()) {
      showContinuation();
    } else {
      submit.disabled = false;
      status.textContent = 'Activation failed. Check your token or contact your operator.';
    }
  } catch {
    status.textContent = 'Activation status is unknown. Reload this page to check before trying again.';
  }
}

/** Redeem in the authenticated workspace and remove the token from the form immediately.
 * @param {SubmitEvent} event Form submission.
 * @returns {Promise<void>} Completion.
 */
async function activate(event) {
  event.preventDefault();
  if (submit.disabled) return;
  submit.disabled = true;
  const token = input.value;
  input.value = '';
  status.textContent = 'Activating…';
  try {
    const response = await send('/api/ai/v1/access/redeem', {
      method: 'POST',
      headers: {'Content-Type': 'application/json', Authorization: `Bearer ${bearer}`},
      body: JSON.stringify({token})
    });
    if (response.ok) {
      window.location.assign('/');
      return;
    }
  } catch {
    // A dropped response may follow a successful one-time redemption.
  }
  await recover();
}

start.addEventListener('click', create);
form.addEventListener('submit', activate);
check();
