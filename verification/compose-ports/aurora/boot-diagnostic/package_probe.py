"""Finite read-only package postconditions, independent of ADT exit normalization."""
import re
import time

QUERY_FORMAT = "%{NAME}-%{VERSION}-%{RELEASE}.%{ARCH}.rpm"
MAX_ATTEMPTS = 5
POLL_SECONDS = 60
QUERY_SECONDS = 8
WAIT_SECONDS = 3
RPM_SELF = re.compile(rb"rpm-[A-Za-z0-9._+~^]+-[A-Za-z0-9._+~^]+\.x86_64\n?\Z")
PACKAGE_LINE = re.compile(rb"[A-Za-z0-9._+~-]+-[A-Za-z0-9._+~^]+-[A-Za-z0-9._+~^]+\.[A-Za-z0-9_]+(?:\.rpm)?\n?\Z")
AUTH_MARKERS = (b"failed to obtain authentication", b"authentication failed",
                b"not authorized", b"permission denied")


def rpm_args(*args):
    # Only the single read-only command gets the C locale, to make its
    # documented absence text exact. Never change host/guest configuration.
    return ["env","LC_ALL=C","rpm",*args]


def line(raw, expected):
    return raw in (expected, expected+b"\n")


def classify_query(result, expected, absent):
    if result.state != "completed":
        return result.state
    if result.exit_code not in (0, 1):
        return "unexpected-status"
    # RPM's literal exact negative output can be emitted on either stream;
    # neither stream may contain another message. Normalized zero isn't proof.
    if ((line(result.stdout, absent) and not result.stderr) or
            (line(result.stderr, absent) and not result.stdout)):
        return "absent"
    if result.exit_code != 0:
        return "unexpected-status"
    if result.stderr:
        return "stderr-present"
    if line(result.stdout, expected):
        return "expected"
    if not result.stdout:
        return "empty"
    # Recognize a conflicting package-shaped line but never export its data.
    if PACKAGE_LINE.fullmatch(result.stdout):
        return "wrong-package"
    return "unrecognized"


def query_payloads(result, expected, absent):
    # Separate conservative negative evidence from eligible proof. An exact
    # contrary payload on either stream must not become harmless just because
    # ADT reports a failure or emits a warning. Never use these facts for success.
    observations = set()
    for raw in (result.stdout, result.stderr):
        if line(raw, expected):
            observations.add("expected")
        elif line(raw, absent):
            observations.add("absent")
        elif PACKAGE_LINE.fullmatch(raw):
            observations.add("wrong-package")
    return sorted(observations)


def query_fact(result, expected, absent):
    return {**fact(result,classify_query(result,expected,absent)),
            "payloads":query_payloads(result,expected,absent)}


def payload_conflict(*facts):
    for observed in facts:
        payloads = set(observed.get("payloads",[]))
        if "wrong-package" in payloads or {"expected","absent"}.issubset(payloads):
            return True
    return False


def fact(result, classification):
    return {"classification": classification, "state": result.state, "exit": result.exit_code}


def service_state(result):
    allowed = (b"active", b"inactive", b"failed", b"activating", b"deactivating", b"unknown")
    if result.state == "completed" and not result.stderr and result.exit_code in (0, 1, 3, 4):
        for state in allowed:
            if line(result.stdout, state):
                return state.decode("ascii")
    return "unavailable"


