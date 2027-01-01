"""Release checks that do not require credentials, phones, Gradle or Xcode."""
from pathlib import Path
from types import SimpleNamespace
import plistlib
import shutil
import tempfile
import unittest
from unittest.mock import patch

import android
import ios
import transport


class MobileTests(unittest.TestCase):
    def test_published_android_properties_match_four_public_keys(self):
        expected = transport.expected()
        self.assertEqual(expected, transport.expected())
        self.assertEqual(expected[0], transport.PROPERTIES.read_bytes())
        fields, _ = transport.settings()
        self.assertEqual(fields['origin'], 'https://api.folkidentitet.se')
        self.assertEqual(fields['revocationUrl'], 'https://sparr.folkidentitet.se/revoke')
        self.assertEqual(len({v for k, v in fields.items() if k.endswith('Spki')}), 4)

    def test_same_pins_and_routes_in_both_apps(self):
        fields, _ = transport.settings()
        plist = plistlib.loads(transport.check())
        pins = plist['NSAppTransportSecurity']['NSPinnedDomains']
        self.assertEqual(plist['TjippRevocationAuthorities'], {fields['origin']: fields['revocationUrl']})
        self.assertNotIn('NSLocalNetworkUsageDescription', plist)
        self.assertEqual(len(pins), 2)
        for host, role in [(transport.API, 'server'), (transport.REVOKE, 'revocation')]:
            self.assertEqual([x['SPKI-SHA256-BASE64'] for x in pins[host]['NSPinnedLeafIdentities']],
                             [fields[role + 'Spki'], fields[role + 'BackupSpki']])

    def test_reject_duplicated_key_across_hosts(self):
        with tempfile.TemporaryDirectory() as d:
            root = Path(d) / 'pins'
            shutil.copytree(transport.PUBLIC_KEYS, root)
            shutil.copyfile(root / transport.API / 'active.pem', root / transport.REVOKE / 'standby.pem')
            with self.assertRaises(ValueError):
                transport.settings(root)

    def test_reject_changed_generated_configuration(self):
        with tempfile.TemporaryDirectory() as d:
            altered = Path(d) / 'release.properties'
            altered.write_bytes(transport.expected()[0].replace(b'/revoke', b'/different'))
            with patch.object(transport, 'PROPERTIES', altered), self.assertRaises(ValueError):
                transport.check()
            plist = Path(d) / 'Info.plist'
            source = plistlib.loads(transport.expected()[1])
            source['NSAppTransportSecurity']['NSAllowsArbitraryLoads'] = True
            plist.write_bytes(plistlib.dumps(source))
            with self.assertRaises(ValueError):
                transport.verify_plist(plist)

    def test_metadata_and_mobile_release_versions(self):
        ios.check_metadata()
        version, build = android.version()
        project = (transport.ROOT / 'ios/scripts/project.py').read_text(encoding='utf-8')
        self.assertIn(f'MARKETING_VERSION = {version}; CURRENT_PROJECT_VERSION = {build};', project)

    def test_reject_in_tree_or_shared_android_keystore(self):
        with tempfile.TemporaryDirectory() as d:
            sample = Path(d) / 'placeholder'
            sample.touch(mode=0o600)
            args = SimpleNamespace(apk_store=str(sample), apk_alias='release', apk_sha256='aa' * 32)
            with patch.object(transport, 'ROOT', Path(d)), self.assertRaises(ValueError):
                android.key_options(args, 'apk')
            sample.chmod(0o644)
            with self.assertRaises(ValueError):
                android.key_options(args, 'apk')

    def test_export_requires_production_attest_and_no_debugger(self):
        info = dict(CFBundleIdentifier=ios.BUNDLE, CFBundleShortVersionString='1.0.0',
                    CFBundleVersion='124', CFBundleDisplayName='Tjipp', DTSDKName='iphoneos26.1')
        team = 'EXAMPLE123'
        entitlements = {'com.apple.developer.team-identifier': team,
                        'application-identifier': f'{team}.{ios.BUNDLE}',
                        'com.apple.developer.devicecheck.appattest-environment': 'production',
                        'com.apple.developer.nfc.readersession.formats': ['TAG'], 'get-task-allow': False}
        ios.check_app(info, entitlements, team, '1.0.0', '124')
        for change in [{'get-task-allow': True}, {'com.apple.developer.nfc.readersession.formats': []},
                       {'com.apple.developer.devicecheck.appattest-environment': 'development'}]:
            with self.assertRaises(ValueError):
                ios.check_app(info, {**entitlements, **change}, team, '1.0.0', '124')


if __name__ == '__main__':
    unittest.main()
