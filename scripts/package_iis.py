#!/usr/bin/python3
"""Create a private portable IIS/Linux artifact from explicit compiled inputs only."""
import argparse
import hashlib
import json
from pathlib import Path
import os
import re
import zipfile
import shutil

ROOT = Path(__file__).resolve().parents[1]
FORBIDDEN = {'.runtime', '.git', '__pycache__', 'node_modules', 'retrieval-venv',
             'checkpoints', 'dataset', 'datasets', 'browser-state', '.env'}
FIXED = (
    'scripts/issue_ai_tokens.py', 'spec/ai-workspace-tokens.json', 'formal/Allow/AiWorkspaceTokens.lean',
    'spec/ai-accounts.json', 'formal/Allow/AiAccounts.lean',
    'spec/ai-access-request.json', 'formal/Allow/AiAccessRequest.lean',
    'docs/ai-access-request.md', 'gates/ai-access-request-v1/formal-report.json',
    'gates/ai-access-request-v1/council-disposition.json',
    'config/sqlean-parser-lock.json', 'retrieval/bootstrap_ml.py',
    'retrieval/requirements-ml.lock', 'retrieval/model-lock.json', 'retrieval/model-notice.json',
    'db/migrations/005_expected_catalog.json', 'db/migrations/005_explicit.json',
    'db/document/schema-catalog.sql', 'scripts/warm_worker_image.py',
    'scripts/bootstrap_corpus.py', 'scripts/bootstrap_documents.py',
    '.tools/sqlean/sqlean_pg_grammar', '.tools/sqlean/POSTGRESQL-COPYRIGHT',
    'spec/iis-deployment.json', 'docs/iis-deployment.md',
    'formal/Allow/IisDeployment.lean',
    'gates/deployment/iis-v1/council-disposition.json',
    'gates/deployment/iis-v1/formal-report.json',
    'spec/security-drag.json', 'formal/Allow/SecurityDrag.lean',
    'gates/security-drag-v1/council-disposition.json',
    'gates/security-drag-v1/formal-report.json',
    'spec/public-iis-staging.json', 'formal/Allow/PublicIisStaging.lean',
    'gates/deployment/public-iis-v1/council-disposition.json',
    'gates/deployment/public-iis-v1/formal-report.json',
    'spec/anonymous-workspaces.json', 'formal/Allow/AnonymousWorkspaces.lean',
    'gates/deployment/anonymous-v1/council-disposition.json',
    'gates/deployment/anonymous-v1/formal-report.json', 'docs/wsl-anonymous-deployment.md',
    'retrieval/requirements-ai.lock',
    'gates/ai-langgraph-v1/council-disposition.json',
    'gates/ai-langgraph-v1/formal-final-v2-1/AiLangGraphImplementation.olean',
    'gates/ai-langgraph-v1/formal-final-v2-1/axioms.log',
    'gates/ai-langgraph-v1/formal-final-v2-1/build.log',
    'gates/ai-langgraph-v1/formal-final-v2-1/source-check.log',
    'gates/ai-langgraph-v1/formal-final-v2-2/AiLangGraphImplementation.olean',
    'gates/ai-langgraph-v1/formal-final-v2-2/build.log',
    'gates/ai-native-v1/council-disposition.json',
    'gates/ai-native-v1/formal-final-v2-1/AiNativeDevelopment.olean',
    'gates/ai-native-v1/formal-final-v2-1/axioms.log',
    'gates/ai-native-v1/formal-final-v2-1/build.log',
    'gates/ai-native-v1/formal-final-v2-1/source-check.log',
    'gates/ai-native-v1/formal-final-v2-2/AiNativeDevelopment.olean',
    'gates/ai-native-v1/formal-final-v2-2/build.log',
    'gates/ai-system-v1/council-disposition.md',
    'gates/ai-system-v1/formal-1/AiSystemIntegration.olean',
    'gates/ai-system-v1/formal-1/axioms.log',
    'gates/ai-system-v1/formal-1/build.log',
    'gates/ai-system-v1/formal-1/source-check.log',
    'gates/ai-system-v1/formal-2/AiSystemIntegration.olean',
    'gates/ai-system-v1/formal-2/build.log',
    'spec/ai-native-development.json', 'formal/Allow/AiNativeDevelopment.lean',
    'gates/ai-native-v1/claim-map.md', 'gates/ai-native-v1/formal-report.json',
    'spec/ai-langgraph-implementation.json', 'formal/Allow/AiLangGraphImplementation.lean',
    'gates/ai-langgraph-v1/claim-map.md', 'gates/ai-langgraph-v1/formal-report.json',
    'spec/ai-system-integration.json', 'formal/Allow/AiSystemIntegration.lean',
    'gates/ai-system-v1/claim-map.md', 'gates/ai-system-v1/formal-report.json',
    'docs/ai-native-development.md', 'docs/ai-langgraph.md', 'docs/ai-system-integration.md',
    'gates/ai-system-v1/report.json', 'gates/ai-system-v1/browser.json',
    'gates/ai-system-v1/review-closure.json', 'gates/ai-system-v1/http-release.json',
    'spec/block-workbench.json', 'formal/Allow/BlockWorkbench.lean', 'docs/block-workbench.md',
    'gates/block-workbench-v1/council-disposition.json',
    'gates/block-workbench-v1/claim-map.md', 'gates/block-workbench-v1/formal-report.json',
    'gates/block-workbench-v1/formal-1/BlockWorkbench.lean',
    'gates/block-workbench-v1/formal-1/BlockWorkbench.olean',
    'gates/block-workbench-v1/formal-1/Audit.lean',
    'gates/block-workbench-v1/formal-1/compile.log', 'gates/block-workbench-v1/formal-1/axioms.log',
    'gates/block-workbench-v1/formal-2/BlockWorkbench.lean',
    'gates/block-workbench-v1/formal-2/BlockWorkbench.olean',
    'gates/block-workbench-v1/formal-2/Audit.lean',
    'gates/block-workbench-v1/formal-2/compile.log', 'gates/block-workbench-v1/formal-2/axioms.log',
    'spec/oracle-parity.json', 'formal/Allow/OracleParity.lean', 'docs/oracle-parity.md',
    'gates/oracle-parity-v1/formal-report.json', 'gates/oracle-parity-v1/council-disposition.json',
    'gates/oracle-parity-v1/formal-claim-map.md',
    'gates/oracle-parity-v1/formal-1/OracleParity.lean',
    'gates/oracle-parity-v1/formal-1/OracleParity.olean',
    'gates/oracle-parity-v1/formal-1/compile.log', 'gates/oracle-parity-v1/formal-1/axioms.log',
    'gates/oracle-parity-v1/formal-2/OracleParity.lean',
    'gates/oracle-parity-v1/formal-2/OracleParity.olean',
    'gates/oracle-parity-v1/formal-2/compile.log', 'gates/oracle-parity-v1/formal-2/axioms.log',
    'services/ai/runtime.py', 'services/ai/entry.py', 'services/ai/protocol.py', 'services/ai/journal.py', 'services/ai/bridge.py',
    'spec/staged-public-cutover.json', 'formal/Allow/StagedPublicCutover.lean',
    'gates/deployment/cutover-v1/council-disposition.json',
    'gates/deployment/cutover-v1/formal-report.json', 'docs/staged-public-cutover.md',
)


