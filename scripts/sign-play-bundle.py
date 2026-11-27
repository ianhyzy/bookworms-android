#!/usr/bin/env python3
"""Sign an unsigned release AAB with the Play upload key on macOS; keep its password in login Keychain."""
import argparse
import ctypes
import hashlib
import os
from pathlib import Path
import secrets
import subprocess
import sys
import tempfile
import zipfile

from android_env import toolchain_env

ROOT = Path(__file__).resolve().parent.parent
KEYSTORE = ROOT / '.local/signing/bookworms-upload.p12'
SERVICE = b'gay.ian.bookworms.play-upload'
ACCOUNT = b'bookworms-upload'
ALIAS = 'bookworms-upload'


def keychain(password=None):
    security = ctypes.CDLL('/System/Library/Frameworks/Security.framework/Security')
    if password is not None:
        encoded = password.encode()
        add = security.SecKeychainAddGenericPassword
        add.argtypes = [ctypes.c_void_p, ctypes.c_uint32, ctypes.c_char_p,
                        ctypes.c_uint32, ctypes.c_char_p, ctypes.c_uint32,
                        ctypes.c_char_p, ctypes.c_void_p]
        add.restype = ctypes.c_int32
        status = add(None, len(SERVICE), SERVICE, len(ACCOUNT), ACCOUNT,
                     len(encoded), encoded, None)
        if status:
            raise RuntimeError(f'Could not save upload password to Keychain (OSStatus {status}).')
        return None
    find = security.SecKeychainFindGenericPassword
    find.argtypes = [ctypes.c_void_p, ctypes.c_uint32, ctypes.c_char_p,
                     ctypes.c_uint32, ctypes.c_char_p,
                     ctypes.POINTER(ctypes.c_uint32), ctypes.POINTER(ctypes.c_void_p),
                     ctypes.c_void_p]
    find.restype = ctypes.c_int32
    length, data = ctypes.c_uint32(), ctypes.c_void_p()
    status = find(None, len(SERVICE), SERVICE, len(ACCOUNT), ACCOUNT,
                  ctypes.byref(length), ctypes.byref(data), None)
    if status == -25300:
        return None
    if status:
        raise RuntimeError(f'Could not read upload password from Keychain (OSStatus {status}).')
    try:
        return ctypes.string_at(data, length.value).decode()
    finally:
        free = security.SecKeychainItemFreeContent
        free.argtypes = [ctypes.c_void_p, ctypes.c_void_p]
        free.restype = ctypes.c_int32
        free(None, data)


