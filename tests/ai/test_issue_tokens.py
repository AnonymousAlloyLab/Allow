"""Operator distribution tests using only ephemeral credentials."""
import hashlib
import json
import os
from pathlib import Path
import sys
import tempfile
import time
import unittest

sys.path.insert(0, str(Path(__file__).resolve().parents[2] / 'scripts'))
from issue_ai_tokens import issue


class IssuanceTest(unittest.TestCase):
    def test_batch_is_private_unique_and_digest_only(self):
        with tempfile.TemporaryDirectory() as directory:
            base = Path(directory)
            output = base / 'delivery' / 'passes.json'
            start = int(time.time())
            expiry = issue(base / 'grants', output, 3, 7)
            batch = json.loads(output.read_text())
            self.assertEqual(batch['expiresAtUnix'], expiry)
            self.assertGreaterEqual(expiry, start + 7 * 86400)
            self.assertEqual(len(set(batch['tokens'])), 3)
            self.assertEqual(output.stat().st_mode & 0o777, 0o600)
            for token in batch['tokens']:
                self.assertRegex(token, r'^allow_ai_[A-Za-z0-9_-]{43}$')
                marker = base / 'grants' / hashlib.sha256(token.encode('ascii')).hexdigest()
                self.assertEqual(marker.read_text(), f'{expiry}\n')
                self.assertEqual(marker.stat().st_mode & 0o777, 0o600)
            before = set((base / 'grants').iterdir())
            with self.assertRaises(FileExistsError):
                issue(base / 'grants', output, 2, 1)
            self.assertEqual(before, set((base / 'grants').iterdir()))
            self.assertEqual(json.loads(output.read_text()), batch)

    def test_public_or_linked_paths_are_refused(self):
        with tempfile.TemporaryDirectory() as directory:
            base = Path(directory)
            (base / 'loose').mkdir()
            os.chmod(base / 'loose', 0o755)
            (base / 'alias').symlink_to(base / 'loose', target_is_directory=True)
            for invalid in ['loose', 'alias']:
                with self.assertRaises(ValueError):
                    issue(base / invalid, base / 'delivery' / 'passes', 1, 1)
            with self.assertRaises(ValueError):
                issue(base / 'markers', base / 'markers' / 'passes', 1, 1)