def regular(path):
    """Require a regular file and reject all symlink path components."""
    path = Path(os.path.abspath(path))
    if any(p.is_symlink() for p in (path, *path.parents)) or not path.is_file():
        raise ValueError('Missing, linked or nonregular package input: ' + str(path))
    return path


def safe_name(name):
    """Reject path escape and private/runtime payload names."""
    path = Path(name)
    if path.is_absolute() or '..' in path.parts or any(part in FORBIDDEN for part in path.parts):
        raise ValueError('Forbidden package member: ' + name)
    if any(part.endswith(('.pyc', '.pem', '.key', '.dump', '.checkpoint', '.pt', '.pth')) for part in path.parts):
        raise ValueError('Forbidden private/binary member: ' + name)


def collect(root, target, frontend):
    """Enumerate narrow source families and compiled outputs, excluding ambient state."""
    members = {}

    def add(name, source):
        safe_name(name)
        if name in members:
            raise ValueError('Duplicate member: ' + name)
        members[name] = regular(source)

    for name in FIXED:
        add(name, root / name)
    add('README.md', root / 'deploy/README.md')
    module_names = ('retrieval/allow_documents/lifecycle.py', 'retrieval/allow_documents/__init__.py', 'retrieval/allow_documents/cli.py', 'retrieval/allow_documents/context_lease.py', 'retrieval/allow_documents/identifiers.py', 'retrieval/allow_documents/identity.py', 'retrieval/allow_documents/migration.py', 'retrieval/allow_documents/store.py', 'retrieval/allow_documents/wire.py', 'retrieval/allow_retrieval/__init__.py', 'retrieval/allow_retrieval/cli.py', 'retrieval/allow_retrieval/common.py', 'retrieval/allow_retrieval/corpus.py', 'retrieval/allow_retrieval/database.py', 'retrieval/allow_retrieval/embedding.py', 'retrieval/allow_retrieval/evaluation.py', 'retrieval/allow_retrieval/importer.py', 'retrieval/allow_retrieval/journal.py', 'retrieval/allow_retrieval/manage.py', 'retrieval/allow_retrieval/migration.py', 'retrieval/allow_retrieval/promotion.py', 'retrieval/allow_retrieval/rag.py', 'retrieval/allow_retrieval/ranking.py', 'retrieval/allow_retrieval/sql_connections.py', 'retrieval/allow_retrieval/sql_context_control.py', 'retrieval/allow_retrieval/sql_context_identity.py', 'retrieval/allow_retrieval/sql_context_journal.py', 'retrieval/allow_retrieval/sql_context_lease.py', 'retrieval/allow_retrieval/sql_context_observer.py', 'retrieval/allow_retrieval/sql_context_protocol.py', 'retrieval/allow_retrieval/sql_guard.py', 'retrieval/allow_retrieval/sql_image.py', 'retrieval/allow_retrieval/sql_image_config.py', 'retrieval/allow_retrieval/sql_image_init.py', 'retrieval/allow_retrieval/sql_inventory.py', 'retrieval/allow_retrieval/sql_proxy.py', 'retrieval/allow_retrieval/training.py')
    module_names += tuple('retrieval/allow_ai/' + name for name in (
        '__init__.py', 'workflow.py', 'types.py', 'provider.py', 'journal.py', 'wire.py',
        'verification.py', 'verifier_worker.py', 'demo.py'))
    for name in module_names:
        add(name, root / name)
    for name in ('deploy/configure.py', 'deploy/probe_public.py', 'deploy/windows/Start-Tunnel.ps1',
                 'deploy/windows/Install-Site.ps1', 'deploy/windows/Start-Wsl.ps1', 'deploy/windows/Test-Wsl.ps1', 'deploy/linux/setup.py', 'deploy/linux/service.py', 'deploy/linux/trust.py', 'deploy/linux/wsl_keepalive.py',
                 'deploy/linux/public_guard.py', 'deploy/linux/check_public.py', 'deploy/linux/ai_runtime.py'):
        add(name, root / name)
    for source in sorted((target / 'classes').rglob('*')):
        if source.is_file() and 'static' not in source.relative_to(target / 'classes').parts:
            add('backend/target/' + str(source.relative_to(target)), source)
    for source in sorted((target / 'dependency').glob('*.jar')):
        add('backend/target/dependency/' + source.name, source)
    add('backend/target/solver/alloy.jar', target / 'solver/alloy.jar')
    for source in sorted(frontend.rglob('*')):
        if source.is_file():
            if source.suffix not in ('.html', '.js', '.css', '.svg', '.png', '.ico', '.woff', '.woff2', '.txt'):
                raise ValueError('Unexpected frontend artifact: ' + str(source))
            add('backend/target/classes/static/' + str(source.relative_to(frontend)), source)
    required = ('backend/target/classes/dev/allow/backend/AllowApplication.class',
                'backend/target/classes/static/index.html', 'deploy/linux/setup.py', 'deploy/linux/service.py', 'deploy/linux/trust.py')
    if any(name not in members for name in required) or not list((target / 'dependency').glob('*.jar')):
        raise ValueError('Incomplete application build')
    parser_lock = json.loads((root / 'config/sqlean-parser-lock.json').read_text())
    if hash_file(members['.tools/sqlean/sqlean_pg_grammar']) != parser_lock['binary_sha256']:
        raise ValueError('Pinned parser mismatch')
    if hash_file(members['scripts/warm_worker_image.py']) != '85f217246b6abeab699249f74e97abab586822678e7b573bbf5690588072dca0':
        raise ValueError('Pinned worker helper mismatch')
    verify_ai_evidence(members)
    verify_block_evidence(members)
    verify_parity_evidence(members)
    verify_access_request_evidence(members)
    return members


