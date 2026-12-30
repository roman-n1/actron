import os
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path

HERE = Path(__file__).parent
FAKE = """#!/usr/bin/env python3
import os, select, sys
assert not select.select([sys.stdin], [], [], 0.02)[0], 'stdin closed or data sent'
a=sys.argv[1:]
case=os.environ['FAKE_CASE']
if a[:4]==['device','deploy','-d','emulator-5.2.1.200']:
    assert a[4:6]==['--silent','--']
    print('SECRET-NOT-EXPORTED')
    sys.exit(1 if case=='deploy' else 0)
if a[:4]==['device','app','-d','emulator-5.2.1.200']:
    assert a[4] in ('start','stop') and a[5]=='io.github.romann1.ActronComposeSmoke'
    sys.exit(1 if case=='app' else 0)
assert a[:5]==['device','exec','-d','emulator-5.2.1.200','--']
a=a[5:]
if a==['uname','-m']: print('x86_64' if case!='arch' else 'aarch64')
elif a==['cat','/etc/os-release']: print('ID=aurora\\nVERSION_ID=5.2.1.200' if case!='os' else 'ID=linux\\nVERSION_ID=5.2.1')
elif a[:2]==['sh','-c']: print('SECRET-NOT-EXPORTED'); sys.exit(0)
elif a==['echo','ACTRON_BOOT_DIAGNOSTIC']: print('ACTRON_BOOT_DIAGNOSTIC' if case!='marker' else 'SECRET-NOT-EXPORTED')
elif a==['false']: sys.exit(0 if case=='false' else 1)
elif a[:3]==['rpm','-q','--qf']:
    print('io.github.romann1.ActronComposeSmoke-1-1.x86_64.rpm' if case!='rpm' else 'SECRET-NOT-EXPORTED')
elif a[0]=='sha256sum':
    print('f'*64 + '  ' + a[1] if case!='bridge' else 'SECRET-NOT-EXPORTED')
else: sys.exit(99)
"""

class GuestCommandsTest(unittest.TestCase):
    def run_operation(self, case, operation="identity", value=None):
        with tempfile.TemporaryDirectory() as d:
            fake=Path(d)/'adt'
            fake.write_text(FAKE)
            fake.chmod(0o700)
            command=[sys.executable, str(HERE/'guest_commands.py'),str(fake),
                     'emulator-5.2.1.200',operation]
            if operation=='deploy':
                package=Path(d)/'io.github.romann1.ActronComposeSmoke-1-1.x86_64.rpm'
                package.touch()
                command.append(str(package))
            elif value is not None:
                command.append(value)
            result=subprocess.run(command,capture_output=True,
                                  env={**os.environ,'FAKE_CASE':case},timeout=10)
        self.assertNotIn(b'SECRET-NOT-EXPORTED',result.stdout+result.stderr)
        return result

    def test_equivalent_controls(self):
        r=self.run_operation('valid')
        self.assertEqual(r.returncode,0,r.stderr)
        self.assertIn(b'"identity": "verified-direct-controls"',r.stdout)
        self.assertIn(b'"legacy": false',r.stdout)

    def test_fail_closed_controls(self):
        for case in ('arch','os','marker','false'):
            with self.subTest(case=case):
                r=self.run_operation(case)
                self.assertEqual(r.returncode,1)
                self.assertIn(b'"identity": "rejected"',r.stdout)

    def test_package_proof_operations(self):
        for op,value,fail in (
            ('deploy',None,'deploy'),
            ('rpm','io.github.romann1.ActronComposeSmoke-1-1.x86_64.rpm','rpm'),
            ('bridge','f'*64,'bridge'),
            ('start',None,'app'),('stop',None,'app')):
            with self.subTest(operation=op):
                good=self.run_operation('valid',op,value)
                self.assertEqual(good.returncode,0,good.stderr)
                self.assertIn(b'"verified": true',good.stdout)
                bad=self.run_operation(fail,op,value)
                self.assertEqual(bad.returncode,1)
                self.assertIn(b'"verified": false',bad.stdout)

if __name__=='__main__': unittest.main()
