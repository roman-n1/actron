"""Read-only finite GUI/boot observations for the disposable registered emulator."""
import argparse
import json
from pathlib import Path
import re

from stdin_probe import invoke

BOOT_ID=re.compile(rb'[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}\n?\Z')
UNIT_UNKNOWN={'load':'unknown','active':'unknown','sub':'unknown','graphical_target_link':None}
SESSION_UNKNOWN={'sessions':'unknown','active_local_graphical':None}
# Exact labels from distinct normal application categories, not a brand string.
LABELS=({'settings','настройки'},{'camera','камера'},{'phone','телефон'},
        {'messages','сообщения'},{'contacts','контакты'},{'gallery','галерея'})


def boot_id(result):
    if (result.state=='completed' and result.exit_code==0 and not result.stderr
            and BOOT_ID.fullmatch(result.stdout)):
        value=result.stdout.rstrip(b'\n')
        if value!=b'00000000-0000-0000-0000-000000000000': return value
    return None


def boot_changed(first,second):
    from stdin_probe import Result
    a,b=(boot_id(Result('completed',0,raw,b'')) for raw in (first,second))
    return a is not None and b is not None and a!=b


def screen_classification(raw):
    if len(raw)>8192: return 'ocr-unavailable'
    try: content=raw.decode('utf-8').casefold()
    except UnicodeError: return 'ocr-unavailable'
    if re.search(r'\b(?:password|passphrase|login|sign[ -]?in|unlock|pin(?:[ -]?code)?|пароль|пароля|пин[ -]?код|разблокир\w*)\b',content):
        return 'authentication-or-lock-prompt'
    if re.search(r'\b(?:kernel panic|boot failed|fatal error|no bootable device)\b',content):
        return 'boot-error'
    lines={line.strip() for line in content.splitlines()}
    if sum(bool(lines.intersection(group)) for group in LABELS)>=3:
        return 'launcher-labels-observed'
    return 'unknown'


def fields(result,keys):
    if result.state!='completed' or result.exit_code!=0 or result.stderr: return None
    try: lines=result.stdout.decode('ascii').splitlines()
    except UnicodeError: return None
    out={}
    for line in lines:
        key,sep,value=line.partition('=')
        if not sep or key not in keys or key in out: return None
        out[key]=value
    return out if set(out)==set(keys) else None


def unit_facts(result):
    data=fields(result,('LoadState','ActiveState','SubState','PartOf','BindsTo'))
    if data is None: return UNIT_UNKNOWN.copy()
    load=data['LoadState']; active=data['ActiveState']; sub=data['SubState']
    if (load not in ('loaded','not-found','masked','error') or
            active not in ('active','inactive','failed','activating','deactivating','reloading') or
            sub not in ('running','dead','exited','failed','start','stop','waiting','listening','active','inactive','auto-restart','mounted','elapsed')):
        return UNIT_UNKNOWN.copy()
    return {'load':load,'active':active,'sub':sub,
            'graphical_target_link':any('graphical-session.target' in data[key].split() for key in ('PartOf','BindsTo'))}


def session_facts(remote):
    result=fields(remote(['loginctl','show-user','defaultuser','--property=Sessions','--no-pager']),('Sessions',))
    if result is None: return SESSION_UNKNOWN.copy()
    sessions=result['Sessions'].split()
    if len(sessions)>8 or len(set(sessions))!=len(sessions) or any(not re.fullmatch(r'[A-Za-z0-9]{1,16}',s) for s in sessions):
        return SESSION_UNKNOWN.copy()
    graphical=False
    for session in sessions:
        result=fields(remote(['loginctl','show-session',session,'--property=Type,Class,State,Active,Remote','--no-pager']),
                      ('Type','Class','State','Active','Remote'))
        if result is None: return SESSION_UNKNOWN.copy()
        if (result['Type'] not in ('wayland','x11','tty','unspecified','mir','web') or
                result['Class'] not in ('user','greeter','lock-screen','background','manager') or
                result['State'] not in ('active','online','closing') or result['Active'] not in ('yes','no') or result['Remote'] not in ('yes','no')):
            return SESSION_UNKNOWN.copy()
        graphical |= (result['Type'] in ('wayland','x11') and result['Class']=='user' and
                      result['State']=='active' and result['Active']=='yes' and result['Remote']=='no')
    return {'sessions':'observed','active_local_graphical':graphical}


def read_bounded(path,cap):
    with path.open('rb') as f: return f.read(cap+1)


def main():
    parser=argparse.ArgumentParser(description=__doc__)
    sub=parser.add_subparsers(dest='operation',required=True)
    snapshot=sub.add_parser('snapshot'); snapshot.add_argument('adt'); snapshot.add_argument('name'); snapshot.add_argument('private_id',type=Path)
    screen=sub.add_parser('screen'); screen.add_argument('ocr',type=Path)
    compare=sub.add_parser('compare'); compare.add_argument('first',type=Path); compare.add_argument('second',type=Path)
    args=parser.parse_args()
    if args.operation=='screen':
        try: classification=screen_classification(read_bounded(args.ocr,8192))
        except OSError: classification='ocr-unavailable'
        print(json.dumps({'screen':classification}),flush=True); return 0
    if args.operation=='compare':
        try: changed=boot_changed(read_bounded(args.first,64),read_bounded(args.second,64))
        except OSError: changed=False
        print(json.dumps({'distinct_boot_ids':changed}),flush=True); return 0 if changed else 1
    def remote(command):
        return invoke([args.adt,'device','exec','-d',args.name,'--',*command],True,seconds=5)
    value=boot_id(remote(['cat','/proc/sys/kernel/random/boot_id']))
    if value is not None:
        with args.private_id.open('xb') as f: f.write(value)
    properties='--property=LoadState,ActiveState,SubState,PartOf,BindsTo'
    facts={'boot_id_verified':value is not None,
           'lipstick':unit_facts(remote(['systemctl','--user','show',properties,'lipstick.service','--no-pager'])),
           'graphical_session':unit_facts(remote(['systemctl','--user','show',properties,'graphical-session.target','--no-pager'])),
           'logind':session_facts(remote)}
    print(json.dumps(facts,sort_keys=True),flush=True); return 0 if value is not None else 1

if __name__=='__main__': raise SystemExit(main())
