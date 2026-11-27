#!/usr/bin/env python3
"""Create the GitHub release signing key once, on the owner's Mac.

Creates a PKCS12 keystore with `keytool` and a random password, saves both to 1Password with `op`,
and sets the repository secrets that `.github/workflows/release.yml` reads with `gh secret set`.
Passwords and key bytes travel only through standard input and environment variables, never
through command arguments or output. The script prints the certificate's SHA-256 fingerprint,
which is public.

The key is separate from the retired Google Play upload key. Replacing it means installed copies
can't update in place, so the script refuses to replace an existing 1Password item or secret
unless `--replace` is passed; `--replace` archives the old item instead of deleting it.
"""
import argparse
import base64
import json
import os
from pathlib import Path
import secrets
import subprocess
import sys
import tempfile

from android_env import toolchain_env

ALIAS = 'bookworms-release'  # app/build.gradle.kts uses the same alias.
ITEM = 'Bookworms Android release key'
KEYSTORE_SECRET = 'BOOKWORMS_RELEASE_KEYSTORE_BASE64'
PASSWORD_SECRET = 'BOOKWORMS_RELEASE_KEYSTORE_PASSWORD'


def run(command, stdin=None, env=None, check=True):
    """Runs a command with captured output, so nothing it prints reaches the terminal."""
    result = subprocess.run(command, input=stdin, env=env, capture_output=True, text=True)
    if check and result.returncode:
        # The commands here never echo a password, so their error text is safe to show.
        sys.exit(f'{Path(command[0]).name} failed:\n{result.stderr.strip()}')
    return result


def existing_secrets(repo):
    listed = run(['gh', 'secret', 'list', '--repo', repo, '--json', 'name']).stdout
    return {entry['name'] for entry in json.loads(listed)} & {KEYSTORE_SECRET, PASSWORD_SECRET}


def item_exists(op, vault):
    """Whether the key's item exists. Any other failure, such as a declined 1Password prompt or two
    items with the item's title, stops the script rather than reading as a missing item."""
    result = run([op, 'item', 'get', ITEM, '--vault', vault, '--format', 'json'], check=False)
    if result.returncode == 0:
        return True
    if "isn't an item" in result.stderr:
        return False
    sys.exit(f'op failed:\n{result.stderr.strip()}')


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    parser.add_argument('--repo', default='ianhyzy/bookworms-android')
    parser.add_argument('--vault', default='Private', help='1Password vault for the key (default: Private)')
    parser.add_argument('--op', default='op')
    parser.add_argument('--replace', action='store_true',
                        help='Replace an existing key; installed copies then need a reinstall.')
    args = parser.parse_args(argv)

    found = existing_secrets(args.repo)
    has_item = item_exists(args.op, args.vault)
    if (found or has_item) and not args.replace:
        what = sorted(found) + ([f'1Password item "{ITEM}"'] if has_item else [])
        sys.exit('A release key already exists (' + ', '.join(what) + '). Replacing it stops installed '
                 'copies from updating in place; pass --replace only if that is intended.')

    java_home = toolchain_env().get('JAVA_HOME')
    if not java_home:
        sys.exit('Install Android Studio or set JAVA_HOME to a JDK.')
    keytool = str(Path(java_home) / 'bin/keytool')
    password = secrets.token_urlsafe(32)
    env = dict(os.environ, BOOKWORMS_RELEASE_KEYSTORE_PASSWORD=password)

    with tempfile.TemporaryDirectory(prefix='bookworms-release-key-') as folder:
        keystore = Path(folder) / 'bookworms-release.p12'
        run([keytool, '-genkeypair', '-noprompt', '-storetype', 'PKCS12', '-keystore', str(keystore),
             '-alias', ALIAS, '-keyalg', 'RSA', '-keysize', '4096', '-validity', '10950',
             '-dname', 'CN=Bookworms for Android TV',
             '-storepass:env', 'BOOKWORMS_RELEASE_KEYSTORE_PASSWORD'], env=env)
        listing = run([keytool, '-list', '-v', '-keystore', str(keystore), '-alias', ALIAS,
                       '-storepass:env', 'BOOKWORMS_RELEASE_KEYSTORE_PASSWORD'], env=env).stdout
        fingerprint = next((line.split(':', 1)[1].strip() for line in listing.splitlines()
                            if line.strip().startswith('SHA256:')), 'unknown')

        # 1Password first: once the secrets exist, the item is the only other copy of the key.
        if has_item:
            run([args.op, 'item', 'delete', ITEM, '--vault', args.vault, '--archive'])
        template = json.dumps({
            'title': ITEM, 'category': 'PASSWORD',
            'fields': [{'id': 'password', 'type': 'CONCEALED', 'purpose': 'PASSWORD',
                        'label': 'password', 'value': password},
                       {'id': 'notesPlain', 'type': 'STRING', 'purpose': 'NOTES', 'label': 'notesPlain',
                        'value': f'GitHub release signing key for {args.repo}. Alias {ALIAS}. '
                                 f'Certificate SHA-256 {fingerprint}.'}],
        })
        run([args.op, 'item', 'create', '--vault', args.vault, '-', f'keystore[file]={keystore}'],
            stdin=template)

        encoded = base64.b64encode(keystore.read_bytes()).decode()
        for name, value in ((KEYSTORE_SECRET, encoded), (PASSWORD_SECRET, password)):
            result = run(['gh', 'secret', 'set', name, '--repo', args.repo], stdin=value, check=False)
            if result.returncode:
                # The secrets may now disagree, and the saved item makes a plain rerun refuse.
                sys.exit(f'gh secret set {name} failed:\n{result.stderr.strip()}\n'
                         'The key is saved in 1Password. Run this script again with --replace.')

    print(f'Saved the release key to 1Password ("{ITEM}" in {args.vault}) and set '
          f'{KEYSTORE_SECRET} and {PASSWORD_SECRET} on {args.repo}.')
    print(f'Certificate SHA-256: {fingerprint}')


if __name__ == '__main__':
    main()
