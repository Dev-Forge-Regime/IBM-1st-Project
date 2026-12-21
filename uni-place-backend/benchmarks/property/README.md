# Property and booking HTTP comparison

Run this opt-in comparison with JDK 21, Docker, Python 3.11 and two trusted JARs using
the same Flyway schema. From `uni-place-backend`, build the reference and checkout
with the same JDK. The reference is the last commit before the directory and schedule
query changes.

```bash
base=$(mktemp -d)
git -C .. archive 0779869b uni-place-backend | tar -x -C "$base"
(cd "$base/uni-place-backend" && bash gradlew --max-workers=2 bootJar)
bash gradlew --max-workers=2 bootJar
bash benchmarks/property/compare.sh "$base"/uni-place-backend/build/libs/*SNAPSHOT.jar build/libs/*SNAPSHOT.jar
```

The script starts an isolated MySQL 8.4 container and two Spring processes on loopback.
It creates one tenant with an active contract, 50 buildings, 50 spaces, 600 file records
and 6,000 reservations across 30 days. Both versions see the same data. No production database
or application settings are required. Allow room for two JVMs and a 900 MiB MySQL tmpfs.

- `GET /api/space-reservations/spaces` uses the tenant's token. The test checks the last day
  of the contract in Seoul time. Requested and confirmed reservations block their intervals.
  Cancelled and ended bookings leave 08, 14, 16 and 18 o'clock starts available.
- Anonymous `GET /api/buildings` verifies descending order and the local view link for the first
  visible image. A deleted image and a PDF come first. Two eligible images share the same
  display order and the lower file ID wins.

For each route and page size (5 and 50), the runner warms each version with 80 requests.
It measures the change in MySQL's global `Com_select` over ten separate serial requests
and reports the average SELECT count per request. Background database activity can affect
this figure. The integration tests also check Hibernate statement counts directly.

Four rounds of 64 requests per version run at each concurrency (one or eight clients).
The first version alternates by round. Connections open before timing. The timer starts
before sending each request and stops after reading the full body. Every measured response
must match the validated reference bytes. A failure stops the run.

The printed temporary directory contains `summary.json` (median, nearest-rank p95, counts and
response hashes), `requests.csv`, `jars.txt`, the MySQL version and the server logs.
Compare the per-round samples on an otherwise idle machine before treating a p95 difference
as a regression. These local figures do not establish a production latency target.

Run the database regression tests independently with Docker available.

```bash
bash gradlew test --tests '*SpaceBookingMySqlTest' --tests '*BuildingListingMySqlTest'
```

## Local comparison with 0779869b

The same Spring Boot 4.2.0 and JDK 21 applications ran against MySQL 8.4.13 on a
four-core Linux quota. All 4,096 measured responses matched their checked reference.
Each latency column shows the baseline and the updated checkout in milliseconds.

| Route | Rows | Clients | SELECTs per request | p50 | p95 |
|---|---:|---:|---|---|---|
| Spaces | 5 | 1 | 7 → 6 | 13.24 → 11.81 | 21.52 → 22.58 |
| Spaces | 5 | 8 | 7 → 6 | 37.20 → 33.83 | 58.77 → 54.14 |
| Spaces | 50 | 1 | 7 → 6 | 12.96 → 10.92 | 18.52 → 18.92 |
| Spaces | 50 | 8 | 7 → 6 | 38.81 → 31.92 | 52.87 → 54.41 |
| Buildings | 5 | 1 | 3 → 2 | 4.60 → 3.24 | 9.72 → 4.95 |
| Buildings | 5 | 8 | 3 → 2 | 12.95 → 11.30 | 19.92 → 17.36 |
| Buildings | 50 | 1 | 3 → 2 | 5.26 → 3.88 | 9.16 → 7.72 |
| Buildings | 50 | 8 | 3 → 2 | 16.28 → 11.37 | 27.23 → 20.50 |

The directory query uses a lateral join supported by MySQL 8.0.14 and later.
The schedule saved one SELECT at both sizes and its median fell in every case.
Its p95 rose by 0.40–1.54 ms in three cases. Recheck tail latency on production-like
hardware before setting a budget.
