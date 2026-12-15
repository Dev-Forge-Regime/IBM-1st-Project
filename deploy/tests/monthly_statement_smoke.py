"""Check the authenticated monthly XLSX against the disposable service-pair fixtures."""
from io import BytesIO
from xml.etree import ElementTree
from zipfile import ZipFile

from service_pair_smoke import Service, require_path, workbook_sha


def cells(book: ZipFile, index: int) -> dict[str, str]:
    sheet = ElementTree.fromstring(book.read(f"xl/worksheets/sheet{index}.xml"))
    return {cell.attrib["r"]: "".join(cell.itertext()) for cell in sheet.findall("./{*}sheetData/{*}row/{*}c")}


def verify() -> None:
    service = Service("http://spring:8080")
    owner = service.login("pair-tenant")
    other = service.login("pair-next")
    admin = service.login("pair-admin")
    guest = service.data("/api/auth/guest-token", data={})["accessToken"]
    path = "/api/payments/my/monthly-statement"
    selection = {"month": "2026-12", "userId": "pair-admin", "payments": []}
    service.request(path, data=selection, status=401)
    service.request(path, token=guest, data=selection, status=403)
    service.request(path, token=owner, data={"month": "2026-13"}, status=400)
    service.request(path, token=other, data=selection, status=404)

    def download(filters: dict, count: int) -> bytes:
        result = service.data(path, token=owner, data=filters)
        if result["month"] != filters["month"] or result["paymentCount"] != count:
            raise AssertionError("Statement did not match the selected account, month and type")
        link = require_path(result["downloadUrl"], r"/api/files/[1-9][0-9]*/download")
        service.request(link, status=401)
        for token in (other, admin, guest):
            service.request(link, token=token, status=403)
        data = service.request(link, token=owner)
        workbook_sha(data)
        return data

    with ZipFile(BytesIO(download(selection, 3))) as book:
        totals, details = cells(book, 1), cells(book, 2)
        if [totals[f"{col}3"] for col in "ABCDE"] != ["KRW", "16000", "11000", "5000", "0"]:
            raise AssertionError("Incorrect confirmed refunds in the KRW total")
        if [totals[f"{col}4"] for col in "ABCDE"] != ["USD", "20", "-", "-", "1"]:
            raise AssertionError("Unresolved USD refund was lost")
        rows = {value: details["J" + ref[1:]] for ref, value in details.items() if ref.startswith("A") and ref != "A1"}
        if rows != {"940001": "5000", "940002": "0", "940005": "-"}:
            raise AssertionError("Unexpected payments or balances")
    with ZipFile(BytesIO(download({**selection, "targetType": "order"}, 1))) as book:
        details = cells(book, 2)
        if details["A2"] != "940001" or "A3" in details or cells(book, 1)["B3"] != "10000":
            raise AssertionError("Payment type filter did not apply to both sheets")
    service.request(path, token=owner, data={"month": "2026-11"}, status=422)
    with ZipFile(BytesIO(download({"month": "2026-11", "targetType": "order"}, 2000))) as book:
        details = cells(book, 2)
        if details["A2"] != "952000" or details["A2001"] != "950001" or cells(book, 1)["D3"] != "20000":
            raise AssertionError("The maximum-size statement lost payments or summed the wrong scope")
    print("Monthly payment workbook contents and owner-only downloads passed")


if __name__ == "__main__":
    verify()
