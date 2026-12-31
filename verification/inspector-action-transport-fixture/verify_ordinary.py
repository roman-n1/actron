"""Independent actual normal-runtime host, and an exact duplicate runtime negative."""
import argparse
import os
from pathlib import Path
import subprocess

from verify_artifacts import require, runtime_classes, sha256

ENTRY = "verification.ordinary.OrdinaryWitnessKt"


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    for name in ("normal", "debug", "host"):
        parser.add_argument("--" + name, type=Path, required=True)
    parser.add_argument("--java", required=True)
    parser.add_argument("--classpath", nargs="+", type=Path, required=True)
    args = parser.parse_args()
    normal, debug, host = (path.resolve(strict=True) for path in (args.normal, args.debug, args.host))
    classpath = [path.resolve(strict=True) for path in args.classpath]
    require(normal != debug and normal in classpath and debug not in classpath, "Incorrect ordinary selection")
    require(len(classpath) == len(set(classpath)), "Repeated classpath artifact")
    require([path for path in [host, *classpath] if runtime_classes(path)] == [normal], "Wrong ordinary runtime owners")
    before = sha256(normal)
    def run(cp):
        return subprocess.run([args.java, "-cp", os.pathsep.join(map(str, [host, *cp])), ENTRY, str(normal)],
                              text=True, stdout=subprocess.PIPE, stderr=subprocess.STDOUT, timeout=30)
    positive = run(classpath)
    require(positive.returncode == 0 and "ORDINARY_RUNTIME_ONLY:1" in positive.stdout,
            f"Actual ordinary consumer failed:\n{positive.stdout}")
    print(positive.stdout.strip())
    negative = run([*classpath, debug])
    require(negative.returncode != 0 and "DUPLICATE_RUNTIME:" in negative.stdout and "ORDINARY_RUNTIME_ONLY:" not in negative.stdout,
            f"Actual ordinary duplicate control failed:\n{negative.stdout}")
    require(sha256(normal) == before, "Ordinary artifact changed")
    print("Actual ordinary host rejected both implementations before dispatch")
    print(f"Ordinary CodeSource and artifact digest verified: {before}")


if __name__ == "__main__":
    main()