def verify_access_request_evidence(members):
    """Bind the intake contract and finite proof to all six exact council approvals."""
    gate = 'gates/ai-access-request-v1/'
    report = json.loads(members[gate + 'formal-report.json'].read_text())
    council = json.loads(members[gate + 'council-disposition.json'].read_text())
    contract = hash_file(members['spec/ai-access-request.json'])
    proof = hash_file(members['formal/Allow/AiAccessRequest.lean'])
    if (report['contract_sha256'], report['proof_sha256']) != (contract, proof):
        raise ValueError('Access-request proof binding mismatch')
    if (council['contract_sha256'], council['proof_sha256'], council['formal_report_sha256']) != (
            contract, proof, hash_file(members[gate + 'formal-report.json'])):
        raise ValueError('Access-request council binding mismatch')
    expected = sorted(['gpt-6.1-terra'] * 2 + ['gpt-6.1-sol'] * 2 + ['gpt-6-astra'] * 2)
    reviewers = council['reviewers']
    if (council['decision'] != 'APPROVED_FOR_IMPLEMENTATION' or council['production_edits_at_gate']
            or sorted(item['model'] for item in reviewers) != expected
            or len({item['agent'] for item in reviewers}) != 6
            or any(item['decision'] != 'APPROVE' or not item['exact_hash_confirmed'] for item in reviewers)):
        raise ValueError('Access-request requires six exact council approvals')


