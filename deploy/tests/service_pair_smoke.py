"""Exercise the document and administrator paths through the real Spring HTTP API."""

import argparse
from base64 import b64decode
from datetime import datetime, timedelta, timezone
import hashlib
import io
import json
from pathlib import Path
import re
from time import monotonic, sleep
from urllib.error import HTTPError
from urllib.parse import urlsplit
from urllib.request import Request, urlopen
from zipfile import ZipFile


class Service:
    def __init__(self, base: str):
        self.base = base.rstrip("/")

    def request(self, path: str, *, token: str | None = None, data: dict | bytes | None = None,
                status: int = 200, content_type: str = "application/json", method: str | None = None) -> bytes:
        headers = {"Content-Type": content_type} if data is not None else {}
        if token:
            headers["Authorization"] = f"Bearer {token}"
        body = json.dumps(data).encode() if isinstance(data, dict) else data
        try:
            with urlopen(Request(self.base + path, headers=headers, data=body, method=method), timeout=40) as response:
                if response.status != status:
                    raise AssertionError(f"{path}: expected HTTP {status}, got {response.status}")
                return response.read()
        except HTTPError as error:
            if error.code != status:
                raise AssertionError(f"{path}: expected HTTP {status}, got {error.code}") from error
            return error.read()

    def data(self, path: str, **options) -> dict:
        payload = json.loads(self.request(path, **options))
        if not payload.get("success"):
            raise AssertionError(f"{path}: missing success in response")
        return payload["data"]

    def login(self, email: str) -> str:
        return self.data("/api/auth/login", data={
            "userEmail": email + "@example.invalid", "userPwd": "BookingTest2026!",
        })["accessToken"]


def workbook_sha(body: bytes) -> str:
    with ZipFile(io.BytesIO(body)) as archive:
        if "xl/workbook.xml" not in archive.namelist() or archive.testzip() is not None:
            raise AssertionError("Download is not an intact XLSX workbook")
    return hashlib.sha256(body).hexdigest()


def require_path(url: str, pattern: str) -> str:
    path = urlsplit(url).path
    if url != path or not re.fullmatch(pattern, path):
        raise AssertionError("Unexpected document link")
    return path


def order_notice(service: Service, admin: str, request_id: str) -> int:
    notices = service.data("/api/notifications", token=admin)["notifications"]["content"]
    matches = [n for n in notices if n["code"] == "ORDER_FORM_READY"]
    if len(matches) != 1 or matches[0]["urlPath"] != f"/admin/roomservice?orderRequestId={request_id}":
        raise AssertionError("Expected one administrator notice pointing to the original order")
    return matches[0]["notificationId"]


def verify_stock_alerts(service: Service, admin: str, tenant: str) -> None:
    route = "/api/ai/admin/stock-alerts"
    service.request(route, status=401)
    service.request(route, token=tenant, status=403)
    result = service.data(route, token=admin)
    if set(result) != {"alert"} or not isinstance(result["alert"], (str, type(None))):
        raise AssertionError("Unexpected administrator stock alert payload")


