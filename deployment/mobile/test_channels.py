"""Check distribution metadata without signing an app or contacting a store."""
import json
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch
from urllib.parse import unquote

import android
import channels
import transport


class ChannelTests(unittest.TestCase):
    digest = 'ab' * 32
    revision = 'cd' * 20

    def test_require_the_exact_clean_tag(self):
        version, _ = android.version()
        with patch.object(android, 'capture', side_effect=[self.revision, self.revision, '']) as git:
            self.assertEqual(channels.tagged_commit(version), self.revision)
            self.assertEqual(git.call_args_list[0].args[-1], f'refs/tags/android-v{version}^{{commit}}')
        for responses in ([self.revision, 'ef' * 20], [self.revision, self.revision, ' M build.gradle']):
            with patch.object(android, 'capture', side_effect=responses), self.assertRaises(ValueError):
                channels.tagged_commit(version)

    def test_both_channels_use_one_signed_apk(self):
        version, code = android.version()
        badge = f"package: name='{android.PACKAGE}' versionCode='{code}' versionName='{version}'"
        signer = f'Signer #1 certificate SHA-256 digest: {self.digest}'
        with tempfile.TemporaryDirectory() as tmp, patch.object(transport, 'ROOT', Path(tmp)), \
                patch.object(channels, 'tagged_commit', return_value=self.revision), \
                patch.object(android, 'audit') as audit, patch.object(android, 'tool', side_effect=str), \
                patch.object(android, 'capture', side_effect=[badge, signer]):
            signed = Path(tmp) / '.local/mobile' / f'android-{version}-{code}' / 'signed'
            signed.mkdir(parents=True)
            apk, aab = (signed / f'tjipp-{version}.{ext}' for ext in ('apk', 'aab'))
            for file in (apk, aab):
                file.write_bytes(file.name.encode())
            (signed / 'SHA256SUMS').write_text(android.checksums((apk, aab)))
            out = channels.prepare(':'.join(['AB'] * 32))
            audit.assert_called_once_with(apk, aab)
            metadata = (out / 'metadata' / f'{android.PACKAGE}.yml').read_text()
            self.assertIn(f'AllowedAPKSigningKeys: {self.digest}', metadata)
            self.assertIn(f'commit: {self.revision}', metadata)
            self.assertIn(f'versionCode: {code}', metadata)
            link = (out / 'obtainium.txt').read_text().strip()
            self.assertTrue(link.startswith('obtainium://app/'))
            app = json.loads(unquote(link.removeprefix('obtainium://app/')))
            self.assertEqual(app['id'], android.PACKAGE)
            self.assertEqual(app['url'], 'https://github.com/Jtensetti/tjipp')
            self.assertIn(f"Binaries: {app['url']}/releases/download/android-v{version}/{apk.name}",
                          metadata.replace('%v', version))
            settings = json.loads(app['additionalSettings'])
            self.assertEqual(settings['allowedSigningCertHashes'], self.digest)
            self.assertFalse(settings['includePrereleases'])
            title = settings['filterReleaseTitlesByRegEx']
            workflow = (android.PROJECT.parent / '.github/workflows/android-release.yml').read_text()
            self.assertIn('--title "Tjipp för Android ${GITHUB_REF_NAME#android-v}"', workflow)
            for text in [f'Tjipp för Android {version}', f'android-v{version}', 'Tjipp för Android 12.34.56']:
                self.assertRegex(text, title)
            for text in ['Tjipp för iOS 1.0.0', 'android-v1.2.3-beta', 'android-v1.2.3.4']:
                self.assertNotRegex(text, title)
            pattern = settings['apkFilterRegEx']
            self.assertRegex(apk.name, pattern)
            for name in [aab.name, f'tjipp-{version}-unsigned.apk', 'debug.apk', 'other-' + apk.name]:
                self.assertNotRegex(name, pattern)
            apk.write_bytes(b'changed')
            with self.assertRaisesRegex(ValueError, 'changed after signing'):
                channels.prepare(self.digest)

    def test_wrong_signer_and_debug_build_are_rejected(self):
        badge = f"package: name='{android.PACKAGE}' versionCode='124' versionName='1.0.0'"
        signer = f'Signer #1 certificate SHA-256 digest: {self.digest}'
        for badging, certs in [(badge, ''), (badge, signer.replace(self.digest, 'cd' * 32)),
                               (badge + '\napplication-debuggable', signer)]:
            with self.assertRaises(ValueError):
                channels.recipe(badging, certs, self.digest, self.revision)
        with self.assertRaisesRegex(ValueError, 'SHA-256'):
            channels.prepare('abc')


if __name__ == '__main__':
    unittest.main()
