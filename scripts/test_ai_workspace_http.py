#!/usr/bin/env python3
"""Anonymous grant HTTP acceptance, or separately selected exact-consent remote smoke.

Only a disposable loopback transport is accepted. REMOTE_ASSISTED never reads a
provider credential: the operator must configure the separately started backend.
It prints each authored payload and requires its exact SHA-256 on stdin.
"""
import argparse
import hashlib
import json
from pathlib import Path
import secrets
import time
import urllib.error
import urllib.parse
import urllib.request
import uuid

from test_ai_http import SOURCE, acceptance, consent, job_request, wait_job


class PublicClient:
    """Keep workspace capabilities in memory and use the configured browser origin."""
    def __init__(self, base, origin, token=None):
        parsed = urllib.parse.urlsplit(base)
        if parsed.scheme != 'http' or parsed.hostname != '127.0.0.1' or not parsed.port or parsed.path:
            raise ValueError('An explicit loopback HTTP backend is required')
        self.base, self.origin, self.token = base, origin, token
        self.jobs = []
        self.cookie = None
        self.set_cookies = []

    def raw(self, path, body=None, method=None, origin=None):
        headers = {'Content-Type': 'application/json'}
        if origin is not False:
            headers['Origin'] = self.origin if origin is None else origin
        if self.token:
            headers['Authorization'] = 'Bearer ' + self.token
        if self.cookie:
            headers['Cookie'] = self.cookie
        data = None if body is None else json.dumps(body).encode()
        request = urllib.request.Request(self.base + path, data=data, headers=headers, method=method)
        try:
            response = urllib.request.urlopen(request, timeout=30)
        except urllib.error.HTTPError as error:
            response = error
        with response:
            self.set_cookies = response.headers.get_all('Set-Cookie', [])
            raw = response.read(1048577)
            return response.status, json.loads(raw) if raw else {}

    def call(self, path, body=None, expected='OK'):
        code, reply = self.raw(path, body)
        if code != 200 or reply.get('status') != expected:
            raise AssertionError(f'Unexpected HTTP {code}: {reply.get("status", "unknown")} at {path}')
        data = reply['data']
        if path == '/api/ai/v1/jobs':
            self.jobs.append(data['id'])
        return data

    def enroll(self):
        code, reply = self.raw('/api/public/workspaces', {})
        assert code == 201, f'Enrollment HTTP {code}'
        return PublicClient(self.base, self.origin, reply['token'])


def issue(directory, expiry):
    """Create only a fresh disposable grant; never enumerate existing markers."""
    token = 'allow_ai_' + secrets.token_urlsafe(32)
    marker = directory / hashlib.sha256(token.encode()).hexdigest()
    with marker.open('x') as output:
        marker.chmod(0o600)
        output.write(str(expiry) + '\n')
    return token, marker


def denied(client, path, body=None, status=403):
    code, _ = client.raw(path, body)
    assert code == status, f'Expected HTTP {status}, got {code} at {path}'


def explanation(client, accepted):
    request = job_request(accepted)
    request.update(kind='EXPLANATION', intent='Explain this model without changing it.')
    job = client.call('/api/ai/v1/jobs', request, 'SUBMITTED')
    pending = wait_job(client, job['id'])
    consent(client, pending)
    ready = wait_job(client, job['id'])
    assert ready['status'] == 'SUGGESTION' and ready['attempt'] == 1, str({key: ready.get(key) for key in ('status', 'attempt', 'code')})
    assert ready['proposal']['source'] == '' and ready['proposal']['projection'] == 'AI_SUGGESTION'
    assert ready['proposal']['explanation']
    code, _ = client.raw('/api/ai/v1/jobs/' + job['id'] + '/approve',
                         {'binding': ready['binding'], 'proposalHash': ready['proposal']['proposalHash']})
    assert code == 400



