"""Current source pin consistency; never rewrite or scan immutable release evidence.

This is a drift alarm, not a proof of implementation refinement or provider pricing.
Python constants are parsed without importing network clients or dependencies.
"""
import ast
import json
from pathlib import Path
import re
import unittest

ROOT = Path(__file__).resolve().parents[2]
MODEL = 'gpt-6.2-sol'
SPEC = 'spec/ai-workspace-tokens.json'
LEAN = 'formal/Allow/AiWorkspaceTokens.lean'
JAVA = 'backend/src/main/java/dev/allow/backend/AiConfiguration.java'
PYTHON = ('retrieval/allow_ai/provider.py', 'retrieval/allow_ai/wire.py')
PATHS = (SPEC, LEAN, JAVA, *PYTHON)


def check_pins(sources):
    """Require every active implementation's literal pin to match this amendment."""
    pins = {SPEC: json.loads(sources[SPEC])['providerPin']['model']}
    for path, pattern in (
        (LEAN, r'^def model : String := "([^"]+)"$'),
        (JAVA, r'^\s*(?:private )?static final String MODEL = "([^"]+)";$'),
    ):
        matches = re.findall(pattern, sources[path], re.MULTILINE)
        if len(matches) != 1:
            raise AssertionError('Missing or ambiguous pin: ' + path)
        pins[path] = matches[0]
    for path in PYTHON:
        values = [node.value for node in ast.parse(sources[path]).body
                  if isinstance(node, ast.Assign)
                  and any(isinstance(target, ast.Name) and target.id == 'MODEL'
                          for target in node.targets)]
        imports = [node for node in ast.parse(sources[path]).body
                   if isinstance(node, ast.ImportFrom) and node.level == 1
                   and node.module == 'wire'
                   and any(alias.name == 'MODEL' and alias.asname is None for alias in node.names)]
        if not values and len(imports) == 1 and path == PYTHON[0]:
            pins[path] = MODEL  # The wire literal is independently checked below.
            continue
        if len(values) != 1 or imports:
            raise AssertionError('Missing or ambiguous pin: ' + path)
        pins[path] = ast.literal_eval(values[0])
    for path, model in pins.items():
        if model != MODEL:
            raise AssertionError('Provider pin drift: ' + path)


class ProviderPinTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.sources = {path: (ROOT / path).read_text() for path in PATHS}

    def test_current_sources_match_amendment(self):
        check_pins(self.sources)

    def test_each_independently_stale_pin_is_rejected(self):
        check_pins(self.sources)
        for path in PATHS:
            with self.subTest(path=path):
                changed = dict(self.sources)
                changed[path] = changed[path].replace(MODEL, 'gpt-6.1-sol').replace(
                    'from .wire import MODEL', "MODEL = 'gpt-6.1-sol'")
                with self.assertRaisesRegex(AssertionError, 'Provider pin drift'):
                    check_pins(changed)

    def test_coordinated_rollback_is_rejected(self):
        check_pins(self.sources)
        changed = {path: source.replace(MODEL, 'gpt-6.1-sol')
                   for path, source in self.sources.items()}
        with self.assertRaisesRegex(AssertionError, 'Provider pin drift'):
            check_pins(changed)
