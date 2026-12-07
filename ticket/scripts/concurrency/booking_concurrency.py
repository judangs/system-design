"""Fan out real HTTP requests to ticket servers sharing a PostgreSQL database."""

import argparse
import asyncio
from collections import Counter
from contextlib import contextmanager, suppress
from dataclasses import dataclass
import http.client
from io import BytesIO
import json
import math
import os
from pathlib import Path
import ssl
import subprocess
import sys
from urllib.parse import urlsplit
from uuid import UUID, uuid4


ROOT = Path(__file__).resolve().parents[2]
from admission import admission_headers

TLS = ssl.create_default_context()
CALLBACK_TOKEN = os.environ.get("TICKET_MOCK_PAYMENT_CALLBACK_TOKEN", "local-mock-payment-token")


@dataclass(frozen=True)
class Endpoint:
    origin: str
    host: str
    port: int
    authority: str
    base_path: str
    tls: bool


@dataclass(frozen=True)
class Sample:
    endpoint: str
    user: str
    status: int = None
    elapsed_ms: float = None
    body: bytes = b""
    error: str = ""


def endpoints_from_environment(minimum):
    raw = os.environ.get("TICKET_CONCURRENCY_URLS", "")
    endpoints = []
    for value in (item.strip().rstrip("/") for item in raw.split(",")):
        if not value:
            continue
        url = urlsplit(value)
        if (
            url.scheme not in ("http", "https") or not url.hostname
            or url.username is not None or url.password is not None or url.query or url.fragment
        ):
            raise ValueError("TICKET_CONCURRENCY_URLS must contain plain HTTP or HTTPS base URLs")
        tls = url.scheme == "https"
        endpoints.append(Endpoint(value, url.hostname, url.port or (443 if tls else 80), url.netloc, url.path, tls))
    if len({(endpoint.host, endpoint.port) for endpoint in endpoints}) < minimum:
        raise ValueError(f"Set TICKET_CONCURRENCY_URLS to at least {minimum} distinct server addresses")
    return endpoints


def sql(statement):
    dsn = os.environ.get("TICKET_CONCURRENCY_PSQL_DSN")
    command = ["psql", "-d", dsn] if dsn else [
        "docker", "compose", "exec", "-T", "postgres", "psql", "-U", "ticket", "-d", "ticket",
    ]
    try:
        result = subprocess.run(
            command + ["-X", "-qAt", "-v", "ON_ERROR_STOP=1"],
            input=statement, text=True, capture_output=True, cwd=ROOT, timeout=30,
        )
    except subprocess.TimeoutExpired as error:
        raise RuntimeError("PostgreSQL command timed out") from error
    if result.returncode:
        raise RuntimeError(f"PostgreSQL command failed: {result.stderr.strip()}")
    return result.stdout.strip()


@contextmanager
def fixture(seat_count=1):
    # Only generated identifiers enter SQL. Remove only this run's performance and seats.
    performance = f"concurrency-{uuid4().hex}"
    sql(f"""
        BEGIN;
        INSERT INTO performances (id, title, starts_at)
        VALUES ('{performance}', 'Concurrency fixture', now() + interval '1 day');
        INSERT INTO seats (performance_id, id, row_label, seat_number)
        SELECT '{performance}', 'A' || number::text, 'A', number
        FROM generate_series(1, {seat_count}) AS seat_numbers(number);
        COMMIT;
    """)
    try:
        yield performance
    finally:
        sql(f"""
            BEGIN;
            DELETE FROM booking_idempotency_keys WHERE performance_id = '{performance}';
            DELETE FROM payment_attempts WHERE performance_id = '{performance}';
            DELETE FROM bookings WHERE performance_id = '{performance}';
            DELETE FROM seats WHERE performance_id = '{performance}';
            DELETE FROM performances WHERE id = '{performance}';
            COMMIT;
        """)


class ResponseBuffer:
    def __init__(self, data):
        self.data = data

    def makefile(self, *_args):
        return BytesIO(self.data)


async def connect(endpoint, timeout):
    return await asyncio.wait_for(
        asyncio.open_connection(endpoint.host, endpoint.port, ssl=TLS if endpoint.tls else None),
        timeout,
    )