def verify_ai_evidence(members):
    """Bind each included finite-policy report to all of its exact inputs."""
    for gate in ('ai-native-v1', 'ai-langgraph-v1', 'ai-system-v1'):
        report = json.loads(members['gates/' + gate + '/formal-report.json'].read_text())
        for name, expected in report['sha256'].items():
            if name not in members or hash_file(members[name]) != expected:
                raise ValueError('AI evidence mismatch: ' + name)


def verify_block_evidence(members):
    """Bind the block supplement and both independent compiler/axiom outputs."""
    gate = 'gates/block-workbench-v1/'
    report = json.loads(members[gate + 'formal-report.json'].read_text())
    entries = [report['contract'], report['proof'], report['claim_map']]
    for entry in entries:
        if hash_file(members[entry['path']]) != entry['sha256']:
            raise ValueError('Block-workbench evidence mismatch: ' + entry['path'])
    output_names = {'BlockWorkbench.lean': 'source_sha256', 'BlockWorkbench.olean': 'olean_sha256',
                    'Audit.lean': 'audit_source_sha256', 'compile.log': 'compile_log_sha256',
                    'axioms.log': 'axiom_log_sha256'}
    for build in report['builds']:
        for name, key in output_names.items():
            if hash_file(members[build['directory'] + '/' + name]) != build[key]:
                raise ValueError('Block-workbench proof build mismatch')
    council = json.loads(members[gate + 'council-disposition.json'].read_text())
    if council['contract_sha256'] != report['contract']['sha256'] or len(council['reviewers']) != 6:
        raise ValueError('Block-workbench council binding mismatch')


def hash_file(path):
    """Stream SHA256 without buffering jars or parser executables."""
    with path.open('rb') as stream:
        return hashlib.file_digest(stream, 'sha256').hexdigest()


def verify_parity_evidence(members):
    """Require the oracle contract, proof builds and six approvals to retain exact bindings."""
    gate = 'gates/oracle-parity-v1/'
    report = json.loads(members[gate + 'formal-report.json'].read_text())
    council = json.loads(members[gate + 'council-disposition.json'].read_text())
    contract = hash_file(members['spec/oracle-parity.json'])
    if report['contract_sha256'] != contract or council['contract_sha256'] != contract:
        raise ValueError('Oracle parity contract binding mismatch')
    if report['proof_sha256'] != hash_file(members['formal/Allow/OracleParity.lean']):
        raise ValueError('Oracle parity proof binding mismatch')
    if council['formal_report_sha256'] != hash_file(members[gate + 'formal-report.json']):
        raise ValueError('Oracle parity council report mismatch')
    models = sorted(item['model'] for item in council['reviewers'] if item['decision'] == 'APPROVE')
    if models != sorted(['gpt-6.1-terra', 'gpt-6.1-sol', 'gpt-6-astra'] * 2):
        raise ValueError('Oracle parity requires six exact council approvals')
    if len(report['builds']) != 2:
        raise ValueError('Oracle parity requires two proof builds')
    for build in report['builds']:
        for name, expected in build['hashes'].items():
            if hash_file(members[build['directory'] + '/' + name]) != expected:
                raise ValueError('Oracle parity proof build mismatch')