def shared_lane(owner, other, accepted):
    """Hold one scope at consent, deny sibling dispatch, then prove drained reuse."""
    initial = other.call('/api/v1/documents', {'idempotencyKey': str(uuid.uuid4()),
                         'title': 'Independent scope fixture'}, 'COMMITTED')
    sibling = other.call('/api/v1/documents/' + initial['documentId'] + '/commit',
        {'idempotencyKey': str(uuid.uuid4()), 'expectedRevision': 0,
         'candidate': {'mode': 'SOURCE', 'source': SOURCE}}, 'COMMITTED')
    active = owner.call('/api/ai/v1/jobs', job_request(accepted), 'SUBMITTED')
    active = wait_job(owner, active['id'])
    assert active['status'] == 'AWAITING_DISCLOSURE'
    request = job_request(sibling)
    code, reply = other.raw('/api/ai/v1/jobs', request)
    assert code == 400 and reply['status'] == 'BUSY'
    owner.call('/api/ai/v1/jobs/' + active['id'] + '/cancel', {'binding': active['binding']})
    deadline = time.monotonic() + 15
    while True:
        code, reply = other.raw('/api/ai/v1/jobs', request)
        if code == 200 and reply.get('status') == 'SUBMITTED':
            break
        assert code == 400 and reply.get('status') == 'BUSY'
        assert time.monotonic() < deadline, 'Global lane did not drain'
        time.sleep(.1)
    pending = wait_job(other, reply['data']['id'])
    assert pending['status'] == 'AWAITING_DISCLOSURE'
    other.call('/api/ai/v1/jobs/' + pending['id'] + '/cancel', {'binding': pending['binding']})


def fixture(base, origin, grants):
    public = PublicClient(base, origin)
    owner, other = public.enroll(), public.enroll()
    markers = []
    try:
        denied(owner, '/api/ai/v1/config')
        denied(other, '/api/ai/v1/config')
        token, marker = issue(grants, int(time.time()) + 300)
        markers.append(marker)
        denied(public, '/api/ai/v1/access/redeem', {'token': token}, 401)
        assert marker.exists()
        assert owner.raw('/api/ai/v1/access/redeem', {'token': token}, origin='https://wrong.invalid')[0] == 403
        assert marker.exists()
        owner.call('/api/ai/v1/access/redeem', {'token': token})
        assert not marker.exists()
        denied(other, '/api/ai/v1/access/redeem', {'token': token})
        second, marker2 = issue(grants, int(time.time()) + 300)
        markers.append(marker2)
        denied(owner, '/api/ai/v1/access/redeem', {'token': second})
        assert marker2.exists(), 'Entitled workspace consumed a second grant'
        result = acceptance(owner)
        path = '/api/v1/documents/' + result['document_id']
        accepted = owner.call(path)
        # Document read uses revision and artifact, the same immutable create binding.
        explanation(owner, accepted)
        denied(other, '/api/ai/v1/jobs/' + owner.jobs[0])
        other.call('/api/ai/v1/access/redeem', {'token': second})
        denied(other, '/api/ai/v1/jobs/' + owner.jobs[0], status=404)
        cross_code, cross = other.raw(path)
        assert cross_code == 503 and cross.get('status') == 'UNAVAILABLE', (cross_code, cross.get('status'))
        assert not cross.get('data')
        shared_lane(owner, other, accepted)
        expired, expired_marker = issue(grants, int(time.time()) - 1)
        markers.append(expired_marker)
        # Third scope proves expiry independently of already-entitled rejection.
        third = public.enroll()
        try:
            denied(third, '/api/ai/v1/access/redeem', {'token': expired})
            denied(third, '/api/ai/v1/config')
        finally:
            assert third.raw('/api/public/workspaces/current', method='DELETE')[0] == 204
        assert owner.raw('/api/public/workspaces/current', method='DELETE')[0] == 204
        denied(owner, '/api/ai/v1/config', status=401)
        result['checks'] += ['anonymous enrollment and activation', 'bearer and exact Origin required',
            'one-use token replay rejected', 'entitled scope preserves unused marker',
            'ungranted and granted scope job isolation', 'document scope isolation', 'global lane across scopes and cancellation drain',
            'expired token rejected', 'retired workspace loses AI authority',
            'explanation suggestion cannot apply']
        return result
    finally:
        for client in (owner, other):
            client.raw('/api/public/workspaces/current', method='DELETE')
        for marker in markers:
            marker.unlink(missing_ok=True)


