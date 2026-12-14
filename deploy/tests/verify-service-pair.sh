#!/usr/bin/env bash
set -euo pipefail

cd "$(dirname "$0")"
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
compose() {
    docker compose --env-file /dev/null -f service-pair.compose.yml -p "$project" "$@"
}

cleanup() {
    local result=$?
    if (( result != 0 )); then
        compose logs --no-color spring ai mysql callbacks >&2 || true
    fi
    compose down -v --remove-orphans
}
trap cleanup EXIT

compose up -d --wait --wait-timeout 240 mysql spring ai
compose exec -T mysql sh -c 'MYSQL_PWD="$MYSQL_PASSWORD" exec mysql -u "$MYSQL_USER" "$MYSQL_DATABASE"' < service-pair.sql

compose run --rm -T smoke create http://spring:8080 /state/service-pair.json
initial_ai=$(compose ps -q ai)
compose up -d --no-deps --force-recreate --wait --wait-timeout 240 ai
if [[ "$initial_ai" == "$(compose ps -q ai)" ]]; then
    echo "Expected a new AI container holding the same order volume" >&2
    exit 1
fi
compose run --rm -T smoke restart http://spring:8080 /state/service-pair.json

if [[ -n ${PAIR_RECORD_PATH:-} ]]; then
    python3 - "$PAIR_RECORD_PATH" "$SPRING_IMAGE" "$SPRING_REVISION" "$AI_IMAGE" "$AI_REVISION" <<'PY'
import json
from pathlib import Path
import sys

path, spring_image, spring_revision, ai_image, ai_revision = sys.argv[1:]
Path(path).write_text(json.dumps({
    "spring": {"image": spring_image, "revision": spring_revision},
    "ai": {"image": ai_image, "revision": ai_revision},
}, indent=2) + "\n", encoding="utf-8")
PY
fi