async def post(endpoint, user, path, socket, timeout, headers, body):
    if isinstance(socket, BaseException):
        return Sample(endpoint.origin, user, error=f"connect: {type(socket).__name__}: {socket}")
    reader, writer = socket
    extra_headers = dict(headers)
    if user:
        extra_headers["X-User-Id"] = user
    request = (
        f"POST {endpoint.base_path}{path} HTTP/1.1\r\n"
        f"Host: {endpoint.authority}\r\n"
        + "".join(f"{key}: {value}\r\n" for key, value in extra_headers.items())
        + f"Content-Length: {len(body)}\r\n"
        "Accept: application/json, application/problem+json\r\n"
        "Connection: close\r\n\r\n"
    ).encode("ascii") + body
    loop = asyncio.get_running_loop()
    started = loop.time()
    try:
        writer.write(request)
        data = await asyncio.wait_for(reader.read(), timeout)
        elapsed_ms = (loop.time() - started) * 1000
        with http.client.HTTPResponse(ResponseBuffer(data)) as response:
            response.begin()
            return Sample(endpoint.origin, user, response.status, elapsed_ms, response.read())
    except (OSError, asyncio.TimeoutError, http.client.HTTPException) as error:
        return Sample(endpoint.origin, user, error=f"request: {type(error).__name__}: {error}")
    finally:
        writer.close()
        with suppress(OSError, asyncio.TimeoutError):
            await asyncio.wait_for(writer.wait_closed(), 1)


async def burst(endpoints, path, users, timeout, *, headers=None, body=b"", admission_performance=None):
    targets = [endpoints[index % len(endpoints)] for index in range(len(users))]
    sockets = await asyncio.gather(*(connect(target, timeout) for target in targets), return_exceptions=True)
    # No HTTP bytes are sent until every connect attempt finishes. Each task writes once.
    return await asyncio.gather(*(
        post(target, user, path, socket, timeout,
             {**(headers or {}), **(admission_headers(admission_performance, user) if admission_performance else {})}, body)
        for target, user, socket in zip(targets, users, sockets)
    ))


def status_counts(samples):
    counts = Counter(str(sample.status) if sample.status is not None else "transport_error" for sample in samples)
    return dict(sorted(counts.items()))


def report(phase, samples):
    latencies = sorted(sample.elapsed_ms for sample in samples if sample.elapsed_ms is not None)

    def percentile(percent):
        return round(latencies[math.ceil(percent * len(latencies)) - 1], 2) if latencies else None

    print(json.dumps({
        "phase": phase,
        "requests": len(samples),
        "status_counts": status_counts(samples),
        "per_instance": {endpoint: status_counts([s for s in samples if s.endpoint == endpoint])
                         for endpoint in sorted({s.endpoint for s in samples})},
        "transport_errors": dict(Counter(s.error for s in samples if s.error)),
        "p50_ms": percentile(0.50),
        "p95_ms": percentile(0.95),
    }, sort_keys=True), flush=True)


def require_statuses(samples, expected):
    actual = status_counts(samples)
    if actual.get("transport_error"):
        raise RuntimeError(f"{actual['transport_error']} HTTP requests failed at the transport layer")
    if actual != expected:
        raise AssertionError(f"Expected HTTP responses {expected}, got {actual}")


async def warmup(endpoints, performance, timeout):
    async def warm_one(endpoint, seat_number):
        path = f"/api/performances/{performance}/seats/A{seat_number}/holds"
        return (await burst([endpoint], path, ["warmup-user"], timeout, admission_performance=performance))[0]

    return await asyncio.gather(*(warm_one(endpoint, number) for number, endpoint in enumerate(endpoints, 1)))


def run_holds(endpoints, hold_attempts=500, timeout=20):
    with fixture(seat_count=len(endpoints)) as warmup_performance:
        warmups = asyncio.run(warmup(endpoints, warmup_performance, timeout))
        report("warmup", warmups)
        if status_counts(warmups) != {"201": len(endpoints)}:
            raise RuntimeError("Warmup POST failed on a fresh hold fixture; check servers and shared database")

    with fixture() as performance:
        path = f"/api/performances/{performance}/seats/A1/holds"
        holds = asyncio.run(burst(endpoints, path, [f"user-{i}" for i in range(hold_attempts)], timeout,
                                  admission_performance=performance))
        report("hold", holds)
        expected = {"201": 1}
        if hold_attempts > 1:
            expected["409"] = hold_attempts - 1
        require_statuses(holds, expected)
        winner = next(sample for sample in holds if sample.status == 201)
        UUID(json.loads(winner.body)["id"])


