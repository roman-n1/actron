"""Finite private connect-only trace -> fixed counters, never raw syscall text."""
import argparse
import ipaddress
import json
import re
from pathlib import Path


TRACE_LIMIT = 131072
STREAM_LIMIT = 16384
LINE_LIMIT = 4096
RESULTS = ('connected', 'refused', 'in_progress', 'other_error')
PREFIX = re.compile(rb'^(?:\[pid\s+(\d+)\]\s+|(\d+)\s+)?(.*)$')
FAMILY = re.compile(rb'\bsa_family=(AF_[A-Z0-9_]+)\b')
PORT4 = re.compile(rb'\bsin_port=htons\((\d+)\)')
PORT6 = re.compile(rb'\bsin6_port=htons\((\d+)\)')
ADDRESS4 = re.compile(rb'\bsin_addr=inet_addr\("([^"\r\n]+)"\)')
ADDRESS6 = re.compile(rb'\binet_pton\(AF_INET6, "([^"\r\n]+)", &sin6_addr\)')
RETURN = re.compile(rb'\)\s+=\s+(?:0\s*$|-1\s+([A-Z0-9_]+)\b)')


def blank_counts():
    return {result: 0 for result in RESULTS}


def parse_trace(raw):
    counts = {'ipv4': blank_counts(), 'ipv6': blank_counts(), 'other_address_attempts': 0, 'other_port_attempts': 0}
    if len(raw) > TRACE_LIMIT or (raw and not raw.endswith(b'\n')):
        return False, counts
    pending = {}
    complete = True
    for line in raw.splitlines():
        if len(line) > LINE_LIMIT:
            complete = False
            continue
        match = PREFIX.fullmatch(line)
        if match is None:
            complete = False
            continue
        first_pid, second_pid, body = match.groups()
        pid = first_pid or second_pid or b'main'
        if body.startswith(b'connect(') and body.endswith(b'<unfinished ...>'):
            if pid in pending:
                complete = False
            pending[pid] = body.removesuffix(b'<unfinished ...>').rstrip()
            continue
        if body.startswith(b'<... connect resumed>'):
            previous = pending.pop(pid, None)
            if previous is None:
                complete = False
                continue
            body = previous + body.removeprefix(b'<... connect resumed>').lstrip()
        elif not body.startswith(b'connect('):
            # With -qq, occasional signal/exit lines are not connect evidence.
            # Arbitrary non-trace text cannot establish a no-connect result.
            if not (body.startswith(b'--- SIG') and body.endswith(b'---')) and not (
                    body.startswith(b'+++ ') and body.endswith(b'+++')):
                complete = False
            continue
        family = FAMILY.search(body)
        if family is None:
            complete = False
            continue
        if family.group(1) == b'AF_INET':
            port, address, label, expected = PORT4, ADDRESS4, 'ipv4', b'127.0.0.1'
        elif family.group(1) == b'AF_INET6':
            port, address, label, expected = PORT6, ADDRESS6, 'ipv6', b'::1'
        else:
            continue  # Non-IP descriptor e.g. local resolver Unix socket.
        observed_port = port.search(body)
        observed_address = address.search(body)
        outcome = RETURN.search(body)
        if observed_port is None or observed_address is None or outcome is None:
            complete = False
            continue
        try:
            # Decode even the non-target port before making exclusive-route
            # claims. Unknown/malformed IP connects make the trace incomplete.
            number = int(observed_port.group(1))
            decoded = ipaddress.ip_address(observed_address.group(1).decode('ascii'))
            if not 0 <= number <= 65535 or decoded.version != (4 if label == 'ipv4' else 6):
                raise ValueError('malformed IP connect')
        except (ValueError, UnicodeError):
            complete = False
            continue
        if number != 2223:
            counts['other_port_attempts'] += 1
            continue
        if observed_address.group(1) != expected:
            counts['other_address_attempts'] += 1
            continue
        error = outcome.group(1)
        if error is None:
            result = 'connected'
        elif error == b'ECONNREFUSED':
            result = 'refused'
        elif error in (b'EINPROGRESS', b'EALREADY', b'EWOULDBLOCK'):
            result = 'in_progress'
        else:
            result = 'other_error'
        counts[label][result] += 1
    return complete and not pending, counts


def output_fact(raw, rc):
    if rc != 0:
        return 'nonzero'
    if raw == b'':
        return 'empty'
    if raw in (b'x86_64', b'x86_64\n'):
        return 'exact-x86-64'
    return 'other'


def report(trace, stderr, stdout, rc):
    complete, counts = parse_trace(trace)
    tracer_error = re.search(rb'^strace:', stderr, re.M)
    denied = tracer_error and re.search(rb'(?:Operation not permitted|Permission denied)', stderr)
    if denied:
        capture = 'denied'
    elif tracer_error or rc >= 124 or len(stderr) > STREAM_LIMIT or len(stdout) > STREAM_LIMIT or not complete:
        capture = 'incomplete'
    else:
        capture = 'complete'
    # Partial/denied evidence may not establish that no target was attempted.
    return {'capture': capture, **counts, 'trace_exit': rc,
            'adt_exit': rc if capture == 'complete' else None,
            'adt_stdout': output_fact(stdout, rc) if capture == 'complete' else 'unavailable'}


def read_bounded(path, limit):
    with Path(path).open('rb') as stream:
        return stream.read(limit + 1)


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument('trace'); parser.add_argument('stderr'); parser.add_argument('stdout'); parser.add_argument('rc', type=int)
    parser.add_argument('--unavailable', action='store_true')
    parser.add_argument('--baseline', action='store_true')
    args = parser.parse_args()
    if args.baseline:
        stdout = read_bounded(args.stdout, STREAM_LIMIT)
        result = {'adt_exit': args.rc, 'adt_stdout': output_fact(stdout, args.rc) if len(stdout) <= STREAM_LIMIT else 'unavailable'}
    elif args.unavailable:
        result = report(b'', b'', b'', 127)
    else:
        result = report(read_bounded(args.trace, TRACE_LIMIT), read_bounded(args.stderr, STREAM_LIMIT),
                        read_bounded(args.stdout, STREAM_LIMIT), args.rc)
    print(json.dumps(result, sort_keys=True))


if __name__ == '__main__':
    main()
