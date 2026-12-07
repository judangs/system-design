"""Exercise the booking API against a running server with seeded data."""

import json
import os
import sys
import time
from urllib.error import HTTPError, URLError
from urllib.request import Request, urlopen
from uuid import uuid4


BASE_URL = os.environ.get("TICKET_BASE_URL", "http://127.0.0.1:8080").rstrip("/")
CALLBACK_TOKEN = os.environ.get("TICKET_MOCK_PAYMENT_CALLBACK_TOKEN", "local-mock-payment-token")


def request(path, expected, user=None, key=None, outcome=None, *, method=None, admission=None):
    method = method or ("GET" if user is None and outcome is None else "POST")
    headers = {"X-User-Id": user} if user is not None else {}
    if admission is not None:
        headers["X-Admission-Token"] = admission
    if key is not None:
        headers["Idempotency-Key"] = key
    data = None
    if outcome is not None:
        headers.update({"Content-Type": "application/json", "X-Mock-Payment-Token": CALLBACK_TOKEN})
        data = json.dumps({"outcome": outcome}).encode()
    try:
        response = urlopen(Request(BASE_URL + path, data=data, headers=headers, method=method), timeout=5)
    except HTTPError as error:
        response = error
    except URLError as error:
        raise AssertionError(f"{method} {path}: server unreachable ({error.reason})") from error
    with response:
        assert response.status == expected, f"{method} {path}: expected {expected}, got {response.status}"
        return json.load(response)


def await_admission(path, user):
    deadline = time.monotonic() + 60
    while time.monotonic() < deadline:
        entry = request(path + "/me", 200, user, method="GET")
        if entry["admissionToken"]:
            return entry["admissionToken"]
        time.sleep(entry["retryAfterSeconds"])
    raise AssertionError(f"No queue admission for {user} within one minute")


def main():
    performances = request("/api/performances", 200)
    assert len(performances) == 1, f"expected 1 performance, got {len(performances)}"
    performance = performances[0]["id"]
    user = f"contract-smoke-{uuid4()}"
    competitor = f"contract-competitor-{uuid4()}"
    queue = f"/concerts/{performance}/queue"
    request(queue, 200, user)
    request(queue, 200, competitor)
    admission = await_admission(queue, user)
    competitor_admission = await_admission(queue, competitor)
    seats_path = f"/api/performances/{performance}/seats"
    seats = request(seats_path, 200, user, method="GET", admission=admission)["seats"]
    assert len(seats) == 100, f"expected 100 seats, got {len(seats)}"
    seat = next((seat for seat in seats if seat["status"] == "AVAILABLE"), None)
    assert seat is not None, "no AVAILABLE seat for the booking smoke test"
    holds_path = f"{seats_path}/{seat['id']}/holds"
    hold = request(holds_path, 201, user, admission=admission)
    request(holds_path, 409, competitor, admission=competitor_admission)
    confirm_path = f"{holds_path}/{hold['id']}/confirm"
    key = str(uuid4())
    request(confirm_path, 403, competitor, key=key)
    pending = request(confirm_path, 202, user, key=key)
    assert pending["status"] == "PENDING"
    callback = f"/api/mock-payments/{pending['id']}/callback"
    booking = request(callback, 200, outcome="SUCCESS")
    assert booking["seatId"] == seat["id"]
    assert booking["status"] == "CONFIRMED" and booking["id"] == pending["id"]
    assert request(callback, 200, outcome="SUCCESS") == booking
    assert request(confirm_path, 202, user, key=key) == pending
    assert request(confirm_path, 200, user, key=str(uuid4())) == booking
    seat_map = request(seats_path, 200, user, method="GET", admission=admission)
    states = {seat["id"]: seat["status"] for seat in seat_map["seats"]}
    assert states[seat["id"]] == "SOLD"
    request(holds_path, 409, competitor, admission=competitor_admission)
    print("GREEN: booking contract smoke passed")


if __name__ == "__main__":
    try:
        main()
    except AssertionError as error:
        print(f"RED: {error}", file=sys.stderr)
        sys.exit(1)