def member_info(name):
    """Normalize every shipped Unix file mode independently of source permissions."""
    info = zipfile.ZipInfo(name, date_time=(2026, 11, 4, 0, 0, 0))
    info.create_system = 3
    mode = 0o755 if name == '.tools/sqlean/sqlean_pg_grammar' else 0o644
    info.external_attr = (0o100000 | mode) << 16
    info.compress_type = zipfile.ZIP_DEFLATED
    return info


def write_member(archive, name, source):
    """Stream a regular source into its fixed-mode archive entry."""
    with source.open('rb') as incoming, archive.open(member_info(name), 'w') as outgoing:
        shutil.copyfileobj(incoming, outgoing, length=1048576)


def build(root, target, frontend, output):
    """Write a new archive atomically with deterministic names and a bound manifest."""
    members = collect(root, target, frontend)
    manifest = {'schema': 1, 'id': 'allow-iis-linux-ai-accounts-candidate-v9',
                'scope': 'Private-transfer PRIVATE/ANONYMOUS deployment candidate. Operators can enable AI for temporary workspaces through accounts or one-use passes. Native Windows/WSL/IIS and public exposure acceptance remain OPEN.',
                'access_modes': ['PRIVATE', 'ANONYMOUS'], 'ai_default': 'OFF',
                'ai_requires_operator_opt_in': True, 'anonymous_ai_access_methods': ['WORKSPACE_PASS', 'ACCOUNT'],
                'native_target_acceptance': 'OPEN',
                'files': {name: hash_file(source) for name, source in sorted(members.items())}}
    raw = (json.dumps(manifest, indent=2, sort_keys=True) + '\n').encode()
    output = Path(os.path.abspath(output))
    if output.exists() or output.is_symlink():
        raise ValueError('Output must be a new path')
    if any(p.is_symlink() for p in output.parents):
        raise ValueError('Linked output parent rejected')
    output.parent.mkdir(parents=True, exist_ok=True)
    fd = os.open(output, os.O_WRONLY | os.O_CREAT | os.O_EXCL | os.O_NOFOLLOW, 0o600)
    try:
        with os.fdopen(fd, 'wb') as stream, zipfile.ZipFile(stream, 'w', zipfile.ZIP_DEFLATED) as archive:
            for name, source in sorted(members.items()):
                write_member(archive, name, source)
            archive.writestr(member_info('MANIFEST.json'), raw)
            archive.writestr(member_info('MANIFEST.sha256'), hashlib.sha256(raw).hexdigest() + '  MANIFEST.json\n')
        with zipfile.ZipFile(output) as archive:
            for name, expected in manifest['files'].items():
                if hashlib.sha256(archive.read(name)).hexdigest() != expected:
                    raise ValueError('Post-write package mismatch')
        checksum = output.with_suffix(output.suffix + '.sha256')
        checksum_fd = os.open(checksum, os.O_WRONLY | os.O_CREAT | os.O_EXCL | os.O_NOFOLLOW, 0o600)
        with os.fdopen(checksum_fd, 'w') as stream:
            stream.write(hash_file(output) + '  ' + output.name + '\n')
    except BaseException:
        output.unlink(missing_ok=True)
        raise
    return {'package': str(output), 'sha256': hash_file(output), 'files': len(members), 'bytes': output.stat().st_size}


def main():
    """Require isolated backend/frontend build paths and a fresh output location."""
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--backend-target', type=Path, required=True)
    parser.add_argument('--frontend-dist', type=Path, required=True)
    parser.add_argument('--output', type=Path, required=True)
    args = parser.parse_args()
    print(json.dumps(build(ROOT, args.backend_target, args.frontend_dist, args.output), indent=2))


if __name__ == '__main__':
    main()
