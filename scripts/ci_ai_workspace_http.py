#!/usr/bin/env python3
"""Build disposable /tmp SQL/SQLean/AI staging and exercise anonymous grants.

Requires a completed backend build. Never selects REMOTE_ASSISTED or reads keys.
Existing dependency prefixes are copied/read-only; all service state is temporary.
"""
import argparse
import hashlib
import importlib.util
import json
import os
from pathlib import Path
import shutil
import socket
import subprocess
import sys
import tempfile
import time
import urllib.error
import urllib.request

from ci_saved_analysis_http import ROOT, provision, run, stop, startup_failure
from test_ai_workspace_http import fixture


def module(path, name):
    spec = importlib.util.spec_from_file_location(name, path)
    result = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(result)
    return result


def stage(root, args):
    """Reuse pinned SQL provisioning and the deployment's attested AI installer."""
    python = provision(root, args, backend_build=args.backend_build)
    shutil.copytree(ROOT / 'services', root / 'services', ignore=shutil.ignore_patterns('__pycache__', '*.pyc'))
    runtime = module(root / 'services/ai/runtime.py', 'staged_runtime')
    installer = module(ROOT / 'deploy/linux/ai_runtime.py', 'ai_installer')
    environment = {'PATH': '/usr/bin:/bin', 'HOME': str(root), 'PYTHONDONTWRITEBYTECODE': '1'}
    installer.provision(root, args.wheelhouse.resolve(), runtime, environment)
    return python


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--postgres-prefix', type=Path, required=True)
    parser.add_argument('--python', type=Path, required=True)
    parser.add_argument('--wheelhouse', type=Path, required=True)
    parser.add_argument('--backend-build', type=Path, help='Fresh isolated Maven target directory')
    parser.add_argument('--report', type=Path, required=True)
    args = parser.parse_args()
    os.umask(0o077)
    if os.geteuid() == 0:
        raise RuntimeError('Run as a non-root user')
    with tempfile.TemporaryDirectory(prefix='allow-grant-http-', dir='/tmp') as directory:
        staging = Path(directory)
        root = staging / 'app'
        root.mkdir()
        grants = staging / 'grants'
        grants.mkdir(mode=0o700)
        python = stage(root, args)
        bootstrap = root / 'scripts/bootstrap_corpus.py'
        process = None
        try:
            run([sys.executable, bootstrap, 'start'], root)
            run([sys.executable, bootstrap, 'migrate'], root)
            run([python, root / 'scripts/bootstrap_documents.py'], root)
            with socket.socket() as listener:
                listener.bind(('127.0.0.1', 0))
                port = listener.getsockname()[1]
            base = 'http://127.0.0.1:' + str(port)
            origin = 'https://allow-fixture.invalid'
            command = ['/usr/bin/java', '-cp', 'target/classes:target/dependency/*',
                'dev.allow.backend.AllowApplication', '--allow.corpus.root=' + str(root),
                '--server.address=127.0.0.1', '--server.port=' + str(port),
                '--allow.access-mode=ANONYMOUS', '--allow.deployment.origin=' + origin,
                '--allow.deployment.tunnel-host=127.0.0.1:' + str(port),
                '--allow.ai.mode=FIXTURE', '--allow.ai.ceiling-micro-usd=200000', '--allow.ai.ledger=' + str(staging / 'fixture.ledger'),
                '--allow.ai.grants-directory=' + str(grants)]
            environment = {'PATH': '/usr/bin:/bin', 'HOME': str(staging), 'PYTHONDONTWRITEBYTECODE': '1'}
            log = staging / 'backend.log'
            with log.open('wb') as output:
                process = subprocess.Popen(command, cwd=root / 'backend', env=environment, stdout=output, stderr=output)
                deadline = time.monotonic() + 90
                while True:
                    if process.poll() is not None:
                        raise startup_failure('Anonymous fixture', log, 'exited')
                    try:
                        request = urllib.request.Request(base + '/api/public/config', headers={'Origin': origin})
                        with urllib.request.urlopen(request, timeout=2) as response:
                            if response.status == 200:
                                break
                    except (OSError, urllib.error.URLError):
                        pass
                    if time.monotonic() > deadline:
                        raise startup_failure('Anonymous fixture', log, 'readiness timed out')
                    time.sleep(.2)
                result = fixture(base, origin, grants)
                result['input_sha256'] = {str(path.relative_to(root)): hashlib.sha256(path.read_bytes()).hexdigest()
                    for path in sorted(root.rglob('*')) if path.is_file() and (
                        str(path.relative_to(root)).startswith(('backend/target/classes/', 'services/ai/', 'retrieval/allow_ai/'))
                        or str(path.relative_to(root)) == 'retrieval/requirements-ai.lock')}
                result['staging'] = 'Disposable loopback backend + isolated PostgreSQL and locked SQLean proxy'
                args.report.write_text(json.dumps(result, indent=2) + '\n')
                print(json.dumps({key: value for key, value in result.items() if key != 'input_sha256'}))
        finally:
            if process is not None:
                stop(process)
            run([sys.executable, bootstrap, 'stop'], root)


if __name__ == '__main__':
    main()
