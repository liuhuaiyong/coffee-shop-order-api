#!/usr/bin/env python3
"""Black-box smoke test for the Coffee Shop API (stdlib only).

Run against a fresh seeded database:
    python scripts/smoke_test.py --base-url http://127.0.0.1:8080

The default owner demo credentials match application.yml. Override them with
COFFEE_OWNER_USERNAME / COFFEE_OWNER_PASSWORD. Each run consumes one small
combo order from stock, so run it against a disposable or freshly seeded DB.
"""

from __future__ import annotations

import argparse
import base64
import json
import os
import re
import sys
import urllib.error
import urllib.request
import uuid


class Client:
    def __init__(self, base_url: str):
        self.base_url = base_url.rstrip("/")

    def request(self, method: str, path: str, body=None, *, raw: bytes | None = None,
                headers: dict[str, str] | None = None):
        hdrs = {"Accept": "application/json"}
        data = raw
        if body is not None:
            data = json.dumps(body, ensure_ascii=False).encode("utf-8")
            hdrs["Content-Type"] = "application/json"
        if headers:
            hdrs.update(headers)
        req = urllib.request.Request(self.base_url + path, data=data, headers=hdrs, method=method)
        try:
            with urllib.request.urlopen(req, timeout=10) as resp:
                status, resp_headers, payload = resp.status, dict(resp.headers), resp.read()
        except urllib.error.HTTPError as exc:
            status, resp_headers, payload = exc.code, dict(exc.headers), exc.read()
        text = payload.decode("utf-8", errors="replace")
        try:
            parsed = json.loads(text) if text else None
        except json.JSONDecodeError:
            parsed = text
        return status, resp_headers, parsed


def check(condition: bool, message: str) -> None:
    if not condition:
        raise AssertionError(message)


def expect_error(result, status: int, code: str) -> dict:
    actual_status, _, payload = result
    check(actual_status == status, f"expected HTTP {status}, got {actual_status}: {payload}")
    check(isinstance(payload, dict) and payload.get("code") == code,
          f"expected error code {code}, got: {payload}")
    check(bool(payload.get("message")), f"error must carry a message: {payload}")
    return payload


