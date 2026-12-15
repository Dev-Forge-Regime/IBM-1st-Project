"""Check links, identities and request keys across a restore or service rollback."""

import argparse
from datetime import datetime
import json
from pathlib import Path

from service_pair_smoke import Service, order_notice, workbook_sha


BOOKINGS = "/api/space-reservations"
SOURCE = "/api/ai/policies/source"
POLICIES = {"tenant": "입주정책검증 입주자 전용 기준", "admin": "운영정책검증 제한된 운영 기준"}
STATE = Path("/state/recovery.json")


def policy_reference(service: Service, token: str, audience: str) -> dict:
    text = POLICIES[audience]
    reply = service.data("/api/ai/search/rag", token=token, data={"query": text.split()[0]})
    sources = reply["metadata"]["policy_sources"]
    source = next(row for row in sources if row["path"] == f"{audience}/guide.txt")
    reference = {key: source[key] for key in ("path", "revision", "entry")}
    if text not in service.data(SOURCE, token=token, data=reference)["answer"]:
        raise AssertionError("The policy reference did not resolve to its original text")
    return reference


def prepare(service: Service, tenant: str, admin: str) -> None:
    for audience, text in POLICIES.items():
        directory = Path("/backup/policies") / audience
        directory.mkdir()
        (directory / "guide.txt").write_text(text, encoding="utf-8")
    contracts = service.data("/api/contracts/me", token=tenant)
    end = next(row["contractEnd"] for row in contracts if row["contractId"] == 974001)
    day = datetime.fromisoformat(end).date().isoformat()
    booking = {
        "buildingId": 1, "spaceId": 974003, "srNoPeople": 1, "idempotencyKey": "d" * 32,
        "srStartAt": f"{day}T10:00", "srEndAt": f"{day}T12:00",
    }
    STATE.write_text(json.dumps({
        "booking": booking,
        "reservation_id": service.data(BOOKINGS, token=tenant, data=booking)["reservationId"],
        "payment": service.data("/api/payments/my/940001", token=tenant),
        "tenant": policy_reference(service, tenant, "tenant"),
        "admin": policy_reference(service, admin, "admin"),
    }), encoding="utf-8")
    print("Captured booking, payment and policy references before recovery")


def verify_booking(service: Service, saved: dict, tenant: str, other: str, phase: str) -> None:
    booking = saved["booking"]
    original = service.data(BOOKINGS, token=tenant, data=booking)
    reservation = original["reservationId"]
    if reservation != saved["reservation_id"]:
        raise AssertionError("The original request key created a second booking")
    competing = {**booking, "idempotencyKey": "e" * 32}
    if phase == "return":
        # A late retry of the original cancellation must leave the replacement occupied.
        if original["srSt"] != "cancelled":
            raise AssertionError("The cancellation made during rollback was lost")
        service.data(f"{BOOKINGS}/cancel/{reservation}", token=tenant, method="PUT")
        replacement = service.data(BOOKINGS, token=other, data=competing)
        if (replacement["reservationId"] != saved["replacement_id"]
                or replacement["srSt"] not in ("requested", "confirmed")):
            raise AssertionError("The previous version's booking was lost or duplicated")
        service.request(BOOKINGS, token=tenant, data={**booking, "idempotencyKey": "f" * 32}, status=409)
        service.data(f"{BOOKINGS}/cancel/{saved['replacement_id']}", token=other, method="PUT")
        return

    service.request(BOOKINGS, token=other, data=competing, status=409)
    service.data(f"{BOOKINGS}/cancel/{reservation}", token=tenant, method="PUT")
    if phase == "rollback":
        # Use the same key that was rejected while the slot was occupied.
        saved["replacement_id"] = service.data(BOOKINGS, token=other, data=competing)["reservationId"]
        if saved["replacement_id"] == reservation:
            raise AssertionError("The replacement reused another resident's booking")
        STATE.write_text(json.dumps(saved), encoding="utf-8")


def verify(service: Service, tenant: str, admin: str, phase: str) -> None:
    saved = json.loads(STATE.read_text(encoding="utf-8"))
    files = json.loads(Path("/state/service-pair.json").read_text(encoding="utf-8"))
    other = service.login("pair-next")
    if service.data("/api/payments/my/940001", token=tenant) != saved["payment"]:
        raise AssertionError("The payment changed during recovery")
    for kind, owner, denied in (("summary", tenant, admin), ("order", admin, tenant)):
        link = files[kind + "_link"]
        if workbook_sha(service.request(link, token=owner)) != files[kind + "_sha"]:
            raise AssertionError(f"The restored {kind} workbook changed")
        service.request(link, status=401)
        service.request(link, token=denied, status=403)
        service.request(link, token=other, status=403)

    for audience, token in (("tenant", tenant), ("admin", admin)):
        if policy_reference(service, token, audience) != saved[audience]:
            raise AssertionError("Restored policy references changed")
    service.request(SOURCE, token=tenant, data=saved["admin"], status=404)

    verify_booking(service, saved, tenant, other, phase)

    # A fresh callback container loses its first successful response again.
    request_id = files["order_request"]["requestId"]
    path = f"/api/ai/payment/order-form/requests/{request_id}"
    before = service.data(path, token=admin)
    if before["metadata"]["event_status"] != {"status": "unconfirmed", "retryable": True}:
        raise AssertionError("The pending delivery did not survive recovery")
    if service.data(path + "/notification/retry", token=admin, data={}) != before:
        raise AssertionError("A second lost receipt must keep the same retryable order")
    if order_notice(service, admin, request_id) != files["notice_id"]:
        raise AssertionError("Recovery replay duplicated the original administrator notice")
    print(f"{phase} payment, both downloads, access rules, policies, booking and pending notice passed")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("phase", choices=["prepare", "verify", "rollback", "return"])
    phase = parser.parse_args().phase
    spring = Service("http://spring:8080")
    tenant, admin = spring.login("pair-tenant"), spring.login("pair-admin")
    if phase == "prepare":
        prepare(spring, tenant, admin)
    else:
        verify(spring, tenant, admin, phase)