def run(command, env=None):
    result = subprocess.run(command, env=env, text=True, capture_output=True)
    if result.returncode:
        raise RuntimeError(f'{Path(command[0]).name} failed:\n{result.stdout}{result.stderr}')
    return result.stdout + result.stderr


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('bundle', type=Path)
    parser.add_argument('output', type=Path)
    parser.add_argument('--initialize', action='store_true',
                        help='Create the first upload key only for a never-uploaded app.')
    args = parser.parse_args()
    if sys.platform != 'darwin':
        parser.error('This helper uses macOS Keychain. Use Android Studio signing on other platforms.')
    source, output = args.bundle.resolve(), args.output.resolve()
    if not source.is_file() or source == output or output.exists():
        parser.error('Input must exist; output must be a new, different file.')
    with zipfile.ZipFile(source) as archive:
        if 'BundleConfig.pb' not in archive.namelist():
            parser.error('Input is not an Android App Bundle.')
        if any(n.upper().startswith('META-INF/') and n.upper().endswith(('.SF', '.RSA', '.DSA', '.EC'))
               for n in archive.namelist()):
            parser.error('Input is already signed. Supply the original unsigned release bundle.')
    certificate = output.with_suffix('.upload-certificate.pem')
    if certificate.exists():
        parser.error(f'Refusing to overwrite certificate: {certificate}')
    java_home = toolchain_env().get('JAVA_HOME')
    if not java_home:
        parser.error('Install Android Studio or set JAVA_HOME to a JDK.')
    java_home = Path(java_home)
    keytool, jarsigner = str(java_home / 'bin/keytool'), str(java_home / 'bin/jarsigner')
    password = keychain()
    if args.initialize:
        if KEYSTORE.exists() or password is not None:
            parser.error('Upload signing already exists; never replace it with --initialize.')
        KEYSTORE.parent.mkdir(parents=True, mode=0o700, exist_ok=True)
        KEYSTORE.parent.chmod(0o700)
        password = secrets.token_urlsafe(48)
        env = dict(os.environ, BOOKWORMS_UPLOAD_STOREPASS=password)
        # Preserve a recoverable private key if publication fails after saving its password.
        temp = Path(tempfile.mkdtemp(prefix='new-upload-', dir=KEYSTORE.parent))
        temporary_key = temp / 'upload.p12'
        run([keytool, '-genkeypair', '-noprompt', '-storetype', 'PKCS12',
             '-keystore', str(temporary_key), '-alias', ALIAS,
             '-keyalg', 'RSA', '-keysize', '3072', '-validity', '10950',
             '-dname', 'CN=Bookworms Upload',
             '-storepass:env', 'BOOKWORMS_UPLOAD_STOREPASS'], env)
        temporary_key.chmod(0o600)
        try:
            keychain(password)
        except RuntimeError:
            temporary_key.unlink()
            temp.rmdir()
            raise
        try:
            os.link(temporary_key, KEYSTORE)
        except OSError as error:
            raise RuntimeError(f'Key publication failed. Recover the key from {temporary_key}; '
                               'its password is saved in Keychain.') from error
        temporary_key.unlink()
        temp.rmdir()
    if password is None or not KEYSTORE.is_file():
        parser.error('Upload key or Keychain password missing. Restore both; do not regenerate an existing app key.')
    env = dict(os.environ, BOOKWORMS_UPLOAD_STOREPASS=password)
    # Verify the key/password pair before producing an artifact.
    run([keytool, '-list', '-keystore', str(KEYSTORE), '-storetype', 'PKCS12',
         '-alias', ALIAS, '-storepass:env', 'BOOKWORMS_UPLOAD_STOREPASS'], env)
    output.parent.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(prefix='signing-', dir=output.parent) as temp:
        signed = Path(temp) / 'signed.aab'
        run([jarsigner, '-keystore', str(KEYSTORE), '-storetype', 'PKCS12',
             '-storepass:env', 'BOOKWORMS_UPLOAD_STOREPASS', '-sigalg', 'SHA256withRSA',
             '-digestalg', 'SHA-256', '-signedjar', str(signed), str(source), ALIAS], env)
        # Trust only this upload certificate; self-signed upload certificates are expected.
        run([jarsigner, '-verify', '-strict', '-keystore', str(KEYSTORE),
             '-storetype', 'PKCS12', '-storepass:env', 'BOOKWORMS_UPLOAD_STOREPASS', str(signed)], env)
        with zipfile.ZipFile(source) as original, zipfile.ZipFile(signed) as candidate:
            for item in original.namelist():
                if item != 'META-INF/MANIFEST.MF' and original.read(item) != candidate.read(item):
                    raise RuntimeError(f'Signing changed bundle content: {item}')
        temporary_certificate = Path(temp) / 'upload-certificate.pem'
        run([keytool, '-exportcert', '-rfc', '-keystore', str(KEYSTORE), '-storetype', 'PKCS12',
             '-alias', ALIAS, '-storepass:env', 'BOOKWORMS_UPLOAD_STOREPASS',
             '-file', str(temporary_certificate)], env)
        signed.chmod(0o644)
        temporary_certificate.chmod(0o644)
        # Same-filesystem hard links atomically refuse a destination created during signing.
        os.link(temporary_certificate, certificate)
        try:
            os.link(signed, output)
        except OSError:
            certificate.unlink()
            raise
    print(f'Signed bundle: {output}')
    print(f'SHA-256: {hashlib.sha256(output.read_bytes()).hexdigest()}')
    print(f'Upload certificate: {certificate}')
    print('Password is in login Keychain: gay.ian.bookworms.play-upload / bookworms-upload.')
    print('Back up the upload keystore and password securely before future releases.')


if __name__ == '__main__':
    try:
        main()
    except (OSError, RuntimeError, zipfile.BadZipFile) as error:
        sys.exit(str(error))
