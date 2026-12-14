"""Measure the two loopback servers started by compare.sh using synthetic data."""
import csv
import hashlib
import json
import math
import subprocess
import sys
from concurrent.futures import ThreadPoolExecutor
from contextlib import contextmanager
from http.client import HTTPConnection
from pathlib import Path
from statistics import median
from threading import Barrier
from time import perf_counter_ns
from urllib.parse import urlencode

VARIANTS = ("before", "after")
ROUNDS = 4
BATCH = 64
WARMUP = 80


def login(port):
    connection = HTTPConnection("127.0.0.1", port, timeout=15)
    try:
        connection.request("POST", "/api/auth/login", json.dumps({
            "userEmail": "timing@example.invalid", "userPwd": "BookingTest2026!",
            "deviceId": f"property-timing-{port}",
        }), {"Content-Type": "application/json"})
        response = connection.getresponse()
        if response.status != 200:
            raise RuntimeError(f"Login failed with HTTP {response.status}")
        return json.loads(response.read())["data"]["accessToken"]
    finally:
        connection.close()


def request(client, path, count, expected=None, barrier=None):
    port, token = client
    headers = {"Authorization": f"Bearer {token}"} if token else {}
    connection = HTTPConnection("127.0.0.1", port, timeout=20)
    samples = []
    try:
        connection.connect()
        if barrier:
            barrier.wait(timeout=15)
        for _ in range(count):
            start = perf_counter_ns()
            connection.request("GET", path, headers=headers)
            response = connection.getresponse()
            body = response.read()
            samples.append((perf_counter_ns() - start) / 1_000_000)
            if response.status != 200 or (expected is not None and expected != body):
                raise RuntimeError(f"Unexpected HTTP {response.status} or changed response for {path}")
        return body, samples
    finally:
        connection.close()


def validate(body, endpoint, size, day):
    page = json.loads(body)["data"]
    rows = page["content"]
    if b"private-marker" in body or len(rows) != size or page["page"] != 1 or page["size"] != size:
        raise ValueError("Wrong page or private data returned")
    for index, row in enumerate(rows):
        n = 50 - index
        if endpoint == "buildings":
            thumb = 900000 + n * 10 + 4
            if (row["buildingId"] != 800000 + n or row["thumbFileId"] != thumb
                    or row["thumbUrl"] != f"/files/{thumb}/view"):
                raise ValueError("Wrong building order or thumbnail")
        else:
            if (page["totalElements"] != 50 or row["spaceId"] != 810000 + n
                    or row["buildingId"] != 800001 or row["spaceCapacity"] != 8):
                raise ValueError("Wrong schedule page")
            actual = [(s["startAt"][:16], s["endAt"][:16]) for s in row["availableSlots"]]
            wanted = [(f"{day}T{h:02}:00", f"{day}T{h + 2:02}:00") for h in (8, 14, 16, 18)]
            if actual != wanted:
                raise ValueError(f"Incorrect bookable intervals for space {n}")


@contextmanager
def select_counter(container):
    # Use one observer connection. Opening a new mysql CLI for every reading
    # introduces a SELECT during client initialization.
    with subprocess.Popen([
        "docker", "exec", "-i", "-e", "MYSQL_PWD=timing-fixture", container, "mysql",
        "-utiming", "-N", "-B", "--unbuffered",
    ], stdin=subprocess.PIPE, stdout=subprocess.PIPE, text=True) as mysql:
        def read():
            mysql.stdin.write("SHOW GLOBAL STATUS LIKE 'Com_select';\n")
            mysql.stdin.flush()
            key, value = mysql.stdout.readline().split()
            if key != "Com_select":
                raise RuntimeError("Could not read the SELECT counter")
            return int(value)
        yield read


def run(out, container, day):
    ports = {name: int((out / f"{name}.port").read_text()) for name in VARIANTS}
    tokens = {name: login(port) for name, port in ports.items()}
    report = {"day": day, "mysql": (out / "mysql-version.txt").read_text().strip(),
              "rounds": ROUNDS, "requests_per_round": BATCH, "warmup": WARMUP, "cases": []}
    with select_counter(container) as selects, (out / "requests.csv").open("w", newline="") as output:
        writer = csv.writer(output)
        writer.writerow(("endpoint", "size", "workers", "variant", "round", "ms"))
        for endpoint in ("spaces", "buildings"):
            for size in (5, 50):
                params = {"page": 1, "size": size, "direct": "DESC"}
                path = "/api/buildings"
                if endpoint == "spaces":
                    path = "/api/space-reservations/spaces"
                    params.update(buildingId=800001, date=day)
                path += "?" + urlencode(params)
                clients = {v: (ports[v], tokens[v] if endpoint == "spaces" else None) for v in VARIANTS}
                expected, _ = request(clients["before"], path, 1)
                validate(expected, endpoint, size, day)
                counts = {}
                for v in VARIANTS:
                    request(clients[v], path, WARMUP, expected)
                    start = selects()
                    request(clients[v], path, 10, expected)
                    counts[v] = (selects() - start) / 10
                for workers in (1, 8):
                    times = {v: [] for v in VARIANTS}
                    with ThreadPoolExecutor(max_workers=workers) as pool:
                        for iteration in range(ROUNDS):
                            for variant in (VARIANTS if iteration % 2 == 0 else VARIANTS[::-1]):
                                barrier = Barrier(workers)
                                calls = [pool.submit(request, clients[variant], path, BATCH // workers, expected, barrier)
                                         for _ in range(workers)]
                                for call in calls:
                                    _, batch = call.result()
                                    times[variant].extend(batch)
                                    writer.writerows((endpoint, size, workers, variant, iteration + 1, t) for t in batch)
                    for variant, elapsed in times.items():
                        elapsed.sort()
                        case = dict(endpoint=endpoint, size=size, workers=workers, variant=variant, n=len(elapsed),
                                    selects=counts[variant], p50_ms=round(median(elapsed), 2),
                                    p95_ms=round(elapsed[math.ceil(.95 * len(elapsed)) - 1], 2),
                                    sha256=hashlib.sha256(expected).hexdigest())
                        report["cases"].append(case)
                        print(endpoint, size, workers, variant, counts[variant], case["p50_ms"], case["p95_ms"], flush=True)
    (out / "summary.json").write_text(json.dumps(report, indent=2) + "\n")


if __name__ == "__main__":
    run(Path(sys.argv[1]), sys.argv[2], sys.argv[3])
