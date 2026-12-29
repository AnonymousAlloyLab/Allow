"""Exercise the public AI account flow on ci_ai_workspace_http's offline fixture."""
from http.cookies import SimpleCookie
import json
import secrets

from test_ai_http import acceptance, job_request, wait_job
from test_ai_workspace_http import PublicClient, denied

AI = '/api/ai/v1'
ACCOUNT = AI + '/account'
QUESTION = 'How many sides does a triangle have?'


def account_settings(staging):
    """Place test-only credentials and storage outside the staged installation."""
    private = staging / 'private'
    private.mkdir(mode=0o700)
    directory = private / 'accounts'
    directory.mkdir(mode=0o700)
    settings = private / 'accounts.json'
    settings.write_text(json.dumps({'directory': str(directory), 'question': QUESTION,
                                    'answers': ['three', '3'], 'dailyLimit': 2}))
    settings.chmod(0o600)
    return settings


def session(client, action, body):
    """Emulate the HTTPS proxy's browser cookie exchange on loopback."""
    result = client.call(ACCOUNT + '/' + action, body)
    assert len(client.set_cookies) == 1
    jar = SimpleCookie(client.set_cookies[0])
    assert len(jar) == 1
    cookie = next(iter(jar.values()))
    assert cookie['secure'] and cookie['httponly'] and cookie['samesite'].lower() == 'strict'
    assert cookie['path'] == '/' and not cookie['domain']
    if action == 'logout':
        assert cookie['max-age'] == '0'
        if client.token:
            assert result['username'] is None and result['expiresAt'] is None
        else:
            assert result == {'signedIn': False}
        client.cookie = None
    else:
        assert cookie.value and cookie['max-age'] == '43200'
        assert result['username'] == body['username']
        assert cookie.value not in json.dumps(result) and body['password'] not in json.dumps(result)
        client.cookie = cookie.key + '=' + cookie.value


def state(client, username=None, remaining=None):
    """Read public settings and session state without exposing credentials."""
    data = client.call(ACCOUNT)
    assert set(data) == {'enabled', 'question', 'dailyLimit', 'username', 'remaining', 'expiresAt'}
    assert data['enabled'] is True and data['question'] == QUESTION and data['dailyLimit'] == 2
    assert data['username'] == username
    if username is None:
        assert data['expiresAt'] is None and data['remaining'] == 0
    else:
        assert data['remaining'] == remaining and isinstance(data['expiresAt'], str)


def registration(public, owner, credentials):
    """Verify authentication is scoped, same-origin and challenge protected."""
    signup = dict(credentials, answer='three')
    path = ACCOUNT + '/register'
    assert public.call(ACCOUNT + '/session') == {'signedIn': False}
    denied(public, ACCOUNT, status=401)
    denied(public, path, signup, 401)
    state(owner)
    denied(owner, AI + '/config')
    denied(owner, AI + '/jobs', {})
    for origin in (False, 'https://wrong.invalid'):
        assert owner.raw(path, signup, origin=origin)[0] == 403
    code, reply = owner.raw(path, dict(signup, unexpected=True))
    assert code == 400 and reply['status'] == 'INVALID_REQUEST'
    code, reply = owner.raw(path, dict(signup, answer='wrong'))
    assert code in (400, 403) and reply['status'] == 'REGISTRATION_FAILED'
    assert not owner.set_cookies
    session(owner, 'register', signup)
    state(owner, credentials['username'], 2)
    # A workspace bearer alone must never inherit its browser's account.
    bare = PublicClient(owner.base, owner.origin, owner.token)
    denied(bare, AI + '/config')
    public.cookie = owner.cookie
    denied(public, AI + '/config', status=401)
    public.cookie = None


def quota_limit(owner, accepted):
    """An exhausted account can still inspect a preview but cannot send it."""
    job = owner.call(AI + '/jobs', job_request(accepted), 'SUBMITTED')
    pending = wait_job(owner, job['id'])
    assert pending['status'] == 'AWAITING_DISCLOSURE'
    path = AI + '/jobs/' + job['id']
    approval = {key: pending[key] for key in ('binding', 'attempt', 'payloadHash', 'termsVersion')}
    code, reply = owner.raw(path + '/disclosure', approval)
    assert code == 429 and reply['status'] == 'DAILY_LIMIT'
    assert owner.call(path)['status'] == 'AWAITING_DISCLOSURE'
    return path


def account_fixture(base, origin):
    """Exercise two sessions of one account across independent workspaces."""
    public = PublicClient(base, origin)
    owner, other = public.enroll(), public.enroll()
    username = 'reader'
    credentials = {'username': username, 'password': secrets.token_urlsafe(24)}
    try:
        registration(public, owner, credentials)
        code, reply = other.raw(ACCOUNT + '/login', dict(credentials, password=secrets.token_urlsafe(24)))
        assert code in (400, 403) and reply['status'] == 'LOGIN_FAILED'
        assert not other.set_cookies
        session(other, 'login', credentials)
        assert owner.cookie != other.cookie
        state(other, username, 2)

        # Existing acceptance checks FIXTURE mode before exact consent to both attempts.
        result = acceptance(owner)
        state(owner, username, 0)
        state(other, username, 0)
        job = AI + '/jobs/' + owner.jobs[0]
        denied(other, job, status=404)
        stale = PublicClient(base, origin, owner.token)
        stale.cookie = owner.cookie
        session(owner, 'logout', {})
        state(owner)
        denied(owner, AI + '/config')
        denied(stale, AI + '/config')
        denied(stale, job)
        state(other, username, 0)

        # Revocation must leave the original workspace usable without signing in.
        accepted = owner.call('/api/v1/documents/' + result['document_id'])
        assert accepted['revision'] == 1
        session(owner, 'login', credentials)
        assert owner.cookie != stale.cookie
        state(owner, username, 0)
        assert owner.raw(job)[0] in (403, 404)
        pending = quota_limit(owner, accepted)
        # A different live login cannot observe or cancel the pending job on the same workspace.
        same_workspace = PublicClient(base, origin, owner.token)
        same_workspace.cookie = other.cookie
        denied(same_workspace, pending, status=404)
        session(owner, 'logout', {})
        denied(same_workspace, pending, status=404)
        # Logout must release the global graph lane, even while waiting for consent.
        replacement = same_workspace.call(AI + '/jobs', job_request(accepted), 'SUBMITTED')
        same_workspace.call(AI + '/jobs/' + replacement['id'] + '/cancel', {'binding': replacement['binding']})
        public.cookie = other.cookie
        assert public.call(ACCOUNT + '/session') == {'signedIn': True}
        assert public.raw(ACCOUNT + '/logout', {}, origin=False)[0] == 403
        assert public.raw(ACCOUNT + '/logout', {'extra': True})[0] == 400
        assert public.call(ACCOUNT + '/session') == {'signedIn': True}
        assert other.raw('/api/public/workspaces/current', method='DELETE')[0] == 204
        session(public, 'logout', {})
        public.cookie = other.cookie
        assert public.call(ACCOUNT + '/session') == {'signedIn': False}
        result['checks'] += ['same-origin registration and verification question',
            'secure session cookie and workspace bearer required together',
            'account quota shared across sessions and workspaces',
            'logout revokes only the presented session and preserves the workspace',
            'new login cannot reopen old jobs or reset quota',
            'third disclosure denied before dispatch', 'logout drains the pending job',
            'cookie-only logout after workspace retirement']
        return result
    finally:
        for client in (owner, other):
            client.raw('/api/public/workspaces/current', method='DELETE')
