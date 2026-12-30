import hashlib
import os
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path
from unittest import mock

from guest_commands import output_oracle
from stdin_probe import Result

HERE = Path(__file__).parent
FAKE = """#!/usr/bin/env python3
import hashlib, os, select, sys
assert not select.select([sys.stdin], [], [], 0.02)[0], 'stdin closed or data sent'
a=sys.argv[1:]
case=os.environ['FAKE_CASE']
os_data='ID=aurora\\nVERSION_ID=5.2.1.200\\n'
if case=='os': os_data='ID=linux\\nVERSION_ID=5.2.1\\n'
if a[:4]==['device','deploy','-d','emulator-5.2.1.200']:
    assert a[4:6]==['--silent','--']
    print('SECRET-NOT-EXPORTED Failed to obtain authentication' if case=='deploy-auth' else 'SECRET-NOT-EXPORTED')
    sys.exit(1 if case=='deploy' else 0)
if a[:4]==['device','app','-d','emulator-5.2.1.200']:
    assert a[4] in ('start','stop') and a[5]=='io.github.romann1.ActronComposeSmoke'
    sys.exit(1 if case=='app' else 0)
assert a[:5]==['device','exec','-d','emulator-5.2.1.200','--']
a=a[5:]
if a[0]=='env':
    assert a[:3]==['env','LC_ALL=C','rpm']
    a=a[2:]
elif a[0]=='rpm':
    raise AssertionError('rpm must use command-local C locale')
if a==['uname','-m']: print('x86_64' if case!='arch' else 'aarch64')
elif a==['cat','/etc/os-release']: print(os_data,end='')
elif a[:2]==['sh','-c']: print('SECRET-NOT-EXPORTED'); sys.exit(0)
elif a==['echo','ACTRON_BOOT_DIAGNOSTIC']: print('ACTRON_BOOT_DIAGNOSTIC' if case!='marker' else 'SECRET-NOT-EXPORTED')
elif a==['false']: sys.exit(0 if case in ('false','false_negative_bad') else 1)
elif a[:4]==['grep','-F','-c','-e']:
    assert len(a)==6 and a[5]=='/etc/os-release'
    q=a[4]
    matching=sum(q in line for line in os_data.splitlines())
    if matching:
        if case=='positive_stderr': print(matching); print("SECRET-NOT-EXPORTED",file=sys.stderr)
        elif case=='positive_wrong': print(matching+1)
        elif case=='positive_empty': pass
        elif case=='positive_extra': print(str(matching)+' SECRET-NOT-EXPORTED')
        elif case=='positive_exit': print(matching); sys.exit(2)
        else: print(matching)
    else:
        assert q.startswith('ACTRON_ABSENT_') and q[14:].isalnum()
        if case=='negative_stderr': print(0); print('SECRET-NOT-EXPORTED',file=sys.stderr)
        elif case in ('negative_wrong','false_negative_bad'): print(1)
        elif case=='negative_empty': pass
        elif case=='negative_extra': print('0 SECRET-NOT-EXPORTED')
        elif case=='negative_exit': print(0); sys.exit(2)
        else: print(0); sys.exit(0 if case=='false' else 1)
elif a==['sha256sum','/etc/os-release']:
    digest=hashlib.sha256(os_data.encode()).hexdigest()
    if case=='digest_wrong': digest='0'*64
    if case=='digest_stderr': print(digest+'  /etc/os-release'); print('SECRET-NOT-EXPORTED',file=sys.stderr)
    elif case=='digest_empty': pass
    elif case=='digest_extra': print(digest+'  /etc/os-release SECRET-NOT-EXPORTED')
    else: print(digest+'  /etc/os-release')
elif a==['rpm','-q','rpm']: print('rpm-4.14.2-1.x86_64')
elif a==['rpm','-q','io.github.romann1.ActronComposeSmoke']:
    if case=='baseline': print('package io.github.romann1.ActronComposeSmoke is not installed')
    else: print('io.github.romann1.ActronComposeSmoke-1-1.x86_64' if case!='rpm' else 'io.github.romann1.ActronComposeSmoke-2-1.x86_64')
elif a[:3]==['rpm','-q','--qf']:
    if case=='baseline': print('package io.github.romann1.ActronComposeSmoke is not installed')
    else: print('io.github.romann1.ActronComposeSmoke-1-1.x86_64.rpm' if case!='rpm' else 'SECRET-NOT-EXPORTED')
elif a[:2]==['rpm','-qf']:
    assert a[2]=='/usr/share/io.github.romann1.ActronComposeSmoke/lib/libactron_aurora_bridge.so'
    print('io.github.romann1.ActronComposeSmoke-1-1.x86_64')
elif a[:3]==['systemctl','--user','is-active']:
    print('inactive'); sys.exit(3)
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
        for case in ('arch','os','marker','false_negative_bad','positive_stderr','positive_wrong','positive_empty','positive_extra','positive_exit','negative_stderr','negative_wrong','negative_empty','negative_extra','negative_exit','digest_stderr','digest_wrong','digest_empty','digest_extra'):
            with self.subTest(case=case):
                r=self.run_operation(case)
                self.assertEqual(r.returncode,1)
                self.assertIn(b'"identity": "rejected"',r.stdout)

    def test_normalized_status_requires_independent_output_oracle(self):
        r=self.run_operation('false')
        self.assertEqual(r.returncode,0,r.stderr)
        self.assertIn(b'"identity": "verified-output-oracle"',r.stdout)
        self.assertIn(b'"direct_negative": false',r.stdout)
        self.assertIn(b'"direct_negative_exit": 0',r.stdout)
        self.assertIn(b'"output_oracle": true',r.stdout)
        self.assertNotIn(b'ACTRON_ABSENT_',r.stdout)
        self.assertNotIn(b'VERSION_ID',r.stdout)

    def test_incomplete_or_forged_oracle_observations(self):
        raw = b"ID=aurora\nVERSION_ID=5.2.1.200\n"
        source = Result("completed",0,raw,b"")
        digest = (hashlib.sha256(raw).hexdigest()+"  /etc/os-release\n").encode()
        # Fix positive choice only for deterministic adversarial unit controls;
        # production CLI independently chooses a present marker.
        with mock.patch("guest_commands.secrets.choice",return_value=("VERSION_ID",1)):
            for idx in range(3):
                for broken in (Result("timeout",None,b"0",b""),
                               Result("output-limit",None,b"0",b""),
                               Result("launch-failed",None,b"",b""),
                               Result("completed",2,b"0",b""),
                               Result("completed",0,b"0",b"err")):
                    replies = [Result("completed",0,digest,b""),
                               Result("completed",0,b"1\n",b""),
                               Result("completed",0,b"0\n",b"")]
                    replies[idx] = broken
                    actual = iter(replies)
                    self.assertFalse(output_oracle(lambda _cmd:next(actual),source,True)["output_oracle"])
            # Nonexistent positive selector cannot create a valid count.
            self.assertFalse(output_oracle(lambda _cmd:self.fail("must not invoke guest"),
                                           Result("completed",0,b"unrelated",b""),True)["output_oracle"])

    def test_exact_counts_digest_and_bounded_nonce(self):
        raw = b"ID=aurora\nVERSION_ID=5.2.1.200\n"
        source = Result("completed",0,raw,b"")
        digest = (hashlib.sha256(raw).hexdigest()+"  /etc/os-release\n").encode()
        with mock.patch("guest_commands.secrets.choice",return_value=("ID",2)), \
                mock.patch("guest_commands.secrets.token_hex",return_value="a"*32):
            commands = []
            def runner(command):
                commands.append(command)
                return next(replies)
            good = [Result("completed",0,digest,b""),
                    Result("completed",0,b"2\n",b""),
                    Result("completed",0,b"0\n",b"")]
            replies = iter(good)
            self.assertTrue(output_oracle(runner,source,True)["output_oracle"])
            self.assertEqual(commands,[
                ["sha256sum","/etc/os-release"],
                ["grep","-F","-c","-e","ID","/etc/os-release"],
                ["grep","-F","-c","-e","ACTRON_ABSENT_"+"a"*32,"/etc/os-release"]])
            for idx,wrong in ((0,b"0"*64+b"  /etc/os-release\n"),
                              (0,digest.replace(b"os-release",b"os-other")),
                              (1,b"1\n"), (1,b"2 extra\n"),
                              (2,b""), (2,b"00\n"), (2,b"1\n")):
                variant = good.copy()
                variant[idx] = Result("completed",0,wrong,b"")
                replies=iter(variant)
                self.assertFalse(output_oracle(runner,source,True)["output_oracle"])
            collision = raw+b"# ACTRON_ABSENT_"+b"a"*32+b"\n"
            self.assertFalse(output_oracle(lambda _cmd:self.fail("collision must not reach guest"),
                                           Result("completed",0,collision,b""),True)["output_oracle"])

    def test_preflight_actual_cli(self):
        value='io.github.romann1.ActronComposeSmoke-1-1.x86_64.rpm'
        ok=self.run_operation('baseline','preflight',value)
        self.assertEqual(ok.returncode,0,ok.stderr)
        self.assertIn(b'"eligible_for_deploy": true',ok.stdout)
        stale=self.run_operation('valid','preflight',value)
        self.assertEqual(stale.returncode,1)
        self.assertIn(b'"eligible_for_deploy": false',stale.stdout)

    def test_actual_deploy_auth_diagnostic_not_success(self):
        r=self.run_operation('deploy-auth','deploy')
        self.assertEqual(r.returncode,1)
        self.assertIn(b'"adt_completed": true',r.stdout)
        self.assertIn(b'"diagnostic": "authorization-diagnostic"',r.stdout)
        self.assertIn(b'"eligible_for_query": false',r.stdout)

    def test_package_proof_operations(self):
        for op,value,fail in (
            ('deploy',None,'deploy'),
            ('rpm','io.github.romann1.ActronComposeSmoke-1-1.x86_64.rpm','rpm'),
            ('bridge','f'*64,'bridge'),
            ('start',None,'app'),('stop',None,'app')):
            with self.subTest(operation=op):
                good=self.run_operation('valid',op,value)
                self.assertEqual(good.returncode,0,good.stderr)
                field = b'"verified"' if op in ('rpm','bridge') else b'"adt_completed"'
                self.assertIn(field+b': true',good.stdout)
                if op in ('deploy','start','stop'):
                    self.assertNotIn(b'"verified"',good.stdout)
                bad=self.run_operation(fail,op,value)
                self.assertEqual(bad.returncode,1)
                self.assertIn(field+b': false',bad.stdout)

if __name__=='__main__': unittest.main()
