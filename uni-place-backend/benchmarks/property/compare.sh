#!/usr/bin/env bash
# Run two trusted Spring Boot JARs with the same Flyway schema, each bound to loopback.
set -euo pipefail
if (( $# != 2 )); then
  echo "Usage: bash compare.sh <before.jar> <after.jar>" >&2
  exit 2
fi
before=$(realpath -e "$1")
after=$(realpath -e "$2")
here=$(cd "$(dirname "$0")" && pwd)
out=$(mktemp -d)
printf 'Benchmark directory %s\n' "$out"
sha256sum "$before" "$after" > "$out/jars.txt"
mkdir "$out/before" "$out/after"
container=$(docker run -d --rm -p 127.0.0.1::3306 --tmpfs /var/lib/mysql:size=900m \
  -e MYSQL_RANDOM_ROOT_PASSWORD=yes -e MYSQL_DATABASE=timing -e MYSQL_USER=timing \
  -e MYSQL_PASSWORD=timing-fixture mysql:8.4)
pids=()
cleanup() {
  for pid in "${pids[@]}"; do kill "$pid" 2>/dev/null || true; done
  docker stop "$container" >/dev/null
}
trap cleanup EXIT

database() {
  docker exec -i -e MYSQL_PWD=timing-fixture "$container" mysql --protocol=TCP -utiming -N -B timing "$@"
}
for ((i=0; i<90; i++)); do
  if database -e 'SELECT 1' >/dev/null 2>&1; then break; fi
  sleep 1
done
database -e 'SELECT VERSION()' > "$out/mysql-version.txt"
port=$(docker port "$container" 3306/tcp)
url="jdbc:mysql://127.0.0.1:${port##*:}/timing?allowPublicKeyRetrieval=true&useSSL=false&serverTimezone=Asia/Seoul"
start_app() {
  local label=$1 jar=$2 log="$out/$1.log"
  (
    cd "$out/$label"
    exec env -i PATH="$PATH" HOME="$out/$label" DB_URL="$url" DB_USERNAME=timing DB_PASSWORD=timing-fixture \
      JAVA_HOME="${JAVA_HOME:-}" MAIL_USERNAME=timer@example.invalid MAIL_PASSWORD=local-fixture \
      SERVER_PORT=0 SERVER_ADDRESS=127.0.0.1 PAYMENT_RECONCILE_ENABLED=false STORAGE_TYPE=local \
      FILE_UPLOAD_PATH="$out/uploads" AI_FASTAPI_BASE_URL=http://127.0.0.1:1 \
      java -Duser.timezone=Asia/Seoul -Xmx768m -jar "$jar" --inspection.analysis.dispatch-enabled=false
  ) > "$log" 2>&1 &
  local pid=$!
  pids+=("$pid")
  for ((i=0; i<120; i++)); do
    if grep -q 'Started Application in' "$log"; then
      sed -n 's/.*Tomcat started on port \([0-9]*\).*/\1/p' "$log" | tail -1 > "$out/$label.port"
      return
    fi
    kill -0 "$pid" 2>/dev/null || break
    sleep 1
  done
  tail -30 "$log" >&2
  return 1
}
start_app before "$before"
day=$(database < "$here/fixtures.sql")
start_app after "$after"
python3 "$here/measure.py" "$out" "$container" "$day"
