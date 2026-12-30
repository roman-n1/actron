import json
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest
from gui_boot_probe import boot_id, screen_classification, unit_facts, session_facts, boot_changed
from stdin_probe import Result

A=b'20d76d09-efb5-4589-b7f0-dba1677ba45d\n'
B=b'30d76d09-efb5-4589-b7f0-dba1677ba45d\n'
def res(output=b'',exit=0,stderr=b'',state='completed'):
    return Result(state,exit,output,stderr)

class GuiBootTests(unittest.TestCase):
    def test_strict_boot_id(self):
        self.assertEqual(boot_id(res(A)),A.strip())
        for invalid in (res(A,1),res(A,stderr=b'warning'),res(A,state='timeout'),
                        res(A+b'extra'),res(b'00000000-0000-0000-0000-000000000000')):
            self.assertIsNone(boot_id(invalid))
        self.assertTrue(boot_changed(A,B))
        self.assertFalse(boot_changed(A,A.strip()))
        self.assertFalse(boot_changed(A,b'private'))

    def test_screen_requires_distinct_exact_labels_and_no_prompt(self):
        for text,expected in (
                ('Aurora OS','unknown'),('Settings\nSettings\nSettings','unknown'),
                ('Settings\nCamera\nPhone','launcher-labels-observed'),
                ('Настройки\nКамера\nТелефон','launcher-labels-observed'),
                ('Settings extra\nCamera\nPhone','unknown'),
                ('Password\nSettings\nCamera\nPhone','authentication-or-lock-prompt'),
                ('Введите пароль\nНастройки\nКамера\nТелефон','authentication-or-lock-prompt'),
                ('kernel panic\nSettings\nCamera\nPhone','boot-error'),
                ('Settings\nCamera\nТелефон', 'launcher-labels-observed'),
                ('Settings\nНастройки\nPhone','unknown'),
                ('a'*8193,'ocr-unavailable')):
            with self.subTest(expected=expected):
                self.assertEqual(screen_classification(text.encode()),expected)

    def test_unit_is_advisory_and_relationship_is_finite(self):
        raw=b'LoadState=loaded\nActiveState=active\nSubState=running\nPartOf=other.service graphical-session.target\nBindsTo=\n'
        self.assertEqual(unit_facts(res(raw)),{'load':'loaded','active':'active','sub':'running','graphical_target_link':True})
        for bad in (res(raw,stderr=b'x'),res(raw+b'ActiveState=inactive\n'),res(raw,state='timeout')):
            self.assertEqual(unit_facts(bad)['load'],'unknown')
        self.assertNotIn('other.service',str(unit_facts(res(raw))))

    def test_logind_sessions_are_advisory_strict_and_private(self):
        result=b'Type=wayland\nClass=user\nState=active\nActive=yes\nRemote=no\n'
        def remote(cmd):
            if cmd[:2]==['loginctl','show-user']: return res(b'Sessions=c1 c2\n')
            if cmd[2]=='c1': return res(result)
            if cmd[2]=='c2': return res(result.replace(b'Remote=no',b'Remote=yes'))
            self.fail(cmd)
        facts=session_facts(remote)
        self.assertEqual(facts,{'sessions':'observed','active_local_graphical':True})
        self.assertNotIn('c1',str(facts))
        def invalid(cmd):
            self.assertEqual(cmd[:2],['loginctl','show-user'])
            return res(b'Sessions=bad;command\n')
        self.assertEqual(session_facts(invalid)['sessions'],'unknown')
        def remote_only(cmd):
            if cmd[:2]==['loginctl','show-user']: return res(b'Sessions=c1\n')
            return res(result.replace(b'Remote=no',b'Remote=yes'))
        self.assertFalse(session_facts(remote_only)['active_local_graphical'])
        self.assertEqual(session_facts(lambda _:res(b'Sessions=\n'))['active_local_graphical'],False)
        def mixed(cmd):
            return res(b'Sessions=c1\n') if cmd[:2]==['loginctl','show-user'] else res(result,stderr=b'x')
        self.assertEqual(session_facts(mixed)['sessions'],'unknown')

    def test_snapshot_cli_real_held_pipe_and_finite_export(self):
        with tempfile.TemporaryDirectory() as d:
            work=Path(d); fake=work/'fake-adt'; marker=work/'boot-id'
            fake.write_text('#!'+sys.executable+'\n'+"""import select,sys
assert sys.argv[1:5]==['device','exec','-d','owned-test'] and sys.argv[5]=='--'
assert not select.select([sys.stdin],[],[],0.05)[0], 'stdin closed or data provided'
cmd=sys.argv[6:]
if cmd==['cat','/proc/sys/kernel/random/boot_id']:
 print('20d76d09-efb5-4589-b7f0-dba1677ba45d')
elif cmd[0]=='systemctl' and cmd[-1]=='--no-pager':
 print('LoadState=loaded\\nActiveState=active\\nSubState=running\\nPartOf=private.service\\nBindsTo=')
elif cmd[:3]==['loginctl','show-user','defaultuser']:
 print('Sessions=c123')
elif cmd[:3]==['loginctl','show-session','c123']:
 print('Type=wayland\\nClass=user\\nState=active\\nActive=yes\\nRemote=no')
else: sys.exit(17)
"""); fake.chmod(0o700)
            result=subprocess.run([sys.executable,str(Path(__file__).with_name('gui_boot_probe.py')),
                                   'snapshot',str(fake),'owned-test',str(marker)],capture_output=True,text=True)
            self.assertEqual(result.returncode,0,result.stderr)
            self.assertEqual(marker.read_bytes(),A.strip())
            fact=json.loads(result.stdout)
            self.assertTrue(fact['boot_id_verified'])
            self.assertTrue(fact['logind']['active_local_graphical'])
            self.assertEqual(fact['lipstick']['active'],'active')
            for private in (A.decode().strip(),'private.service','c123'):
                self.assertNotIn(private,result.stdout+result.stderr)

if __name__=='__main__': unittest.main()
