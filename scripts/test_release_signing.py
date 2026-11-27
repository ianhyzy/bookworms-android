"""Check the release-key setup's refusal and secret handling without keytool, op, or gh."""

import importlib.util
import json
from pathlib import Path
import subprocess
import unittest
from unittest.mock import patch

SCRIPT = Path(__file__).with_name('setup-release-signing.py')
SPEC = importlib.util.spec_from_file_location('setup_release_signing', SCRIPT)
setup = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(setup)


class FakeTools:
    """Answers each command as keytool, op, or gh would, and records what it was given."""

    def __init__(self, secrets=(), item=False):
        self.secrets, self.item, self.calls = list(secrets), item, []

    def __call__(self, command, input=None, env=None, capture_output=True, text=True):
        self.calls.append((command, input, env))
        out, code = '', 0
        if command[:3] == ['gh', 'secret', 'list']:
            out = json.dumps([{'name': name} for name in self.secrets])
        elif command[1:3] == ['item', 'get']:
            code = 0 if self.item else 1
        elif '-genkeypair' in command:
            Path(command[command.index('-keystore') + 1]).write_bytes(b'fake keystore')
        elif '-list' in command:
            out = 'Certificate fingerprints:\n\t SHA256: AA:BB\n'
        return subprocess.CompletedProcess(command, code, out, '')


class SetupReleaseSigningTest(unittest.TestCase):
    def run_setup(self, tools, *argv):
        with patch.object(setup.subprocess, 'run', tools), \
                patch.object(setup, 'toolchain_env', lambda: {'JAVA_HOME': '/jdk'}), \
                patch('builtins.print'):
            setup.main(list(argv))

    def test_refuses_existing_secret_or_item(self):
        for tools in (FakeTools(secrets=[setup.PASSWORD_SECRET]), FakeTools(item=True)):
            with self.assertRaises(SystemExit):
                self.run_setup(tools)
            self.assertFalse(any('-genkeypair' in command for command, _, _ in tools.calls))

    def test_secrets_never_appear_in_arguments(self):
        tools = FakeTools()
        self.run_setup(tools)
        password = next(env['BOOKWORMS_RELEASE_KEYSTORE_PASSWORD'] for command, _, env in tools.calls
                        if '-genkeypair' in command)
        for command, _, _ in tools.calls:
            self.assertFalse(any(password in part for part in command))
        stdin = {command[3]: value for command, value, _ in tools.calls if command[:3] == ['gh', 'secret', 'set']}
        self.assertEqual(stdin[setup.PASSWORD_SECRET], password)
        self.assertEqual(stdin[setup.KEYSTORE_SECRET], 'ZmFrZSBrZXlzdG9yZQ==')
        created = next(value for command, value, _ in tools.calls if command[1:3] == ['item', 'create'])
        self.assertIn(password, created)

    def test_replace_archives_the_old_item(self):
        tools = FakeTools(secrets=[setup.KEYSTORE_SECRET], item=True)
        self.run_setup(tools, '--replace')
        self.assertTrue(any(command[1:3] == ['item', 'delete'] and '--archive' in command
                            for command, _, _ in tools.calls))


if __name__ == '__main__':
    unittest.main()
