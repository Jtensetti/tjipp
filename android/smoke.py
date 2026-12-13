"""Run against one fresh, Google-free emulator with the preview APK installed."""
import os
import re
import subprocess
import time
import xml.etree.ElementTree as ET

PACKAGE = 'se.folkidentitet.tjipp.preview'


def shell(*args):
    return subprocess.check_output(['adb', 'shell', *args], timeout=25, text=True)


def find(label, tap=True):
    for attempt in range(6):
        shell('uiautomator', 'dump', '/data/local/tmp/tjipp.xml')
        page = ET.fromstring(shell('cat', '/data/local/tmp/tjipp.xml'))
        for node in page.iter('node'):
            if node.get('text','').startswith(label):
                if tap:
                    a,b,c,d = map(int,re.findall(r'\d+', node.get('bounds')))
                    shell('input','tap',str((a+c)//2),str((b+d)//2))
                return
        time.sleep(1)
    raise RuntimeError(f'Missing {label}: {[n.get("text") for n in page.iter("node")]}')


def launch():
    shell('am','start','-W','-n',f'{PACKAGE}/se.folkidentitet.tjipp.Wallet')


def assert_platform():
    expected = os.environ.get('EXPECTED_API')
    actual = shell('getprop', 'ro.build.version.sdk').strip()
    if expected and actual != expected:
        raise RuntimeError(f'Expected API {expected}, emulator reports {actual}')

    packages = shell('pm', 'list', 'packages', 'com.google.android.gms').splitlines()
    if any(line.strip() == 'package:com.google.android.gms' for line in packages):
        raise RuntimeError('Smoke test must run without Google Play Services')

    permission = shell('cmd', 'package', 'check-permission',
                       'android.permission.INTERNET', PACKAGE).strip()
    if permission != 'denied':
        raise RuntimeError(f'Preview must not have INTERNET permission: {permission}')


assert_platform()
shell('input','keyevent','82')
launch()
find('Öppna Tjipp')
find('Legitimera mig')
find('Exempelkommun',False)
find('Avvisa')
find('Exempelkommun · Avvisad',False)
find('Inställningar')
find('Kontrollera telefonen')
find('Android ',False)
shell('input','keyevent','4')
shell('input','keyevent','3')
time.sleep(2)
launch()
find('Öppna Tjipp',False)
