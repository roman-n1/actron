#!/usr/bin/env python3
"""Run Android host tests, retrying only a pre-test Maven Central rate limit."""

from collections import deque
import re
import subprocess
import time

COMMAND = ("./gradlew", "testAndroidHostTest", "--console=plain")
RETRY_DELAY_SECONDS = 120
MAVEN_REQUEST = re.compile(
    r"^\s*> Could not (?:GET|HEAD) 'https://repo\.maven\.apache\.org/maven2/[^'\s]+/?'\.\s*$"
)
MAVEN_RATE_LIMIT = re.compile(r"^\s*> Received status code 429 from server: Too Many Requests\s*$")
TEST_TASK = re.compile(r"^> Task :\S*testAndroidHostTest(?:\s|$)")


def is_dependency_rate_limit(lines, test_started):
    if test_started or any("Execution failed for task" in line for line in lines):
        return False
    if not any("> Could not resolve all artifacts for configuration 'classpath'." in line for line in lines):
        return False
    return any(
        MAVEN_REQUEST.fullmatch(request) and MAVEN_RATE_LIMIT.fullmatch(result)
        for request, result in zip(lines, lines[1:])
    )


def run_once():
    tail = deque(maxlen=256)
    test_started = False
    with subprocess.Popen(COMMAND, stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True, errors="replace") as process:
        assert process.stdout is not None
        for line in process.stdout:
            print(line, end="", flush=True)
            tail.append(line.rstrip("\n"))
            test_started |= bool(TEST_TASK.match(line))
        status = process.wait()
    return status, status > 0 and is_dependency_rate_limit(list(tail), test_started)


def main(attempt=run_once, sleep=time.sleep):
    status, rate_limited = attempt()
    if rate_limited:
        print("Maven Central rate-limited the Gradle plugin download; retrying the unchanged Android host test once.", flush=True)
        sleep(RETRY_DELAY_SECONDS)
        status, _ = attempt()
    return status if status >= 0 else 128 - status


if __name__ == "__main__":
    raise SystemExit(main())