def verify_creation(service: Service, state: Path) -> None:
    tenant = service.login("pair-tenant")
    admin = service.login("pair-admin")
    verify_stock_alerts(service, admin, tenant)
    summary_path = "/api/ai/payment/summary"
    summary_request = {"paymentId": "940001", "userId": "pair-admin", "totalPrice": 1}
    summary = service.data(summary_path, token=tenant, data=summary_request)
    amounts = summary["paymentAmounts"]
    for field, expected in {"requested": "10000", "captured": "10000", "refunded": "5000"}.items():
        if amounts.get(field) != expected:
            raise AssertionError(f"Payment summary returned an unexpected {field} amount")
    summary_link = require_path(summary["downloadUrl"], r"/api/files/[0-9]+/download")
    summary_sha = workbook_sha(service.request(summary_link, token=tenant))
    service.request(summary_link, token=admin, status=403)

    admin_chat = "/api/ai/chat/admin-chatbot"
    chat_request = {"userId": "pair-tenant", "prompt": "재고 부족 상품 보여줘"}
    service.request(admin_chat, token=tenant, data=chat_request, status=403)
    if "Service pair stock fixture" not in service.data(admin_chat, token=admin, data=chat_request)["answer"]:
        raise AssertionError("Administrator stock query did not return the seeded item")
    print("Payment document upload and ownership, and the administrator tool callback passed")

    order_request = {
        "requestId": "a" * 32, "buildingId": 1, "approved": True,
        "approvedItems": [{"prod_nm": "Service pair stock fixture", "order_qty": 2, "unit_price": 1000}],
    }
    order = service.data("/api/ai/payment/order-form", data=order_request, token=admin)["metadata"]
    if order["event_status"] != {"status": "unconfirmed", "retryable": True}:
        raise AssertionError("Losing the first receipt must leave a retryable notification")
    notice_id = order_notice(service, admin, order_request["requestId"])
    name = order["file_name"]
    if not re.fullmatch(r"purchase_order_[0-9a-f]{64}\.xlsx", name):
        raise AssertionError("Order generation did not return a tracked file")
    order_link = f"/api/ai/payment/order-form/download/{name}"
    order_sha = workbook_sha(service.request(order_link, token=admin))
    service.request(order_link, token=tenant, status=403)
    state.write_text(json.dumps({
        "order_request": order_request, "order_link": order_link, "order_sha": order_sha, "notice_id": notice_id,
        "summary_link": summary_link, "summary_sha": summary_sha,
    }), encoding="utf-8")
    print("Spring committed the notice and the workbook remained downloadable after response loss")


PHOTO = b64decode("iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mNk+A8AAQUBAScY42YAAAAASUVORK5CYII=")
INSPECTIONS = "/api/admin/inspections"


def submit_photo(service: Service, admin: str, key: str) -> dict:
    fields = {"spaceType": "building", "spaceId": "1", "requestId": key}
    parts = [f'--fixture\r\nContent-Disposition: form-data; name="{name}"\r\n\r\n{value}\r\n'.encode()
             for name, value in fields.items()]
    parts.append(b'--fixture\r\nContent-Disposition: form-data; name="afterImage"; filename="sample.png"\r\n'
                 b'Content-Type: image/png\r\n\r\n' + PHOTO + b'\r\n--fixture--\r\n')
    return service.data(INSPECTIONS + "?async=true", token=admin, status=202, data=b"".join(parts),
                        content_type="multipart/form-data; boundary=fixture")


def wait_for_result(service: Service, admin: str, key: str, expected: str) -> dict:
    deadline = monotonic() + 40
    while monotonic() < deadline:
        result = service.data(f"{INSPECTIONS}/requests/{key}", token=admin)
        status = result["inspectionStatus"]
        if status not in ("analysis_pending", "analysis_running"):
            if status != expected or result["tickets"]:
                raise AssertionError(f"Unexpected inspection result {status}, expected {expected} with no tickets")
            return result
        sleep(0.5)
    raise AssertionError("Inspection worker did not finish")


def verify_inspections(service: Service, admin: str, tenant: str) -> None:
    first_key, second_key = "1" * 32, "2" * 32
    first = submit_photo(service, admin, first_key)
    # Submit the next photo without waiting for the first analysis to finish.
    submit_photo(service, admin, second_key)
    baseline = wait_for_result(service, admin, first_key, "completed")
    replay = submit_photo(service, admin, first_key)
    for field in ("inspectionId", "analysisId", "afterFileId"):
        if first[field] != baseline[field] or first[field] != replay[field]:
            raise AssertionError(f"Replaying an inspection changed {field}")
    result = wait_for_result(service, admin, second_key, "no_change")
    if result["beforeFileId"] != first["afterFileId"] or result["changePercent"] != 0:
        raise AssertionError("The saved baseline did not reach the comparison service")
    for field in ("beforeFileId", "afterFileId", "diffFileId"):
        path = f"/api/files/{result[field]}/view"
        service.request(path, token=tenant, status=403)
        image = service.request(path, token=admin)
        if not image.startswith(b"\x89PNG") or (field != "diffFileId" and image != PHOTO):
            raise AssertionError(f"Incorrect photo at {field}")
    print("Queued inspection, receipt recovery, duplicate upload and unchanged photo comparison passed")


