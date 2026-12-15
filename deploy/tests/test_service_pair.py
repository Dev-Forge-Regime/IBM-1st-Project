"""Exercise the release checks with synthetic image metadata and a disposable Docker stub."""

import json
import os
from pathlib import Path
import subprocess
import tempfile
import unittest


SCRIPT = Path(__file__).with_name("verify-service-pair.sh")
DOCKER = r"""#!/usr/bin/env bash
set -eu
case "$1" in
    pull) echo "pull $2" >> "$TRACE" ;;
    image)
        if [[ $4 == '{{.Id}}' ]]; then
            echo "$5"
        else
            digest=${5##*:}
            echo "${digest:0:40}"
        fi ;;
    inspect)
        if [[ $4 == spring ]]; then echo "$SPRING_IMAGE"
        elif [[ $FAIL == image && $AI_IMAGE == "$PREVIOUS_AI_IMAGE" ]]; then echo stale
        else echo "$AI_IMAGE"
        fi ;;
    compose)
        while [[ $1 != -p ]]; do shift; done
        shift 2
        case "$1" in
            up) echo "up $SPRING_IMAGE $AI_IMAGE" >> "$TRACE" ;;
            ps)
                if [[ $3 == ai || ( $3 == mysql && $FAIL == database ) ]]; then
                    grep -c '^up ' "$TRACE"
                else echo "$3"; fi ;;
            exec)
                if [[ $* == *'mysql -BN'* ]]; then
                    owner=pair-tenant
                    if grep -qx rollback "$TRACE" && [[ $FAIL != owner ]]; then owner=pair-next; fi
                    printf '1\n1\n1\n%s\n1\n' "$owner"
                    if [[ $FAIL == records ]]; then echo 0; fi
                fi ;;
            run)
                if [[ $* == *'PYTHONPATH=/fixture'* ]]; then
                    echo monthly >> "$TRACE"
                    if [[ $FAIL == monthly ]]; then exit 1; fi
                fi
                if [[ $* == *service_pair_recovery.py* ]]; then echo "${!#}" >> "$TRACE"; fi
                if [[ $* == *'smoke restart '* && $FAIL == retry ]]; then exit 1; fi ;;
            down) echo "down" >> "$TRACE" ;;
        esac ;;
    *) exit 2 ;;
esac
"""


class RollbackTest(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        root = Path(temp.name)
        self.trace = root / "trace"
        self.trace.touch()
        self.record = root / "record.json"
        docker = root / "docker"
        docker.write_text(DOCKER)
        docker.chmod(0o700)
        self.env = {
            "PATH": f"{root}{os.pathsep}{os.environ['PATH']}",
            "TRACE": str(self.trace), "PAIR_RECORD_PATH": str(self.record), "FAIL": "",
        }
        for name, digit in zip(("SPRING", "AI", "PREVIOUS_SPRING", "PREVIOUS_AI"), "abcd"):
            self.env[name + "_IMAGE"] = "fixture/service@sha256:" + digit * 64
            self.env[name + "_REVISION"] = digit * 40

    def run_check(self, args=("--rollback",), **changes):
        return subprocess.run(
            ["bash", str(SCRIPT), *args], env={**self.env, **changes},
            text=True, capture_output=True, timeout=15,
        )

    def test_restart_and_restore_need_only_the_candidate(self):
        self.env = {k: v for k, v in self.env.items() if not k.startswith("PREVIOUS_")}
        for args in ((), ("--restore",)):
            with self.subTest(args=args):
                self.trace.write_text("")
                result = self.run_check(args)
                self.assertEqual(result.returncode, 0, result.stderr)
                record = json.loads(self.record.read_text())
                self.assertNotIn("rollback", record)
                self.assertNotIn("monthly_statement", record)
                self.assertEqual("recovery" in record, bool(args))
                self.assertEqual(self.trace.read_text().count("pull "), 2)

    def test_monthly_export_is_recorded_only_after_success(self):
        failure = self.run_check((), VERIFY_MONTHLY_STATEMENT="true", FAIL="monthly")
        self.assertNotEqual(failure.returncode, 0)
        self.assertTrue(self.trace.read_text().endswith("monthly\ndown\n"))
        self.assertFalse(self.record.exists())
        result = self.run_check((), VERIFY_MONTHLY_STATEMENT="true")
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertTrue(json.loads(self.record.read_text())["monthly_statement"])

    def test_invalid_or_identical_pair_stops_before_pull(self):
        for changes in (
            {"VERIFY_MONTHLY_STATEMENT": "yes"},
            {"PREVIOUS_AI_REVISION": ""},
            {"PREVIOUS_SPRING_IMAGE": "fixture/backend:latest"},
            {"AI_REVISION": "invalid"},
            {"PREVIOUS_SPRING_IMAGE": "alias@" + self.env["SPRING_IMAGE"].split("@")[1],
             "PREVIOUS_AI_IMAGE": self.env["AI_IMAGE"]},
        ):
            with self.subTest(changes=changes):
                self.assertNotEqual(self.run_check(**changes).returncode, 0)
                self.assertEqual(self.trace.read_text(), "")
                self.assertFalse(self.record.exists())

    def test_wrong_revision_stops_before_startup(self):
        result = self.run_check(PREVIOUS_AI_REVISION="f" * 40)
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("revision label", result.stderr)
        self.assertNotIn("up ", self.trace.read_text())
        self.assertFalse(self.record.exists())

    def test_failed_switch_or_retry_never_records_success(self):
        for failure in ("database", "image", "owner", "records", "retry"):
            with self.subTest(failure=failure):
                self.trace.write_text("")
                self.assertNotEqual(self.run_check(FAIL=failure).returncode, 0)
                self.assertTrue(self.trace.read_text().endswith("down\n"))
                self.assertFalse(self.record.exists())

    def test_switches_both_services_and_records_verified_pairs(self):
        result = self.run_check()
        self.assertEqual(result.returncode, 0, result.stderr)
        events = self.trace.read_text().splitlines()
        self.assertCountEqual(events[:4], ["pull " + v for k, v in self.env.items() if k.endswith("_IMAGE")])
        current = "up {SPRING_IMAGE} {AI_IMAGE}".format(**self.env)
        previous = "up {PREVIOUS_SPRING_IMAGE} {PREVIOUS_AI_IMAGE}".format(**self.env)
        self.assertEqual(events[4:], [current, "prepare", previous, "rollback", current, "return", "down"])
        record = json.loads(self.record.read_text())
        rollback = record["rollback"]
        for prefix, pair in (("", record), ("PREVIOUS_", rollback["previous"])):
            for service in ("spring", "ai"):
                for key in ("image", "revision"):
                    self.assertEqual(pair[service][key], self.env[prefix + f"{service}_{key}".upper()])
        for field in ("rollback_seconds", "return_seconds"):
            self.assertGreaterEqual(rollback[field], 0)
