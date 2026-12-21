#!/usr/bin/env bash
set -euo pipefail

cd "$(dirname "$0")"
files=(-f service-pair.compose.yml)
if [[ $# == 1 && ( $1 == --restore || $1 == --rollback ) ]]; then
    files+=(-f recovery.compose.yml)
elif (( $# )); then
    echo "Usage: $0 [--restore|--rollback]" >&2
    exit 2
fi
case "${VERIFY_MONTHLY_STATEMENT:-false}" in
    true|false) ;;
    *) echo "VERIFY_MONTHLY_STATEMENT must be true or false" >&2; exit 2 ;;
esac
: "${SPRING_IMAGE:?Set the Spring image reference with @sha256:...}"
: "${AI_IMAGE:?Set the FastAPI image reference with @sha256:...}"
: "${SPRING_REVISION:?Set the full Spring commit}"
: "${AI_REVISION:?Set the full FastAPI commit}"

validate_reference() {
    local image=$1 revision=$2
    if [[ ! $image =~ ^[^[:space:]@]+@sha256:[0-9a-f]{64}$ || ! $revision =~ ^[0-9a-f]{40}$ ]]; then
        echo "Expected an image reference by digest and its full Git commit" >&2
        return 1
    fi
}

verify_image() {
    local image=$1 revision=$2 actual
    docker pull "$image"
    actual=$(docker image inspect --format '{{index .Config.Labels "org.opencontainers.image.revision"}}' "$image")
    if [[ "$actual" != "$revision" ]]; then
        echo "Image revision label disagrees with the expected commit for $image" >&2
        return 1
    fi
}

validate_reference "$SPRING_IMAGE" "$SPRING_REVISION"
validate_reference "$AI_IMAGE" "$AI_REVISION"
if [[ ${1:-} == --rollback ]]; then
    : "${PREVIOUS_SPRING_IMAGE:?Set the previous Spring image digest}"
    : "${PREVIOUS_SPRING_REVISION:?Set the previous Spring commit}"
    : "${PREVIOUS_AI_IMAGE:?Set the previous FastAPI image digest}"
    : "${PREVIOUS_AI_REVISION:?Set the previous FastAPI commit}"
    validate_reference "$PREVIOUS_SPRING_IMAGE" "$PREVIOUS_SPRING_REVISION"
    validate_reference "$PREVIOUS_AI_IMAGE" "$PREVIOUS_AI_REVISION"
    if [[ ${SPRING_IMAGE##*@} == "${PREVIOUS_SPRING_IMAGE##*@}" && ${AI_IMAGE##*@} == "${PREVIOUS_AI_IMAGE##*@}" ]]; then
        echo "The rollback pair must change at least one image" >&2
        exit 2
    fi
    verify_image "$PREVIOUS_SPRING_IMAGE" "$PREVIOUS_SPRING_REVISION"
    verify_image "$PREVIOUS_AI_IMAGE" "$PREVIOUS_AI_REVISION"
fi
verify_image "$SPRING_IMAGE" "$SPRING_REVISION"
verify_image "$AI_IMAGE" "$AI_REVISION"
project="uniplace-pair-$(python3 -c 'import secrets; print(secrets.token_hex(8))')"
backup=
recovery_point=
restore_seconds=
rollback_seconds=
return_seconds=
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
    local counts active_user=${1:-pair-tenant}
    counts=$(compose exec -T mysql sh -c 'MYSQL_PWD="$MYSQL_PASSWORD" exec mysql -BN -u "$MYSQL_USER" "$MYSQL_DATABASE"' <<'SQL'
SELECT COUNT(*) FROM payment WHERE payment_id=940001 AND user_id='pair-tenant'
  AND payment_st='paid' AND total_price=10000 AND captured_price=10000;
SELECT COUNT(*)=1 AND SUM(refund_st='done' AND refund_price=5000)=1 FROM payment_refund WHERE payment_id=940001;
SELECT COUNT(*) FROM space_reservations WHERE space_id=974003 AND active_slot_start IS NOT NULL;
SELECT k.user_id FROM space_reservation_requests k JOIN space_reservations r USING (reservation_id, user_id)
  WHERE r.space_id=974003 AND r.active_slot_start IS NOT NULL
    AND ((k.user_id='pair-tenant' AND k.idempotency_key=REPEAT('d',32))
      OR (k.user_id='pair-next' AND k.idempotency_key=REPEAT('e',32)));
SELECT COUNT(*) FROM ai_order_notification_receipt WHERE owner_id='pair-admin' AND delivered_at IS NOT NULL;
SQL
    )
    if [[ $counts != $'1\n1\n1\n'"$active_user"$'\n1' ]]; then
        echo "Unexpected payment, refund, active booking, request owner or receipt for $active_user: $counts" >&2
        return 1
    fi
}

verify_running_images() {
    local phase=$1 service expected actual
    for service in spring ai; do
        expected=$SPRING_IMAGE
        if [[ $service == ai ]]; then expected=$AI_IMAGE; fi
        expected=$(docker image inspect --format '{{.Id}}' "$expected")
        actual=$(docker inspect --format '{{.Image}}' "$(compose ps -q "$service")")
        if [[ -z $expected || $actual != "$expected" ]]; then
            echo "Unexpected $service image after $phase" >&2
            exit 1
        fi
    done
}

switch_pair() {
    local -x SPRING_IMAGE=$1 AI_IMAGE=$2
    local phase=$3 active_user=$4 mysql_id
    mysql_id=$(compose ps -q mysql)
    # Restart the callback fixture too, so the next successful receipt is lost again.
    compose stop ai callbacks spring
    compose rm -f ai callbacks spring
    compose up -d --wait --wait-timeout 240 spring ai
    if [[ -z $mysql_id || $(compose ps -q mysql) != "$mysql_id" ]]; then
        echo "MySQL was replaced during the pair switch" >&2
        exit 1
    fi
    verify_running_images "$phase"
    verify_records "$active_user"
    recovery_check "$phase"
}

rollback_pair() {
    verify_running_images startup
    recovery_check prepare
    verify_records
    local started=$SECONDS
    switch_pair "$PREVIOUS_SPRING_IMAGE" "$PREVIOUS_AI_IMAGE" rollback pair-tenant
    rollback_seconds=$((SECONDS - started))
    verify_records pair-next
    started=$SECONDS
    switch_pair "$SPRING_IMAGE" "$AI_IMAGE" return pair-next
    return_seconds=$((SECONDS - started))
    echo "Rollback and verification took ${rollback_seconds}s, return and verification took ${return_seconds}s"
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
if [[ ${VERIFY_MONTHLY_STATEMENT:-false} == true ]]; then
    compose exec -T mysql sh -c 'MYSQL_PWD="$MYSQL_PASSWORD" exec mysql -u "$MYSQL_USER" "$MYSQL_DATABASE"' < monthly-statement.sql
    compose run --rm -T --no-deps -e PYTHONPATH=/fixture --entrypoint python smoke - < monthly_statement_smoke.py
fi

compose run --rm -T smoke create http://spring:8080 /state/service-pair.json
if [[ ${1:-} == --restore ]]; then
    restore_pair
elif [[ ${1:-} == --rollback ]]; then
    rollback_pair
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
    python3 - "$PAIR_RECORD_PATH" "$recovery_point" "$restore_seconds" "$rollback_seconds" "$return_seconds" <<'PY'
import json
import os
from pathlib import Path
import sys

def pair(prefix=""):
    return {
        service.lower(): {"image": os.environ[prefix + service + "_IMAGE"],
                          "revision": os.environ[prefix + service + "_REVISION"]}
        for service in ("SPRING", "AI")
    }

path, point, seconds, rollback_seconds, return_seconds = sys.argv[1:]
record = pair()
if os.environ.get("VERIFY_MONTHLY_STATEMENT") == "true":
    record["monthly_statement"] = True
if point:
    record["recovery"] = {"point_utc": point, "restore_seconds": int(seconds)}
if rollback_seconds:
    record["rollback"] = {"previous": pair("PREVIOUS_"), "rollback_seconds": int(rollback_seconds),
                          "return_seconds": int(return_seconds)}
Path(path).write_text(json.dumps(record, indent=2) + "\n", encoding="utf-8")
PY
fi