def verify_delegations(service: Service, admin: str, tenant: str) -> None:
    manage = "/api/admin/buildings/1/delegations"
    access = "/api/building-access/1"
    summary = access + "/summary?scope=INSPECTION_READ"
    expires = datetime.now(timezone.utc) + timedelta(hours=1)
    grant = {"requestId": "e" * 32, "userId": "pair-tenant", "scope": "INSPECTION_READ",
             "expiresAt": expires.isoformat(timespec="seconds").replace("+00:00", "Z")}
    service.request(access + "/inspections", token=tenant, status=403)
    receipt = service.data(manage, token=admin, data=grant)
    active = service.data("/api/building-access/me", token=tenant)
    if active != [receipt] or receipt["status"] != "ACTIVE":
        raise AssertionError("The tenant must see exactly the assigned inspection scope")
    service.request(access + "/contracts", token=tenant, status=403)
    rows = service.data(access + "/inspections", token=tenant)
    allowed = {"inspectionId", "spaceId", "spaceType", "inspectionStatus", "createdAt"}
    if rows["totalElements"] != 2 or len(rows["content"]) != 2 or any(set(row) != allowed for row in rows["content"]):
        raise AssertionError("Inspection access must return only the two status records")
    answer = service.data(summary, token=tenant, data={"counts": {"completed": 999}})["answer"]
    if answer != "점검 총 2건입니다. 변화 없음 1건, 완료 1건입니다.":
        raise AssertionError("Expected the server's inspection counts for building 1")
    service.data(f"{manage}/{receipt['delegationId']}/revoke", token=admin, data={})
    if service.data(manage, token=admin, data=grant)["status"] != "REVOKED":
        raise AssertionError("A replay must not restore a revoked grant")
    service.request(access + "/inspections", token=tenant, status=403)
    service.request(summary, token=tenant, data={}, status=403)
    print("Building inspection scope, server counts, revocation and replay passed")


def verify_move_out(service: Service, admin: str, tenant: str, saved: dict) -> None:
    other = service.login("pair-next")
    contracts = service.data("/api/contracts/me", token=tenant)
    last = datetime.fromisoformat(next(c["contractEnd"] for c in contracts if c["contractId"] == 974001))
    bookings = "/api/space-reservations"
    day = last.date().isoformat()
    timetable = f"{bookings}/spaces/974003?buildingId=1&date={day}"

    def slot(date: str) -> dict:
        return {"buildingId": 1, "spaceId": 974003, "srNoPeople": 1,
                "srStartAt": f"{date}T10:00", "srEndAt": f"{date}T12:00"}

    def recommended(token: str, date: str) -> list:
        result = service.data("/api/ai/common-space/recommend", token=token, data=slot(date))
        return result["metadata"]["recommendations"]

    later = (last + timedelta(days=1)).date().isoformat()
    if recommended(tenant, later):
        raise AssertionError("Recommendations extended beyond the end of the lease")
    service.request(bookings, token=tenant, data=slot(later), status=403)
    original = service.data(bookings, token=tenant, data=slot(day))["reservationId"]
    boundary = "pair-handover"
    body = (f'--{boundary}\r\nContent-Disposition: form-data; name="contractStatus"\r\n\r\n'
            f'ended\r\n--{boundary}--\r\n').encode()
    service.data("/api/admin/contracts/974001", token=admin, method="PUT", data=body,
                 content_type=f"multipart/form-data; boundary={boundary}")
    service.request(timetable, token=tenant, status=403)
    former = service.login("pair-tenant")
    cancel = f"{bookings}/cancel/{original}"
    service.request(cancel, token=other, method="PUT", status=403)
    service.data(cancel, token=former, method="PUT")
    available = service.data(timetable, token=other)["availableSlots"]
    starts = {datetime.fromisoformat(s["startAt"]) for s in available}
    choices = recommended(other, day)
    if not choices or datetime.fromisoformat(choices[0]["start_at"]) != last.replace(hour=10) or any(
        c["space_id"] != 974003 or datetime.fromisoformat(c["start_at"]) not in starts for c in choices
    ):
        raise AssertionError("The released booking and recommended time do not match")
    service.data(bookings, token=other, data=slot(day))
    service.data(cancel, token=former, method="PUT")
    if any(datetime.fromisoformat(s["startAt"]) == last.replace(hour=10)
           for s in service.data(timetable, token=other)["availableSlots"]):
        raise AssertionError("A delayed cancellation reopened another resident's booking")
    service.data("/api/payments/my/940001", token=former)
    service.request("/api/payments/my/940001", token=other, status=403)
    if workbook_sha(service.request(saved["summary_link"], token=former)) != saved["summary_sha"]:
        raise AssertionError("The former tenant lost the original summary")
    service.request(saved["summary_link"], token=other, status=403)
    print("Lease boundary, cancellation, recommended slot reuse and former tenant receipts passed")


