"""Run the synthetic billing recovery drill and reject skipped MySQL suites."""

import argparse
import os
from pathlib import Path
import subprocess
import sys
import xml.etree.ElementTree as ET


ROOT = Path(__file__).resolve().parents[1]
SUITES = (
    "payment.application.PaymentRecoveryMySqlTest",
    "payment.application.BillingReconciliationMySqlTest",
    "payment.application.PaymentDeliveryMySqlTest",
    "payment.application.PartialRefundMySqlTest",
    "support.application.ComplaintDeliveryMySqlTest",
)


def verify_reports(folder: Path) -> int:
    total = 0
    for suite in SUITES:
        name = f"org.myweb.uniplace.domain.{suite}"
        report = folder / f"TEST-{name}.xml"
        root = ET.parse(report).getroot()
        cases = root.findall("testcase")
        if root.get("name") != name or not cases or root.get("tests") != str(len(cases)):
            raise ValueError(f"Missing or incomplete results for {suite}")
        if any(root.get(key) != "0" for key in ("skipped", "errors", "failures")):
            raise ValueError(f"{suite} did not fully pass. Check Docker and {report}")
        print(f"{suite}  {len(cases)} passed")
        total += len(cases)
    return total


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--offline", action="store_true", help="Use locally cached Gradle dependencies")
    options = parser.parse_args()
    wrapper = [str(ROOT / "gradlew.bat")] if os.name == "nt" else ["bash", "gradlew"]
    command = wrapper + ["test", "--rerun", "--no-daemon", "--no-build-cache", "--max-workers=2"]
    if options.offline:
        command.append("--offline")
    for suite in SUITES:
        command.extend(["--tests", f"org.myweb.uniplace.domain.{suite}"])

    result = subprocess.run(command, cwd=ROOT)
    if result.returncode:
        return result.returncode
    # Testcontainers can disable a class when Docker is unavailable. Gradle still exits 0.
    try:
        total = verify_reports(ROOT / "build/test-results/test")
    except (OSError, ET.ParseError, ValueError) as error:
        print(f"Recovery verification incomplete. {error}", file=sys.stderr)
        return 1
    print(f"Recovery verification complete. {total} passed, 0 skipped.")
    return 0


if __name__ == "__main__":
    sys.exit(main())