def package_baseline(remote, package_id, expected_rpm):
    expected = expected_rpm[:-4].encode("ascii")
    absent = ("package "+package_id+" is not installed").encode("ascii")
    control = remote(rpm_args("-q","rpm"),QUERY_SECONDS)
    control_ok = (control.state == "completed" and control.exit_code == 0
                  and control.stderr == b"" and RPM_SELF.fullmatch(control.stdout) is not None)
    plain = remote(rpm_args("-q",package_id),QUERY_SECONDS)
    formatted = remote(rpm_args("-q","--qf",QUERY_FORMAT,package_id),QUERY_SECONDS)
    p = query_fact(plain,expected,absent)
    f = query_fact(formatted,expected_rpm.encode("ascii"),absent)
    lipstick = remote(["systemctl","--user","is-active","lipstick.service"],QUERY_SECONDS)
    graphical = remote(["systemctl","--user","is-active","graphical-session.target"],QUERY_SECONDS)
    conflict = payload_conflict(p,f) or "expected" in f["payloads"]
    ok = control_ok and p["classification"] == "absent" and not conflict
    return ok, {"eligible_for_deploy":ok,"query_control":fact(control,"expected" if control_ok else "unverified"),
                "plain":p,"formatted":f,"conflicting_payload":conflict,
                "lipstick":service_state(lipstick),"graphical_session":service_state(graphical)}


def deployment_fact(result):
    raw = result.stdout.lower() + b"\n" + result.stderr.lower()
    # Report only finite observations, not a diagnosis of the actual cause.
    if any(fragment in raw for fragment in AUTH_MARKERS):
        diagnostic = "authorization-diagnostic"
    elif result.state != "completed":
        diagnostic = result.state
    elif result.stderr:
        diagnostic = "stderr-present"
    elif result.stdout:
        diagnostic = "stdout-present"
    else:
        diagnostic = "empty"
    completed = result.state == "completed" and result.exit_code == 0
    return {"adt_completed":completed,"state":result.state,"exit":result.exit_code,
            "diagnostic":diagnostic,"eligible_for_query":completed and diagnostic != "authorization-diagnostic"}


def package_ready(remote, package_id, expected_rpm, bridge, *, monotonic=time.monotonic, sleep=time.sleep):
    expected_plain = expected_rpm[:-4].encode("ascii")
    expected_formatted = expected_rpm.encode("ascii")
    absent = ("package "+package_id+" is not installed").encode("ascii")
    absent_owner = ("file "+bridge+" is not owned by any package").encode("ascii")
    deadline = monotonic() + POLL_SECONDS
    observations = []
    def query(command, expected, negative):
        remaining = deadline - monotonic()
        if remaining <= 0:
            return {"classification":"deadline","state":"not-probed","exit":None}
        result = remote(command,min(QUERY_SECONDS,remaining))
        if monotonic() >= deadline:
            return {"classification":"deadline","state":result.state,"exit":result.exit_code}
        return query_fact(result,expected,negative)
    ok = False
    reason = "postcondition-unverified"
    for _ in range(MAX_ATTEMPTS):
        if monotonic() >= deadline:
            reason = "deadline"
            break
        plain = query(rpm_args("-q",package_id),expected_plain,absent)
        formatted = query(rpm_args("-q","--qf",QUERY_FORMAT,package_id),expected_formatted,absent)
        owner = query(rpm_args("-qf",bridge),expected_plain,absent_owner) if plain["classification"] == "expected" else {"classification":"not-probed","state":"not-probed","exit":None}
        p,f,o = (item["classification"] for item in (plain,formatted,owner))
        observations.append({"plain":p,"formatted":f,"owner":o,"plain_fact":plain,"formatted_fact":formatted,"owner_fact":owner})
        fp = formatted.get("payloads",[])
        # A package may first be absent and become available between reads.
        # Never accept a contrary identity or incoherent single read; a later
        # explicit absence also contradicts a strictly verified installation.
        if payload_conflict(plain,formatted,owner) or (p == "expected" and "absent" in fp):
            reason = "conflicting-package-observation"
            break
        if p == "expected" and o == "expected":
            ok = True
            reason = "exact-query-and-owner"
            break
        if monotonic() >= deadline:
            reason = "deadline"
            break
        if len(observations) < MAX_ATTEMPTS:
            sleep(min(WAIT_SECONDS,max(0,deadline-monotonic())))
    return ok, {"verified":ok,"reason":reason,"attempt_count":len(observations),"observations":observations}
