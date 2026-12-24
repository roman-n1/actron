#!/usr/bin/env python3
"""Verify a real Actron C host on an isolated local Aurora development guest."""
import argparse
import hashlib
from pathlib import Path
import re
import shlex
import subprocess


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--disposable-guest', action='store_true', required=True,
                        help='Confirm this is an isolated local development guest')
    parser.add_argument('--port', type=int, default=2223)
    parser.add_argument('--key', required=True, type=Path)
    parser.add_argument('--known-hosts', required=True, type=Path,
                        help='Previously verified host key for this guest')
    parser.add_argument('--native-host', required=True, type=Path)
    args = parser.parse_args()
    if not 1024 <= args.port <= 65535:
        parser.error('Choose an unprivileged loopback SSH port')
    binary = args.native_host.resolve(strict=True)
    key = args.key.resolve(strict=True)
    known_hosts = args.known_hosts.resolve(strict=True)
    if not all(path.is_file() for path in (binary, key, known_hosts)):
        parser.error('Expected regular files for host, key and verified known hosts')
    common = ['-F', '/dev/null', '-o', 'BatchMode=yes', '-o', 'ConnectTimeout=5',
              '-o', 'StrictHostKeyChecking=yes', '-o', f'UserKnownHostsFile={known_hosts}',
              '-o', 'IdentitiesOnly=yes', '-i', str(key)]
    target = 'defaultuser@127.0.0.1'
    ssh = ['ssh', *common, '-p', str(args.port), target]
    scp = ['scp', *common, '-P', str(args.port)]

    def run(*cmd, timeout=30):
        completed = subprocess.run([*ssh, shlex.join(cmd)], check=True,
                                   timeout=timeout, capture_output=True, text=True)
        print(completed.stdout, end='', flush=True)
        return completed.stdout.strip()

    arch = run('uname', '-m')
    os_release = run('cat', '/etc/os-release')
    info = dict(line.split('=', 1) for line in os_release.splitlines() if '=' in line)
    if arch != 'x86_64' or info.get('ID', '').strip('"') != 'auroraos' or info.get('VERSION_ID') != '5.2.1.200':
        raise RuntimeError('Expected Aurora 5.2.1.200 x86_64; no files transferred')
    temp = run('mktemp', '-d', '/tmp/actron-native.XXXXXX')
    if not re.fullmatch(r'/tmp/actron-native\.[A-Za-z0-9]{6}', temp):
        raise RuntimeError('Unexpected guest-owned temporary path')
    remote = temp + '/native-host'
    expected = hashlib.sha256(binary.read_bytes()).hexdigest()
    try:
        subprocess.run([*scp, str(binary), f'{target}:{remote}'], check=True, timeout=30)
        run('chmod', '700', remote)
        if run('sha256sum', remote).split()[0] != expected:
            raise RuntimeError('Transferred executable digest mismatch')
        markers = ['Idle -> Loading', 'Loading -> Done', 'observed Finished',
                   'state, event, cancellation and close OK']
        for attempt in range(1, 3):
            output = run(remote, timeout=40)
            if not all(marker in output for marker in markers):
                raise RuntimeError('Missing actual transition, event or cleanup evidence')
            print(f'ACTRON TARGET RUN {attempt} PASS', flush=True)
    finally:
        run('rm', '-rf', temp)


if __name__ == '__main__':
    main()
