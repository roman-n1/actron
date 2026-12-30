import unittest

from stdin_probe import Result
from package_probe import classify_query, deployment_fact, package_baseline, package_ready

ID = 'io.github.romann1.ActronComposeSmoke'
BRIDGE = f'/usr/share/{ID}/lib/libactron_aurora_bridge.so'
RPM = ID+'-1-1.x86_64.rpm'
NEVRA = RPM[:-4].encode()
ABSENT = ('package '+ID+' is not installed').encode()


def result(data=b'', rc=0, stderr=b'', state='completed'):
    return Result(state,rc,data,stderr)


class FakeClock:
    def __init__(self): self.now=0
    def monotonic(self): return self.now
    def sleep(self, seconds): self.now+=seconds


class PackageProbeTests(unittest.TestCase):
    def test_strict_classification(self):
        for observed, expected in (
                (result(NEVRA+b'\n'),'expected'),
                (result(NEVRA,1),'unexpected-status'),
                (result(NEVRA,0,b'private'),'stderr-present'),
                (result(NEVRA+b'\nprivate'),'unrecognized'),
                (result(ABSENT,0),'absent'),
                (result(b'',1,ABSENT+b'\n'),'absent'),
                (result(ABSENT,0,b'extra'),'stderr-present'),
                (result(b''),'empty'),
                (result(ID.encode()+b'-2-1.x86_64'),'wrong-package'),
                (result(NEVRA,0,b'',state='timeout'),'timeout')):
            with self.subTest(expected=expected):
                self.assertEqual(classify_query(observed,NEVRA,ABSENT),expected)

    def test_baseline_requires_positive_control_and_explicit_absence(self):
        for plain,control,expected in (
                (result(ABSENT),result(b'rpm-4.14.2-1.x86_64\n'),True),
                (result(b''),result(b'rpm-4.14.2-1.x86_64'),False),
                (result(ABSENT),result(b'rpm-4.14.2-1.x86_64 extra'),False),
                (result(NEVRA),result(b'rpm-4.14.2-1.x86_64'),False)):
            def remote(cmd, seconds):
                if cmd==['env','LC_ALL=C','rpm','-q','rpm']: return control
                if cmd==['env','LC_ALL=C','rpm','-q',ID]: return plain
                if cmd[:4]==['env','LC_ALL=C','rpm','-q']: return result()
                if cmd[:3]==['systemctl','--user','is-active']: return result(b'inactive\n',3)
                self.fail(cmd)
            ok, report=package_baseline(remote,ID,RPM)
            self.assertEqual(ok,expected)
            self.assertEqual(report['lipstick'],'inactive')

    def test_read_only_poll_and_two_independent_proofs(self):
        clock=FakeClock(); calls=[]; plain_count=0
        def remote(cmd, seconds):
            nonlocal plain_count
            calls.append(cmd)
            if cmd==['env','LC_ALL=C','rpm','-q',ID]:
                plain_count+=1
                return result(ABSENT if plain_count==1 else NEVRA+b'\n')
            if cmd==['env','LC_ALL=C','rpm','-qf',BRIDGE]: return result(NEVRA+b'\n')
            if cmd[:5]==['env','LC_ALL=C','rpm','-q','--qf']: return result(b'private')
            self.fail(cmd)
        ok,report=package_ready(remote,ID,RPM,BRIDGE,monotonic=clock.monotonic,sleep=clock.sleep)
        self.assertTrue(ok)
        self.assertEqual(report['attempt_count'],2)
        self.assertEqual(report['observations'][-1]['formatted'],'unrecognized')
        self.assertNotIn('private',str(report))
        self.assertEqual(calls.count(['env','LC_ALL=C','rpm','-q',ID]),2)
        self.assertTrue(all(c[:3]==['env','LC_ALL=C','rpm'] for c in calls))

    def test_no_success_without_owner_or_on_contradiction(self):
        for owner,formatted in ((result(b''),result(RPM.encode())),
                                (result(NEVRA),result(ABSENT)),
                                (result(ID.encode()+b'-2-1.x86_64'),result(RPM.encode()))):
            clock=FakeClock()
            def remote(cmd, seconds):
                if cmd==['env','LC_ALL=C','rpm','-q',ID]: return result(NEVRA)
                if cmd==['env','LC_ALL=C','rpm','-qf',BRIDGE]: return owner
                return formatted
            ok,report=package_ready(remote,ID,RPM,BRIDGE,monotonic=clock.monotonic,sleep=clock.sleep)
            self.assertFalse(ok)
            self.assertLessEqual(report['attempt_count'],5)
            self.assertLessEqual(clock.now,60)

    def test_baseline_conflicting_format_and_stderr(self):
        for control,formatted in (
                (result(b"rpm-4.14.2-1.x86_64",stderr=b"extra"),result()),
                (result(b"rpm-4.14.2-1.x86_64"),result(RPM.encode()))):
            def remote(cmd, seconds):
                if cmd==["env","LC_ALL=C","rpm","-q","rpm"]: return control
                if cmd==["env","LC_ALL=C","rpm","-q",ID]: return result(ABSENT)
                if cmd[:5]==["env","LC_ALL=C","rpm","-q","--qf"]: return formatted
                return result()
            ok,_=package_baseline(remote,ID,RPM)
            self.assertFalse(ok)

    def test_ineligible_formatted_payload_cannot_hide_conflicts(self):
        wrong = ID.encode()+b'-2-1.x86_64.rpm'
        control = result(b'rpm-4.14.2-1.x86_64')
        for phase, payload in (("baseline", RPM.encode()), ("baseline", wrong),
                               ("postdeploy", ABSENT), ("postdeploy", wrong)):
            for formatted in (result(payload, stderr=b'private'), result(payload, rc=2),
                              result(b'', stderr=payload), result(b'private', rc=2, stderr=payload)):
                with self.subTest(phase=phase, formatted=formatted):
                    def remote(cmd, seconds):
                        if cmd==['env','LC_ALL=C','rpm','-q','rpm']: return control
                        if cmd==['env','LC_ALL=C','rpm','-q',ID]:
                            return result(ABSENT if phase=='baseline' else NEVRA)
                        if cmd==['env','LC_ALL=C','rpm','-qf',BRIDGE]: return result(NEVRA)
                        if cmd[:5]==['env','LC_ALL=C','rpm','-q','--qf']: return formatted
                        return result()
                    if phase=='baseline':
                        ok,report=package_baseline(remote,ID,RPM)
                    else:
                        clock=FakeClock()
                        ok,report=package_ready(remote,ID,RPM,BRIDGE,monotonic=clock.monotonic,sleep=clock.sleep)
                        self.assertEqual(report['reason'],'conflicting-package-observation')
                    self.assertFalse(ok)
                    self.assertNotIn('private',str(report))
                    self.assertNotIn(payload.decode(),str(report))

    def test_conflicting_payloads_in_every_query_stop_before_retry(self):
        owner_absent = ("file "+BRIDGE+" is not owned by any package").encode()
        for query,expected,absent in (("plain",NEVRA,ABSENT),
                                      ("formatted",RPM.encode(),ABSENT),
                                      ("owner",NEVRA,owner_absent)):
            wrong = ID.encode()+b'-2-1.x86_64'+(b'.rpm' if query=='formatted' else b'')
            dirty = (result(wrong, stderr=b'private'),result(wrong,rc=2),
                     result(b'',stderr=wrong),result(b'private',rc=2,stderr=wrong),
                     result(expected,stderr=absent),result(absent,rc=2,stderr=expected))
            for first in dirty:
                with self.subTest(query=query, first=first):
                    clock=FakeClock(); calls=[]
                    def remote(cmd, seconds):
                        current = ('plain' if cmd[3:]==['-q',ID] else
                                   'owner' if cmd[3:]==['-qf',BRIDGE] else 'formatted')
                        calls.append(current)
                        if current==query and calls.count(current)==1: return first
                        return result(RPM.encode() if current=='formatted' else NEVRA)
                    ok,report=package_ready(remote,ID,RPM,BRIDGE,monotonic=clock.monotonic,sleep=clock.sleep)
                    self.assertFalse(ok)
                    self.assertEqual(report['reason'],'conflicting-package-observation')
                    self.assertEqual(report['attempt_count'],1)
                    self.assertNotIn('private',str(report))
                    self.assertNotIn(wrong.decode(),str(report))

    def test_absence_while_installation_progresses_is_not_internal_conflict(self):
        clock=FakeClock(); counts={'plain':0,'formatted':0,'owner':0}
        def remote(cmd, seconds):
            query = ('plain' if cmd[3:]==['-q',ID] else
                     'owner' if cmd[3:]==['-qf',BRIDGE] else 'formatted')
            counts[query]+=1
            if query=='plain' and counts[query]==1: return result(ABSENT)
            if query=='owner' and counts[query]==1:
                return result(("file "+BRIDGE+" is not owned by any package").encode())
            return result(RPM.encode() if query=='formatted' else NEVRA)
        ok,report=package_ready(remote,ID,RPM,BRIDGE,monotonic=clock.monotonic,sleep=clock.sleep)
        self.assertTrue(ok)
        self.assertEqual(report['attempt_count'],3)

    def test_late_result_cannot_create_proof(self):
        clock=FakeClock()
        def remote(cmd, seconds):
            clock.now += 61
            return result(NEVRA)
        ok,report=package_ready(remote,ID,RPM,BRIDGE,monotonic=clock.monotonic,sleep=clock.sleep)
        self.assertFalse(ok)
        self.assertEqual(report["reason"],"deadline")
        self.assertEqual(report["observations"][0]["plain"],"deadline")

    def test_deploy_finite_authorization_marker(self):
        fact=deployment_fact(result(b'private Failed to obtain authentication',0))
        self.assertEqual(fact['diagnostic'],'authorization-diagnostic')
        self.assertTrue(fact['adt_completed'])
        self.assertFalse(fact['eligible_for_query'])
        self.assertNotIn('private',str(fact))
        self.assertTrue(deployment_fact(result())['eligible_for_query'])
        self.assertFalse(deployment_fact(result(rc=1))['eligible_for_query'])

if __name__=='__main__': unittest.main()
