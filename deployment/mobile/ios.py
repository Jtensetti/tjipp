#!/usr/bin/env python3
"""Archive and export locally with Xcode 26. No upload or account changes."""
import argparse
import hashlib
import os
from pathlib import Path
import plistlib
import re
import subprocess as sp
import tempfile

import transport

ROOT = transport.ROOT
BUNDLE = 'se.openid.PassportCapture'
METADATA = Path(__file__).parent / 'metadata/sv'


def check_metadata():
    for field, limit in [('name', 30), ('subtitle', 30), ('promotional_text', 170),
                         ('description', 4000), ('keywords', 100)]:
        value = (METADATA / f'{field}.txt').read_text(encoding='utf-8').strip()
        length = len(value.encode('utf-8')) if field == 'keywords' else len(value)
        if not 0 < length <= limit:
            raise ValueError(f'Check {field}, size {length} (max {limit})')


def check_app(info, entitlements, team, version, build):
    if (info.get('CFBundleIdentifier') != BUNDLE or info.get('CFBundleShortVersionString') != version
            or info.get('CFBundleVersion') != build or info.get('CFBundleDisplayName') != 'Tjipp'
            or not re.fullmatch(r'iphoneos26(\.\d+)*', info.get('DTSDKName', ''))):
        raise ValueError('Wrong identifier, version, name or SDK')
    if (entitlements.get('com.apple.developer.team-identifier') != team
            or entitlements.get('application-identifier') != f'{team}.{BUNDLE}'
            or entitlements.get('get-task-allow', False) is not False
            or entitlements.get('com.apple.developer.devicecheck.appattest-environment') != 'production'
            or 'TAG' not in entitlements.get('com.apple.developer.nfc.readersession.formats', [])):
        raise ValueError('Unexpected exported app entitlements')


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--team', required=True, help='Apple Developer team ID')
    parser.add_argument('--version', required=True, help='Expected marketing version in the project')
    parser.add_argument('--build', required=True, help='Expected build number in the project')
    args = parser.parse_args()
    if not (re.fullmatch('[A-Z0-9]{10}', args.team)
            and re.fullmatch(r'\d+\.\d+\.\d+', args.version) and re.fullmatch('[1-9][0-9]*', args.build)):
        parser.error('Invalid team, version or build number')
    check_metadata()
    plist = transport.check()
    if not sp.check_output(['xcodebuild', '-version'], text=True).startswith('Xcode 26.'):
        parser.error('Select Xcode 26 with DEVELOPER_DIR')
    os.umask(0o077)
    output = ROOT / '.local/mobile' / f'ios-{args.version}-{args.build}'
    output.mkdir(parents=True, exist_ok=False)
    options = dict(method='app-store-connect', destination='export', teamID=args.team,
                   signingStyle='automatic', manageAppVersionAndBuildNumber=False, uploadSymbols=True)
    export = output / 'ExportOptions.plist'
    export.write_bytes(plistlib.dumps(options))
    config = output / 'TjippRelease.plist'
    config.write_bytes(plist)
    archive = output / 'Tjipp.xcarchive'
    common = ['-project', ROOT / 'ios/PassportCapture.xcodeproj', '-scheme', 'PassportCapture',
              '-clonedSourcePackagesDirPath', output / 'packages', '-onlyUsePackageVersionsFromResolvedFile']
    sp.run(['xcodebuild', '-resolvePackageDependencies', *common], check=True)
    sp.run(['xcodebuild', *common, '-disableAutomaticPackageResolution', '-configuration', 'Release',
            '-destination', 'generic/platform=iOS', '-derivedDataPath', output / 'build',
            '-archivePath', archive, f'DEVELOPMENT_TEAM={args.team}', f'INFOPLIST_FILE={config}',
            'APP_ATTEST_ENVIRONMENT=production', 'archive'], check=True)
    transport.verify_plist(archive / 'Products/Applications/PassportCapture.app/Info.plist')
    sp.run(['xcodebuild', '-exportArchive', '-archivePath', archive, '-exportOptionsPlist', export,
            '-exportPath', output / 'export'], check=True)
    ipa, = (output / 'export').glob('*.ipa')
    with tempfile.TemporaryDirectory(dir=output) as temp:
        sp.run(['ditto', '-x', '-k', ipa, temp], check=True)
        app, = (Path(temp) / 'Payload').glob('*.app')
        sp.run(['codesign', '--verify', '--strict', '--deep', app], check=True)
        entitlements = plistlib.loads(sp.check_output(['codesign', '-d', '--entitlements', '-', app]))
        check_app(transport.verify_plist(app / 'Info.plist'), entitlements, args.team, args.version, args.build)
        if not (app / 'PrivacyInfo.xcprivacy').is_file():
            raise ValueError('The IPA is missing the app privacy manifest')
        profile = plistlib.loads(sp.check_output(['security', 'cms', '-D', '-i', app / 'embedded.mobileprovision']))
        if ('ProvisionedDevices' in profile or profile.get('ProvisionsAllDevices')
                or profile['Entitlements'].get('get-task-allow', False)
                or args.team not in profile['TeamIdentifier']):
            raise ValueError('Expected an App Store distribution profile')
    digest = hashlib.sha256(ipa.read_bytes()).hexdigest()
    (ipa.parent / 'SHA256SUMS').write_text(f'{digest}  {ipa.name}\n', encoding='utf-8')
    print(f'Verified local export: {ipa}')


if __name__ == '__main__':
    main()
