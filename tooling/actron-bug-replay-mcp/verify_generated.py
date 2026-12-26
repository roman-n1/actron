"""Compile the synthetic source returned by MCP and exercise its exact regression assertion."""
import argparse
import os
from pathlib import Path
import subprocess


def run(command, *, timeout=120):
    result = subprocess.run(
        command, stdout=subprocess.PIPE, stderr=subprocess.STDOUT,
        text=True, timeout=timeout, check=False,
    )
    print(result.stdout, end="")
    return result


def verify(args):
    source = args.source
    generated_jar = args.output
    generated_jar.unlink(missing_ok=True)
    compile_result = run([
        "java", "-cp", args.compiler_classpath,
        "org.jetbrains.kotlin.cli.jvm.K2JVMCompiler",
        "-no-stdlib", "-no-reflect", "-jvm-target", "11",
        f"-Xplugin={args.nullability_guard}",
        "-P", f"plugin:actron-nullability:root={args.root}",
        "-P", "plugin:actron-nullability:enforce=true",
        "-classpath", args.classpath, "-d", str(generated_jar), str(source),
    ])
    if compile_result.returncode != 0 or not generated_jar.is_file():
        raise RuntimeError("Generated regression did not compile")
    test_command = [
        "-cp", os.pathsep.join((str(generated_jar), args.classpath)),
        "org.junit.runner.JUnitCore", "actron.developer.replay.GeneratedSyntheticBugRegressionTest",
    ]
    green = run(["java", *test_command])
    if green.returncode != 0 or "OK (1 test)" not in green.stdout:
        raise RuntimeError("Corrected synthetic machine failed generated regression")
    red = run(["java", "-Dactron.syntheticBug=true", *test_command])
    if (
        red.returncode != 1
        or "recordedAnswerMustBeRetained(actron.developer.replay.GeneratedSyntheticBugRegressionTest)" not in red.stdout
        or "expected:<[dogs]> but was:<[]>" not in red.stdout
        or "Tests run: 1,  Failures: 1" not in red.stdout
    ):
        raise RuntimeError("Intentional mutant did not fail the exact generated assertion")
    print("MCP-generated regression compiled; fixed green, intended named mutant red")


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--classpath", required=True)
    parser.add_argument("--compiler-classpath", required=True)
    parser.add_argument("--nullability-guard", type=Path, required=True)
    parser.add_argument("--root", type=Path, required=True)
    parser.add_argument("--source", type=Path, required=True)
    parser.add_argument("--output", type=Path, required=True)
    verify(parser.parse_args())


if __name__ == "__main__":
    main()
