import json
import os
import subprocess
import tempfile
import unittest
from pathlib import Path

HERE = Path(__file__).resolve().parent
V4 = b'12 connect(3, {sa_family=AF_INET, sin_port=htons(2223), sin_addr=inet_addr("127.0.0.1")}, 16) = 0\n'
V6_REFUSED = b'12 connect(3, {sa_family=AF_INET6, sin6_port=htons(2223), sin6_flowinfo=htonl(0), inet_pton(AF_INET6, "::1", &sin6_addr), sin6_scope_id=0}, 28) = -1 ECONNREFUSED (Connection refused)\n'
V4_PENDING = V4.replace(b'= 0', b'= -1 EINPROGRESS (Operation now in progress)')


class ConnectTraceTest(unittest.TestCase):
    def report(self, trace=b'', stderr=b'', stdout=b'', rc=0):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            for name, content in [('trace', trace), ('stderr', stderr), ('stdout', stdout)]:
                (root / name).write_bytes(content)
            result = subprocess.run(['python3', str(HERE / 'connect_trace.py'), str(root/'trace'),
                str(root/'stderr'), str(root/'stdout'), str(rc)], capture_output=True, text=True,
                env={**os.environ, 'PYTHONDONTWRITEBYTECODE': '1'})
            self.assertEqual(0, result.returncode, result.stderr)
            return json.loads(result.stdout)

    def test_exact_ipv6_refused_no_ipv4(self):
        report = self.report(V6_REFUSED)
        self.assertEqual('complete', report['capture'])
        self.assertEqual(1, report['ipv6']['refused'])
        self.assertEqual(0, sum(report['ipv4'].values()))
        self.assertEqual('empty', report['adt_stdout'])

    def test_ipv6_refused_plus_ipv4_wrong_port_is_not_exclusive(self):
        report = self.report(V6_REFUSED + V4.replace(b'2223', b'22'))
        self.assertEqual('complete', report['capture'])
        self.assertEqual(1, report['ipv6']['refused'])
        self.assertEqual(0, sum(report['ipv4'].values()))
        self.assertEqual(1, report.get('other_port_attempts', 0))
        # A wrong-port record that cannot be completely decoded is incomplete.
        malformed = b'12 connect(3, {sa_family=AF_INET, sin_port=htons(22), ...}, 16) = 0\n'
        self.assertEqual('incomplete', self.report(V6_REFUSED + malformed)['capture'])

    def test_attempts_not_confused_with_success(self):
        report = self.report(V6_REFUSED + V4_PENDING)
        self.assertEqual(1, report['ipv4']['in_progress'])
        self.assertEqual(0, report['ipv4']['connected'])
        self.assertEqual(1, report['ipv6']['refused'])

    def test_direct_and_resumed_connect(self):
        split = V4.split(b' = ')[0].removesuffix(b')') + b' <unfinished ...>\n'
        report = self.report(split + V6_REFUSED.replace(b'12 ', b'13 ', 1) + b'12 <... connect resumed>) = 0\n')
        self.assertEqual('complete', report['capture'])
        self.assertEqual(1, report['ipv4']['connected'])
        self.assertEqual(1, report['ipv6']['refused'])

    def test_unrelated_or_private_trace_never_exported(self):
        trace = b'99 connect(3, {sa_family=AF_UNIX, sun_path="/tmp/short-pass-123"}, 19) = 0\n'
        trace += V4.replace(b'2223', b'22') + V4.replace(b'127.0.0.1', b'192.0.2.1')
        report = self.report(trace, stderr=b'Password\nshort-pass-123', stdout=b'short-pass-123')
        self.assertEqual('complete', report['capture'])
        self.assertEqual(0, sum(report['ipv4'].values())); self.assertEqual(0, sum(report['ipv6'].values()))
        self.assertEqual(1, report['other_address_attempts'])
        self.assertEqual(1, report['other_port_attempts'])
        self.assertNotIn('short-pass-123', json.dumps(report)); self.assertNotIn('192.0.2.1', json.dumps(report))

    def test_trace_denied_or_timeout_is_not_no_connect_evidence(self):
        self.assertEqual('denied', self.report(stderr=b'strace: ptrace(PTRACE_TRACEME): Operation not permitted', rc=1)['capture'])
        self.assertEqual('incomplete', self.report(V4, rc=124)['capture'])
        self.assertEqual('incomplete', self.report(V4.split(b' = ')[0] + b' <unfinished ...>\n')['capture'])
        self.assertEqual('incomplete', self.report(b'x'*131073)['capture'])

    def test_no_target_vs_unparsed_target(self):
        self.assertEqual('complete', self.report()['capture'])
        self.assertEqual('incomplete', self.report(b'not a syscall trace\n')['capture'])
        self.assertEqual('incomplete', self.report(b'12 connect(3, {sa_family=AF_INET, sin_port=htons(2223), ...}, 16) = 0\n')['capture'])

    def test_exact_arch_is_only_output_fact_not_boot_proof(self):
        report = self.report(V4, stdout=b'x86_64\n')
        self.assertEqual('exact-x86-64', report['adt_stdout']); self.assertEqual(0, report['adt_exit'])
        self.assertEqual('other', self.report(V4, stdout=b'banner\nx86_64\n')['adt_stdout'])
        self.assertEqual('nonzero', self.report(V4, stdout=b'x86_64\n', rc=7)['adt_stdout'])

    def run_production(self, denied):
        source = (HERE / 'verify_boot.sh').read_text()
        start = source.index('trace_adt_connect() {')
        end = source.index('\n# Vendor status', start)
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            for name in ('bin', 'work', 'work/capture', 'out'):
                (root / name).mkdir()
            adt = root / 'bin' / 'fake-adt'
            adt.write_text('#!/usr/bin/env bash\nset -euo pipefail\n[[ "$*" == "device exec -d emulator-fixture -- uname -m" ]] || exit 99\nprintf call\\\\n >> "$CALLS"\n')
            adt.chmod(0o755)
            tracer = root / 'bin' / 'strace'
            tracer.write_text('#!/usr/bin/env bash\nset -euo pipefail\n'
                '[[ "$1:$2:$3:$4:$5" == "-f:-qq:-e:trace=connect:-o" ]] || exit 99\n'
                'trace="$6"; shift 6\n'
                'if [[ "$DENIED" == yes ]]; then printf "strace: ptrace: Operation not permitted\\n" >&2; exit 1; fi\n'
                'printf \'%s\' \'12 connect(3, {sa_family=AF_INET, sin_port=htons(2223), sin_addr=inet_addr("127.0.0.1")}, 16) = 0\' > "$trace"\n'
                'printf "\\n99 connect(3, {sa_family=AF_UNIX, sun_path=\\\"/tmp/short-pass-123\\\"}, 19) = 0\\n" >> "$trace"\n'
                'printf "Password\\nshort-pass-123\\n" >&2\n"$@"\n')
            tracer.chmod(0o755)
            fixture = root / 'execute.sh'
            fixture.write_text('set -euo pipefail\nhere="$1"; work="$2/work"; out="$2/out"; adt="$2/bin/fake-adt"; name=emulator-fixture\n'
                               + source[start:end] + '\ntrace_adt_connect\n')
            result = subprocess.run(['bash', str(fixture), str(HERE), str(root)], capture_output=True,
                env={**os.environ, 'PATH': str(root/'bin') + os.pathsep + os.environ['PATH'], 'CALLS': str(root/'work/calls'),
                     'DENIED': 'yes' if denied else 'no', 'PYTHONDONTWRITEBYTECODE': '1'})
            public = b''.join(p.read_bytes() for p in (root/'out').iterdir())
            self.assertNotIn(b'short-pass-123', public)
            self.assertEqual('denied' if denied else 'complete', json.loads((root/'out/adt-connect-report.json').read_text())['capture'])
            self.assertEqual(1 if denied else 0, result.returncode, result.stderr)
            self.assertEqual(1 if denied else 2, (root/'work/calls').read_text().count('call'))
            if not denied:
                self.assertIn(b'short-pass-123', (root/'work/capture/adt-connect.trace').read_bytes())
                self.assertEqual(1, json.loads((root/'out/adt-connect-report.json').read_text())['ipv4']['connected'])

    def test_exact_production_trace_is_child_only_and_private(self):
        self.run_production(False)

    def test_exact_production_denial_does_not_retry_or_bypass(self):
        self.run_production(True)


if __name__ == '__main__': unittest.main()