def run_confirms(endpoints, confirm_attempts=20, timeout=20):
    with fixture() as performance:
        path = f"/api/performances/{performance}/seats/A1/holds"
        user = "confirm-test-user"
        setup_hold = asyncio.run(burst(endpoints[:1], path, [user], timeout, admission_performance=performance))[0]
        if setup_hold.status != 201:
            report("confirm_setup", [setup_hold])
            raise RuntimeError("Could not create the hold for the independent confirmation fixture")
        try:
            hold_id = str(UUID(json.loads(setup_hold.body)["id"]))
        except (KeyError, TypeError, ValueError) as error:
            raise RuntimeError("Confirmation setup returned an invalid hold ID") from error

        confirms = asyncio.run(burst(
            endpoints, f"{path}/{hold_id}/confirm", [user] * confirm_attempts, timeout,
            headers={"Idempotency-Key": str(uuid4())},
        ))
        report("confirm", confirms)
        require_statuses(confirms, {"202": confirm_attempts})
        pending = [json.loads(sample.body) for sample in confirms]
        booking_id = str(UUID(pending[0]["id"]))
        if any(booking != pending[0] for booking in pending[1:]) or pending[0]["status"] != "PENDING":
            raise AssertionError("Confirmation requests did not return the same pending booking")
        pending_count = sql(f"""
            SELECT count(*) FROM payment_attempts
            WHERE performance_id = '{performance}' AND seat_id = 'A1';
        """)
        if pending_count != "1":
            raise AssertionError(f"Expected one persisted payment attempt, got {pending_count}")

        callbacks = asyncio.run(burst(
            endpoints, f"/api/mock-payments/{booking_id}/callback", [""] * confirm_attempts, timeout,
            headers={"X-Mock-Payment-Token": CALLBACK_TOKEN, "Content-Type": "application/json"},
            body=b'{"outcome":"SUCCESS"}',
        ))
        report("callback", callbacks)
        require_statuses(callbacks, {"200": confirm_attempts})
        persisted = sql(f"""
            SELECT count(*)::text || ':' || coalesce(min(id::text), '')
            FROM bookings WHERE performance_id = '{performance}' AND seat_id = 'A1';
        """)
        count, persisted_id = persisted.split(":", 1)
        print(json.dumps({"phase": "database", "persisted_bookings": int(count)}), flush=True)
        bookings = [json.loads(sample.body) for sample in callbacks]
        booking_ids = {str(UUID(booking["id"])) for booking in bookings}
        if count != "1" or booking_ids != {persisted_id} or persisted_id != booking_id:
            raise AssertionError(f"Expected 1 matching persisted booking, got {count} rows and {len(booking_ids)} response IDs")
        if any(booking != bookings[0] for booking in bookings[1:]) or bookings[0]["status"] != "CONFIRMED":
            raise AssertionError("Callback responses disagree about the confirmed booking")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    phases = parser.add_mutually_exclusive_group()
    phases.add_argument("--holds-only", action="store_true", help="Measure and assert only the hold burst")
    phases.add_argument("--confirm-only", action="store_true", help="Measure and assert only the confirmation burst")
    parser.add_argument("--hold-attempts", type=int, default=500)
    parser.add_argument("--timeout", type=float, default=20, help="Connect and response timeout in seconds")
    args = parser.parse_args()
    if args.hold_attempts < 1 or not math.isfinite(args.timeout) or args.timeout <= 0:
        parser.error("hold attempts and timeout must be positive")
    try:
        endpoints = endpoints_from_environment(2)
    except ValueError as error:
        parser.error(str(error))

    cases = []
    if not args.confirm_only:
        cases.append(("hold", lambda: run_holds(endpoints, args.hold_attempts, args.timeout)))
    if not args.holds_only:
        cases.append(("confirm", lambda: run_confirms(endpoints, timeout=args.timeout)))
    result = 0
    for phase, case in cases:
        try:
            case()
        except (AssertionError, KeyError, TypeError, ValueError) as error:
            print(f"FAIL ({phase}): {error}", file=sys.stderr)
            result = max(result, 1)
        except (OSError, RuntimeError) as error:
            print(f"BLOCKED ({phase}): {error}", file=sys.stderr)
            result = 2
    return result


if __name__ == "__main__":
    sys.exit(main())
