#!/usr/bin/env python3
"""Issue single-use Allow AI passes for independently enrolled temporary workspaces."""
import argparse
import hashlib
import json
import os
from pathlib import Path
import secrets
import stat
import time

ROOT = Path(__file__).resolve().parents[1]


def private_directory(path):
    """Require an external owner-only directory, with no links in its path."""
    if not path.is_absolute() or path.resolve() != path or path.is_relative_to(ROOT):
        raise ValueError('Choose an absolute external directory without symbolic links')
    path.mkdir(mode=0o700, exist_ok=True)
    info = path.stat()
    if not stat.S_ISDIR(info.st_mode) or info.st_uid != os.getuid() or stat.S_IMODE(info.st_mode) != 0o700:
        raise ValueError('The credential directory must be owned by this user with mode 0700')
    for ancestor in path.parents:
        info = ancestor.stat()
        if info.st_uid not in (0, os.getuid()) or (info.st_mode & 0o022 and not
                (info.st_uid == 0 and info.st_mode & stat.S_ISVTX)):
            raise ValueError('Untrusted parent of credential directory')


def create_secret(path, content, created):
    """Exclusively create a private file, including it in rollback before writing."""
    fd = os.open(path, os.O_WRONLY | os.O_CREAT | os.O_EXCL | os.O_NOFOLLOW, 0o600)
    created.append(path)
    with os.fdopen(fd, 'w', encoding='utf-8') as stream:
        stream.write(content)
        stream.flush()
        os.fsync(stream.fileno())


def issue(directory, output, count, days):
    """Store one expiring marker per pass, then publish plaintext in a separate delivery file."""
    if not 1 <= count <= 128 or not 1 <= days <= 30:
        raise ValueError('Issue 1–128 passes for 1–30 days')
    private_directory(directory)
    private_directory(output.parent)
    if output.is_relative_to(directory):
        raise ValueError('Choose a delivery file outside the service grant directory')
    expires = int(time.time()) + days * 86400
    created, tokens = [], []
    try:
        for _ in range(count):
            token = 'allow_ai_' + secrets.token_urlsafe(32)
            name = hashlib.sha256(token.encode('ascii')).hexdigest()
            create_secret(directory / name, f'{expires}\n', created)
            tokens.append(token)
        create_secret(output, json.dumps({'expiresAtUnix': expires, 'tokens': tokens}, indent=2) + '\n', created)
    except BaseException:
        for path in reversed(created):
            path.unlink(missing_ok=True)
        raise
    return expires


def main():
    """Read explicit external destinations without printing any credentials."""
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--grants-directory', type=Path, required=True)
    parser.add_argument('--output', type=Path, required=True)
    parser.add_argument('--count', type=int, default=3)
    parser.add_argument('--days', type=int, default=7)
    args = parser.parse_args()
    expires = issue(args.grants_directory, args.output, args.count, args.days)
    print(f'Issued {args.count} Allow AI passes expiring at Unix time {expires}. Delivery file: {args.output}')


if __name__ == '__main__':
    main()
