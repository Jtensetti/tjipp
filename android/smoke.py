"""Run against one fresh, Google-free emulator with the unconfigured APK installed. No server is contacted."""
import os
import re
import subprocess
import time
import xml.etree.ElementTree as ET

PACKAGE = 'se.folkidentitet.tjipp'


def shell(*args):
    return subprocess.check_output(['adb', 'shell', *args], timeout=25, text=True)


def find(label, tap=True):
    for attempt in range(6):
        shell('uiautomator', 'dump', '/data/local/tmp/tjipp.xml')
        page = ET.fromstring(shell('cat', '/data/local/tmp/tjipp.xml'))
        for node in page.iter('node'):
            if node.get('text', '').startswith(label):
                if tap:
                    a, b, c, d = map(int, re.findall(r'\d+', node.get('bounds')))
                    shell('input', 'tap', str((a+c)//2), str((b+d)//2))
                return
        time.sleep(1)
    raise RuntimeError(f'Missing {label}: {[n.get("text") for n in page.iter("node")]}')


expected = os.environ.get('EXPECTED_API')
actual = shell('getprop', 'ro.build.version.sdk').strip()
if expected and actual != expected:
    raise RuntimeError(f'Expected API {expected}, emulator reports {actual}')
if any(line.strip() == 'package:com.google.android.gms' for line in shell('pm', 'list', 'packages', 'com.google.android.gms').splitlines()):
    raise RuntimeError('Smoke test must run without Google Play Services')

shell('input', 'keyevent', '82')
shell('am', 'start', '-W', '-n', f'{PACKAGE}/se.folkidentitet.tjipp.Main')
find('Mitt ID', False)
find('Den här versionen av Tjipp är inte kopplad', False)
find('Inställningar')
find('Kontrollera telefonen')
find('Android ', False)
shell('input', 'keyevent', '4')
shell('input', 'keyevent', '3')
time.sleep(2)
# A request link opens the app without crashing, also when unconfigured.
shell('am', 'start', '-W', '-a', 'android.intent.action.VIEW', '-d', 'openid://request/' + 'a'*64, PACKAGE)
find('Mitt ID', False)