def remote(base, origin, token_file):
    """Only operator-reviewed authored payloads may cross this separate paid path."""
    model = 'gpt-6.2-sol'
    client = PublicClient(base, origin).enroll()
    try:
        client.call('/api/ai/v1/access/redeem', {'token': token_file.read_text().strip()})
        config = client.call('/api/ai/v1/config')
        assert config['mode'] == 'REMOTE_ASSISTED' and config['model'] == model
        initial = client.call('/api/v1/documents', {'idempotencyKey': str(uuid.uuid4()),
                              'title': 'Authored remote AI smoke'}, 'COMMITTED')
        path = '/api/v1/documents/' + initial['documentId']
        accepted = client.call(path + '/commit', {'idempotencyKey': str(uuid.uuid4()),
            'expectedRevision': 0, 'candidate': {'mode': 'SOURCE', 'source': SOURCE}}, 'COMMITTED')
        job = client.call('/api/ai/v1/jobs', job_request(accepted), 'SUBMITTED')
        hashes = []
        while True:
            deadline = time.monotonic() + 60
            while True:
                job = client.call('/api/ai/v1/jobs/' + job['id'])
                if job['status'] not in ('CREATING', 'GENERATING', 'VERIFYING'):
                    break
                if time.monotonic() > deadline:
                    raise AssertionError('Remote job did not reach a boundary')
                time.sleep(.2)
            if job['status'] != 'AWAITING_DISCLOSURE':
                break
            assert job['attempt'] <= 2 and len(hashes) < 2
            digest = hashlib.sha256(job['payload'].encode()).hexdigest()
            assert digest == job['payloadHash']
            request = json.loads(job['payload'])
            assert job['model'] == request['model'] == model
            assert request['service_tier'] == 'default' and request['store'] is False
            assert request['prompt_cache_options'] == {'mode': 'implicit', 'ttl': '30m'}
            print('Exact remote disclosure payload:\n' + job['payload'], flush=True)
            print('Terms: ' + job['termsVersion'] + '; attempt: ' + str(job['attempt']), flush=True)
            if input('Consent by entering exact SHA-256 ' + digest + ': ').strip() != digest:
                client.call('/api/ai/v1/jobs/' + job['id'] + '/cancel', {'binding': job['binding']})
                raise RuntimeError('Exact remote consent not supplied')
            consent(client, job)
            hashes.append(digest)
        assert job['status'] == 'REVIEW_READY', 'Remote terminal status: ' + job['status'] + ':' + str(job.get('code'))
        assert client.call(path)['revision'] == 1
        assert job['model'] == model and 1 <= len(hashes) <= 2
        return {'status': 'PASS', 'mode': 'REMOTE_ASSISTED', 'model': model, 'attempts': len(hashes),
                'terminal': job['status'], 'projection': job['proposal']['projection'],
                'payload_hashes': hashes, 'remote_provider_called': True,
                'accepted_revision_after_review': 1, 'scope': 'Authored example only; no automatic approval or save'}
    finally:
        client.raw('/api/public/workspaces/current', method='DELETE')


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--base', required=True)
    parser.add_argument('--origin', required=True)
    parser.add_argument('--mode', choices=('FIXTURE', 'REMOTE_ASSISTED'), default='FIXTURE')
    parser.add_argument('--grants-directory', type=Path)
    parser.add_argument('--token-file', type=Path)
    parser.add_argument('--report', type=Path, required=True)
    args = parser.parse_args()
    if args.mode == 'FIXTURE':
        if not args.grants_directory or args.token_file:
            parser.error('FIXTURE requires a disposable grants directory and no token file')
        result = fixture(args.base, args.origin, args.grants_directory)
    else:
        if not args.token_file or args.grants_directory:
            parser.error('REMOTE_ASSISTED requires an operator-supplied app token file and no grants directory')
        result = remote(args.base, args.origin, args.token_file)
    args.report.write_text(json.dumps(result, indent=2) + '\n')
    print(json.dumps(result))


if __name__ == '__main__':
    main()
