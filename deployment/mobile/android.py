#!/usr/bin/env python3
"""Build a release APK and AAB. Sign each locally with its own certificate."""
import argparse
import hashlib
import os
from pathlib import Path
import re
import shutil
import subprocess as sp
import sys
import tempfile
import zipfile

import transport

PROJECT = transport.ROOT / 'android'
PACKAGE = 'se.folkidentitet.tjipp'


def capture(*args):
    return sp.check_output(args, text=True)


def tool(name):
    if os.getenv(name.upper()):
        return os.environ[name.upper()]
    directory = Path(os.environ['ANDROID_HOME']) / 'build-tools'
    return str(directory / os.getenv('ANDROID_BUILD_TOOLS', '35.0.0') / name)


def version():
    gradle = (PROJECT / 'build.gradle').read_text(encoding='utf-8')
    return (re.findall(r"^\s*versionName '(\d+\.\d+\.\d+)'$", gradle, re.M)[0],
            re.findall(r'^\s*versionCode (\d+)$', gradle, re.M)[0])


def checksums(files):
    return ''.join(f'{hashlib.sha256(p.read_bytes()).hexdigest()}  {p.name}\n' for p in files)


def audit(apk, bundle):
    env = dict(os.environ, AAPT=tool('aapt'))
    sp.run(['bash', PROJECT / 'distribution-audit.sh', apk], env=env, check=True)
    name, code = version()
    expected = f"package: name='{PACKAGE}' versionCode='{code}' versionName='{name}'"
    if not capture(tool('aapt'), 'dump', 'badging', apk).startswith(expected):
        raise ValueError('Wrong APK version or application ID')
    fields, _ = transport.settings()
    # AAPT2 can shorten the actual resource path in optimized APKs.
    resources = capture(tool('aapt2'), 'dump', 'resources', apk)
    resource, = re.findall(r'resource (0x[0-9a-f]+) xml/network\s+\(\) \(file\) (res/\S+\.xml)', resources)
    manifest = capture(tool('aapt'), 'dump', 'xmltree', apk, 'AndroidManifest.xml')
    if not re.search(r'android:networkSecurityConfig\(0x[0-9a-f]+\)=@' + resource[0] + r'\b', manifest):
        raise ValueError('Wrong network security resource')
    xml = capture(tool('aapt'), 'dump', 'xmltree', apk, resource[1])
    pins = [transport.API, fields['serverSpki'], fields['serverBackupSpki'],
            transport.REVOKE, fields['revocationSpki'], fields['revocationBackupSpki']]
    if (re.findall(r'C: "([^"]+)"', xml) != pins or xml.count('digest="SHA-256"') != 4
            or xml.count('cleartextTrafficPermitted=(type 0x12)0x0') != 3):
        raise ValueError('Unexpected APK pins or cleartext policy')
    with zipfile.ZipFile(bundle) as z:
        network = z.read('base/res/xml/network.xml')
        if any(text.encode('ascii') not in network for text in pins):
            raise ValueError('Unexpected app bundle network configuration')
        if PACKAGE.encode('ascii') not in z.read('base/manifest/AndroidManifest.xml'):
            raise ValueError('Unexpected app bundle identifier')
    for path, prefix in [(apk, ''), (bundle, 'base/dex/')]:
        with zipfile.ZipFile(path) as z:
            code = [z.read(n) for n in z.namelist() if re.fullmatch(prefix + r'classes\d*\.dex', n)]
            if any(not any(url.encode('ascii') in dex for dex in code)
                   for url in (transport.ORIGIN, transport.URL)):
                raise ValueError(f'Origin or revocation URL missing from {path.name}')


def build(out, files):
    gradle = os.getenv('GRADLE', 'gradle')
    if 'Gradle 8.11.1' not in capture(gradle, '--version').splitlines():
        raise ValueError('Use Gradle 8.11.1')
    flags = [f'-Ptjipp.{k}={v}' for k, v in transport.settings()[0].items()]
    sp.run([gradle, '--no-daemon', '--no-build-cache', '--no-configuration-cache', *flags,
            'clean', 'assembleRelease', 'bundleRelease'], check=True, cwd=PROJECT)
    outputs = PROJECT / 'build/outputs'
    apk, = (outputs / 'apk/release').glob('*-unsigned.apk')
    bundle, = (outputs / 'bundle/release').glob('*.aab')
    audit(apk, bundle)
    out.mkdir(parents=True, exist_ok=False)
    for src, dst in zip((apk, bundle), files):
        shutil.copyfile(src, dst)
    (out / 'SHA256SUMS').write_text(checksums(files), encoding='utf-8')