def verify_restart(service: Service, state: Path) -> None:
    saved = json.loads(state.read_text(encoding="utf-8"))
    admin = service.login("pair-admin")
    tenant = service.login("pair-tenant")
    verify_stock_alerts(service, admin, tenant)
    order_request = saved["order_request"]
    request_id = order_request["requestId"]
    order_link = saved["order_link"]
    request_path = f"/api/ai/payment/order-form/requests/{request_id}"
    status = service.data(request_path, token=admin)
    if status["status"] != "ready":
        raise AssertionError("Order receipt was not restored")
    retried = service.data("/api/ai/payment/order-form", token=admin, data=order_request)["metadata"]
    if order_link.rsplit("/", 1)[-1] != retried["file_name"]:
        raise AssertionError("Order retry changed the file")
    if status["metadata"] != retried or retried["event_status"] != {"status": "unconfirmed", "retryable": True}:
        raise AssertionError("Read or form replay unexpectedly changed notification delivery")
    retry_path = request_path + "/notification/retry"
    service.request(retry_path, data={}, status=401)
    service.request(retry_path, token=tenant, data={}, status=403)
    for _ in range(2):
        confirmed = service.data(retry_path, token=admin, data={})
        expected = {**retried, "event_status": {"status": "sent", "retryable": False}}
        if confirmed["status"] != "ready" or confirmed["metadata"] != expected:
            raise AssertionError("Notification confirmation must preserve the workbook")
    if service.data(request_path, token=admin) != confirmed or order_notice(service, admin, request_id) != saved["notice_id"]:
        raise AssertionError("Notification confirmation must keep the original application notice")
    if workbook_sha(service.request(order_link, token=admin)) != saved["order_sha"]:
        raise AssertionError("Order retry changed the workbook bytes")
    if workbook_sha(service.request(saved["summary_link"], token=tenant)) != saved["summary_sha"]:
        raise AssertionError("The existing payment summary link changed after AI replacement")
    print("After AI replacement, repeated confirmation kept one notice and both original downloads")
    verify_inspections(service, admin, tenant)
    verify_delegations(service, admin, tenant)
    verify_move_out(service, admin, tenant, saved)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("phase", choices=["create", "restart"])
    parser.add_argument("spring_url")
    parser.add_argument("state", type=Path)
    options = parser.parse_args()
    verify = verify_creation if options.phase == "create" else verify_restart
    verify(Service(options.spring_url), options.state)
