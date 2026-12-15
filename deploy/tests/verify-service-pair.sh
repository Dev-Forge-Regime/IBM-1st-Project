#!/usr/bin/env bash
set -euo pipefail

cd "$(dirname "$0")"
files=(-f service-pair.compose.yml)
if [[ $# == 1 && $1 == --restore ]]; then
    files+=(-f recovery.compose.yml)
elif (( $# )); then
    echo "Usage: $0 [--restore]" >&2
    exit 2
fi
: "${SPRING_IMAGE:?Set the Spring image reference with @sha256:...}"
: "${AI_IMAGE:?Set the FastAPI image reference with @sha256:...}"
: "${SPRING_REVISION:?Set the full Spring commit}"
: "${AI_REVISION:?Set the full FastAPI commit}"

verify_image() {
    local image=$1 revision=$2 actual
    if [[ ! $image =~ ^[^[:space:]@]+@sha256:[0-9a-f]{64}$ || ! $revision =~ ^[0-9a-f]{40}$ ]]; then
        echo "Expected an image reference by digest and its full Git commit" >&2
        return 1
    fi
    docker pull "$image"
    actual=$(docker image inspect --format '{{index .Config.Labels "org.opencontainers.image.revision"}}' "$image")
    if [[ "$actual" != "$revision" ]]; then
        echo "Image revision label disagrees with the expected commit for $image" >&2
        return 1
    fi
}

verify_image "$SPRING_IMAGE" "$SPRING_REVISION"
verify_image "$AI_IMAGE" "$AI_REVISION"
project="uniplace-pair-$(python3 -c 'import secrets; print(secrets.token_hex(8))')"
backup=
recovery_point=
restore_seconds=
compose() {
    docker compose --env-file /dev/null "${files[@]}" -p "$project" "$@"
}

cleanup() {
    local result=$?
    if (( result != 0 )); then
        compose logs --no-color spring ai mysql callbacks >&2 || true
    fi
    if [[ -n $backup ]]; then
        rm -f "$backup/pair.sql" "$backup/files.tar" "$backup/checksums"
        rmdir "$backup"
    fi
    compose down -v --remove-orphans
}
trap cleanup EXIT

recovery_check() {
    compose run --rm -T --no-deps --entrypoint python smoke /fixture/service_pair_recovery.py "$1"
}

verify_records() {
    local counts
    counts=$(compose exec -T mysql sh -c 'MYSQL_PWD="$MYSQL_PASSWORD" exec mysql -BN -u "$MYSQL_USER" "$MYSQL_DATABASE"' <<'SQL'
SELECT COUNT(*) FROM payment WHERE payment_id=940001 AND user_id='pair-tenant'
  AND payment_st='paid' AND total_price=10000 AND captured_price=10000;
SELECT COUNT(*) FROM payment_refund WHERE payment_id=940001 AND refund_st='done' AND refund_price=5000;
SELECT COUNT(*) FROM space_reservations WHERE space_id=974003 AND active_slot_start IS NOT NULL;
SELECT COUNT(*) FROM space_reservation_requests k JOIN space_reservations r USING (reservation_id, user_id)
  WHERE k.user_id='pair-tenant' AND k.idempotency_key=REPEAT('d',32) AND r.space_id=974003 AND r.active_slot_start IS NOT NULL;
SELECT COUNT(*) FROM ai_order_notification_receipt WHERE owner_id='pair-admin' AND delivered_at IS NOT NULL;
SQL
    )
    if [[ $counts != $'1\n1\n1\n1\n1' ]]; then
        echo "Unexpected payment, refund, active booking, request key or receipt count: $counts" >&2
        return 1
    fi
}

restore_pair() {
    recovery_check prepare
    compose stop ai callbacks spring
    verify_records
    recovery_point=$(date -u +%FT%TZ)
    backup=$(mktemp -d)
    compose exec -T mysql sh -c 'MYSQL_PWD="$MYSQL_PASSWORD" exec mysqldump --single-transaction --hex-blob --no-tablespaces --set-gtid-purged=OFF -u "$MYSQL_USER" "$MYSQL_DATABASE"' > "$backup/pair.sql"
    compose run --rm -T --no-deps --entrypoint tar smoke -C /backup -cf - . > "$backup/files.tar"
    (cd "$backup" && sha256sum pair.sql files.tar > checksums)
    compose down -v

    # A new project cannot reuse the original database, networks or named volumes.
    project+="-restored"
    local started=$SECONDS
    (cd "$backup" && sha256sum -c checksums)
    compose up -d --wait --wait-timeout 240 mysql
    compose exec -T mysql sh -c 'MYSQL_PWD="$MYSQL_PASSWORD" exec mysql -u "$MYSQL_USER" "$MYSQL_DATABASE"' < "$backup/pair.sql"
    compose run --rm -T --no-deps --entrypoint tar smoke -C /backup -xf - < "$backup/files.tar"
    compose up -d --wait --wait-timeout 240 spring ai
    verify_records
    recovery_check verify
    restore_seconds=$((SECONDS - started))
    echo "Recovery point $recovery_point, restore and API checks completed in ${restore_seconds}s"
}

compose up -d --wait --wait-timeout 240 mysql spring ai
compose exec -T mysql sh -c 'MYSQL_PWD="$MYSQL_PASSWORD" exec mysql -u "$MYSQL_USER" "$MYSQL_DATABASE"' < service-pair.sql

compose run --rm -T smoke create http://spring:8080 /state/service-pair.json
if [[ ${1:-} == --restore ]]; then
    restore_pair
else
    initial_ai=$(compose ps -q ai)
    compose up -d --no-deps --force-recreate --wait --wait-timeout 240 ai
    if [[ "$initial_ai" == "$(compose ps -q ai)" ]]; then
        echo "Expected a new AI container holding the same order volume" >&2
        exit 1
    fi
fi
compose run --rm -T smoke restart http://spring:8080 /state/service-pair.json

if [[ -n ${PAIR_RECORD_PATH:-} ]]; then
    python3 - "$PAIR_RECORD_PATH" "$SPRING_IMAGE" "$SPRING_REVISION" "$AI_IMAGE" "$AI_REVISION" "$recovery_point" "$restore_seconds" <<'PY'
import json
from pathlib import Path
import sys

path, spring_image, spring_revision, ai_image, ai_revision, point, seconds = sys.argv[1:]
record = {
    "spring": {"image": spring_image, "revision": spring_revision},
    "ai": {"image": ai_image, "revision": ai_revision},
}
if point:
    record["recovery"] = {"point_utc": point, "restore_seconds": int(seconds)}
Path(path).write_text(json.dumps(record, indent=2) + "\n", encoding="utf-8")
PY
fi