def key_options(args, role):
    path = Path(getattr(args, role + '_store')).expanduser().resolve(strict=True)
    alias = getattr(args, role + '_alias')
    digest = getattr(args, role + '_sha256').lower().replace(':', '')
    if transport.ROOT in path.parents or not path.is_file() or path.stat().st_mode & 0o077:
        raise ValueError('Use a private keystore outside this checkout with mode 0600')
    if not re.fullmatch('[a-z0-9A-Z][a-z0-9A-Z_.-]*', alias) or not re.fullmatch('[a-f0-9]{64}', digest):
        raise ValueError('Expected a key alias and the SHA-256 fingerprint of its signing certificate')
    return path, alias, digest


def sign(args, out, files, name):
    if not (sys.stdin.isatty() and sys.stderr.isatty()):
        raise ValueError('Use a local terminal for the signing prompts')
    if (out / 'SHA256SUMS').read_text() != checksums(files):
        raise ValueError('Unsigned artifacts changed after build')
    audit(*files)
    apk_store, apk_alias, apk_digest = key_options(args, 'apk')
    upload_store, upload_alias, upload_digest = key_options(args, 'upload')
    if (out / 'signed').exists():
        raise ValueError('Keep the previous signed release intact')
    with tempfile.TemporaryDirectory(dir=out) as folder:
        apk = Path(folder) / f'tjipp-{name}.apk'
        aab = Path(folder) / f'tjipp-{name}.aab'
        signer = tool('apksigner')
        sp.run([signer, 'sign', '--ks', apk_store, '--ks-key-alias', apk_alias, '--v1-signing-enabled',
                'false', '--v2-signing-enabled', 'true', '--v3-signing-enabled', 'true',
                '--v4-signing-enabled', 'false', '--out', apk, files[0]], check=True)
        certs = capture(signer, 'verify', '--print-certs', apk)
        signers = re.findall(r'^Signer #\d+ certificate SHA-256 digest: ([0-9a-f]{64})$', certs, re.M | re.I)
        if [digest.lower() for digest in signers] != [apk_digest]:
            raise ValueError('Unexpected APK signer')
        sp.run(['jarsigner', '-keystore', upload_store, '-signedjar', aab, files[1], upload_alias], check=True)
        sp.run(['jarsigner', '-verify', '-strict', '-keystore', upload_store, aab, upload_alias], check=True)
        certs = capture('keytool', '-J-Duser.language=en', '-J-Duser.country=US', '-printcert', '-jarfile', aab)
        fingerprint = re.search(r'SHA256:\s*([0-9A-Fa-f:]{64,95})', certs)
        if not fingerprint or fingerprint[1].lower().replace(':', '') != upload_digest:
            raise ValueError('Unexpected AAB upload certificate')
        audit(apk, aab)
        (Path(folder) / 'SHA256SUMS').write_text(checksums((apk, aab)), encoding='utf-8')
        Path(folder).rename(out / 'signed')


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    commands = parser.add_subparsers(dest='operation', required=True)
    commands.add_parser('build')
    signing = commands.add_parser('sign')
    for role in ['apk', 'upload']:
        for option in ['store', 'alias', 'sha256']:
            signing.add_argument(f'--{role}-{option}', required=True)
    args = parser.parse_args()
    transport.check()
    os.umask(0o077)
    name, code = version()
    out = transport.ROOT / '.local/mobile' / f'android-{name}-{code}'
    files = [out / f'tjipp-{name}-unsigned.{ext}' for ext in ['apk', 'aab']]
    if args.operation == 'build':
        build(out, files)
    else:
        sign(args, out, files, name)
        out = out / 'signed'
    print(f'Local release artifacts: {out}')


if __name__ == '__main__':
    main()