def main() -> int:
    parser = argparse.ArgumentParser()
    parser.add_argument("--base-url", default=os.environ.get("COFFEE_BASE_URL", "http://127.0.0.1:8080"))
    parser.add_argument("--owner-username", default=os.environ.get("COFFEE_OWNER_USERNAME", "owner"))
    parser.add_argument("--owner-password", default=os.environ.get("COFFEE_OWNER_PASSWORD", "coffee-owner-demo-2026"))
    args = parser.parse_args()
    c = Client(args.base_url)
    basic = "Basic " + base64.b64encode(f"{args.owner_username}:{args.owner_password}".encode()).decode()
    run = uuid.uuid4().hex
    key_create = f"smoke-create-{run}"
    body = {"customerName": "Smoke Test", "items": [
        {"itemId": "cappuccino", "quantity": 2}, {"itemId": "croissant", "quantity": 1}]}

    # Health, menu, and read-only failure shapes.
    status, _, payload = c.request("GET", "/healthz")
    check(status == 200 and payload == {"status": "ok"}, f"health: {status} {payload}")
    status, _, menu = c.request("GET", "/api/v1/menu")
    check(status == 200 and menu["currency"] == "USD", f"menu: {status} {menu}")
    check([x["id"] for x in menu["items"]] == ["cappuccino", "croissant", "cookie"], "seeded menu item order")
    check(menu["comboOffers"][0]["bundlePriceMinor"] == 700, "seeded combo offer")
    stock_before = {x["id"]: x["availableStock"] for x in menu["items"]}

    expect_error(c.request("POST", "/api/v1/orders", body), 400, "IDEMPOTENCY_KEY_REQUIRED")
    expect_error(c.request("POST", "/api/v1/orders", body, headers={"Idempotency-Key": "short"}), 400, "INVALID_IDEMPOTENCY_KEY")
    expect_error(c.request("POST", "/api/v1/orders", raw=b"{broken", headers={
        "Content-Type": "application/json", "Idempotency-Key": key_create}), 400, "MALFORMED_REQUEST")
    expect_error(c.request("POST", "/api/v1/orders", {"customerName": "A", "items": [], "extra": 1}, headers={
        "Idempotency-Key": key_create}), 400, "MALFORMED_REQUEST")
    expect_error(c.request("POST", "/api/v1/orders", {"customerName": "A", "items": [
        {"itemId": "cappuccino", "quantity": True}]}, headers={"Idempotency-Key": key_create}), 400, "MALFORMED_REQUEST")
    payload = expect_error(c.request("POST", "/api/v1/orders", {"customerName": "A", "items": [
        {"itemId": "cappuccino", "quantity": 0}]}, headers={"Idempotency-Key": key_create}), 422, "VALIDATION_ERROR")
    check("items[0].quantity" in payload["details"]["fields"], "validation field pointer")
    expect_error(c.request("POST", "/api/v1/orders", {"customerName": "A", "items": [
        {"itemId": "cappuccino", "quantity": 1}, {"itemId": "cappuccino", "quantity": 1}]}, headers={
        "Idempotency-Key": key_create}), 422, "VALIDATION_ERROR")
    expect_error(c.request("POST", "/api/v1/orders", {"customerName": "A", "items": [
        {"itemId": "espresso", "quantity": 1}]}, headers={"Idempotency-Key": key_create}), 422, "UNSUPPORTED_ITEM")

    # Create, idempotent replay, conflict, and retrieval.
    status, _, order = c.request("POST", "/api/v1/orders", body, headers={"Idempotency-Key": key_create})
    check(status == 201, f"create expected 201: {status} {order}")
    order_id = order["id"]
    check(re.fullmatch(r"C-\d+", order["orderNumber"]) is not None, "orderNumber format")
    check(order["status"] == "PENDING_PAYMENT" and order["paidAt"] is None, "new order status")
    check((order["subtotalMinor"], order["discountMinor"], order["totalMinor"]) == (1250, 100, 1150), "price breakdown")
    check([(x["itemId"], x["unitPriceMinor"], x["quantity"], x["lineTotalMinor"]) for x in order["lines"]] ==
          [("cappuccino", 450, 2, 900), ("croissant", 350, 1, 350)], "line snapshots")
    check(set(order) == {"id", "orderNumber", "customerName", "status", "currency", "lines", "subtotalMinor",
                         "discountMinor", "totalMinor", "createdAt", "paidAt"}, "order response shape")
    replay = c.request("POST", "/api/v1/orders", {"customerName": "  Smoke Test  ", "items": list(reversed(body["items"]))},
                       headers={"Idempotency-Key": key_create})
    check(replay == (201, replay[1], order), f"same-key canonical replay changed response: {replay[2]}")
    expect_error(c.request("POST", "/api/v1/orders", {"customerName": "Smoke Test", "items": [
        {"itemId": "cookie", "quantity": 1}]}, headers={"Idempotency-Key": key_create}), 409, "IDEMPOTENCY_KEY_REUSED")
    check(c.request("GET", f"/api/v1/orders/{order_id.upper()}") == (200, c.request("GET", f"/api/v1/orders/{order_id}")[1], order),
          "GET order (case-insensitive id)")
    expect_error(c.request("GET", "/api/v1/orders/not-an-id"), 400, "INVALID_ORDER_ID")
    expect_error(c.request("GET", "/api/v1/orders/00000000-0000-0000-0000-000000000000"), 404, "ORDER_NOT_FOUND")
    expect_error(c.request("GET", f"/api/v1/orders/{order_id}/receipt"), 409, "ORDER_NOT_PAID")

    # Owner authentication and pending orders excluded from paid queue.
    status, headers, payload = c.request("GET", "/api/v1/owner/orders")
    check(status == 401 and payload.get("code") == "UNAUTHORIZED" and "Basic" in headers.get("WWW-Authenticate", ""),
          f"owner without auth: {status} {payload}")
    expect_error(c.request("GET", "/api/v1/owner/orders", headers={"Authorization": "Basic b3duZXI6d3Jvbmc="}), 401, "UNAUTHORIZED")
    expect_error(c.request("GET", "/api/v1/owner/orders?status=PENDING_PAYMENT", headers={"Authorization": basic}), 400, "INVALID_STATUS_FILTER")
    status, _, queue = c.request("GET", "/api/v1/owner/orders", headers={"Authorization": basic})
    check(status == 200 and isinstance(queue.get("orders"), list), "paid queue shape")
    check(order_id not in [x["id"] for x in queue["orders"]], "pending order must not be visible in paid queue")

    # Payment validation, decline, replay, and conflicting replay.
    pay_path = f"/api/v1/orders/{order_id}/payments/mock"
    key_decline, key_approve = f"smoke-decline-{run}", f"smoke-approve-{run}"
    expect_error(c.request("POST", pay_path, {"outcome": "APPROVE"}), 400, "IDEMPOTENCY_KEY_REQUIRED")
    expect_error(c.request("POST", pay_path, {"outcome": "approve"}, headers={"Idempotency-Key": key_decline}), 400, "INVALID_PAYMENT_OUTCOME")
    status, _, declined = c.request("POST", pay_path, {"outcome": "DECLINE"}, headers={"Idempotency-Key": key_decline})
    check(status == 200 and declined["outcome"] == "DECLINED" and declined["order"]["status"] == "PENDING_PAYMENT",
          f"decline: {status} {declined}")
    expect_error(c.request("POST", pay_path, {"outcome": "APPROVE"}, headers={"Idempotency-Key": key_decline}), 409, "IDEMPOTENCY_KEY_REUSED")
    status2, _, declined_replay = c.request("POST", pay_path, {"outcome": "DECLINE"}, headers={"Idempotency-Key": key_decline})
    check(status2 == 200 and declined_replay == declined, "decline replay must return identical snapshot")

    status, _, approved = c.request("POST", pay_path, {"outcome": "APPROVE"}, headers={"Idempotency-Key": key_approve})
    check(status == 200 and approved["outcome"] == "APPROVED" and approved["order"]["status"] == "PAID",
          f"approve: {status} {approved}")
    paid = approved["order"]
    check(paid["paidAt"] is not None and paid["totalMinor"] == 1150 and paid["id"] == order_id, "paid snapshot")
    status2, _, approved_replay = c.request("POST", pay_path, {"outcome": "APPROVE"}, headers={"Idempotency-Key": key_approve})
    check(status2 == 200 and approved_replay == approved, "approve replay must be byte-for-byte stable")
    status2, _, approved_new_key = c.request("POST", pay_path, {"outcome": "APPROVE"}, headers={"Idempotency-Key": f"smoke-approve2-{run}"})
    check(status2 == 200 and approved_new_key == approved, "new-key approval on PAID is a no-op with same snapshot")
    expect_error(c.request("POST", pay_path, {"outcome": "DECLINE"}, headers={"Idempotency-Key": f"smoke-decline2-{run}"}), 409, "ORDER_ALREADY_PAID")
    status, _, declined_after_paid = c.request("POST", pay_path, {"outcome": "DECLINE"}, headers={"Idempotency-Key": key_decline})
    check(status == 200 and declined_after_paid == declined, "historical declined idempotency record stays stable")

    # Receipt, paid queue, and inventory delta.
    status, _, receipt = c.request("GET", f"/api/v1/orders/{order_id}/receipt")
    check(status == 200 and receipt["orderNumber"] == order["orderNumber"] and receipt["paidAt"] == paid["paidAt"]
          and receipt["totalMinor"] == 1150 and receipt["lines"] == paid["lines"], f"receipt: {status} {receipt}")
    status, _, queue_after = c.request("GET", "/api/v1/owner/orders", headers={"Authorization": basic})
    check(status == 200 and any(x == paid for x in queue_after["orders"]), "paid queue contains the settled order snapshot")
    status, _, menu_after = c.request("GET", "/api/v1/menu")
    stock_after = {x["id"]: x["availableStock"] for x in menu_after["items"]}
    check(stock_after["cappuccino"] == stock_before["cappuccino"] - 2 and
          stock_after["croissant"] == stock_before["croissant"] - 1 and stock_after["cookie"] == stock_before["cookie"],
          "stock decremented exactly once for the approved quantity")
    status, _, order_after = c.request("GET", f"/api/v1/orders/{order_id}")
    check(status == 200 and order_after == paid, "GET paid order matches payment snapshot")

    # Framework-level protocol errors still use the envelope.
    expect_error(c.request("GET", "/api/v1/does-not-exist"), 404, "NOT_FOUND")
    status, _, payload = c.request("PATCH", "/api/v1/menu")
    check(status == 405 and isinstance(payload, dict) and payload.get("code") == "METHOD_NOT_ALLOWED", f"405: {status} {payload}")
    status, _, payload = c.request("POST", "/api/v1/orders", raw=b"plain", headers={"Content-Type": "text/plain", "Idempotency-Key": "smoke-media-" + run})
    check(status == 415 and isinstance(payload, dict) and payload.get("code") == "UNSUPPORTED_MEDIA_TYPE", f"415: {status} {payload}")

    print(f"PASS - {len(['health','menu','create/replay','payments','receipt','owner queue','protocol errors'])} groups; order {order['orderNumber']} ({order_id}) paid 1150 USD cents")
    return 0


if __name__ == "__main__":
    try:
        sys.exit(main())
    except AssertionError as exc:
        print(f"SMOKE TEST FAILED: {exc}", file=sys.stderr)
        sys.exit(1)
    except Exception as exc:  # noqa: BLE001 - CLI diagnostics
        print(f"SMOKE TEST ERROR: {type(exc).__name__}: {exc}", file=sys.stderr)
        sys.exit(2)
