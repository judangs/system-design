"""Issue fixture credentials for tests that exercise the API after queue admission."""

import base64
import hmac
import json
import os
import time


def base64url(value):
    return base64.urlsafe_b64encode(value).rstrip(b"=")


def admission_headers(performance_id, user_id):
    secret = os.environ.get("TICKET_QUEUE_SIGNING_SECRET")
    if not secret:
        raise RuntimeError("Set TICKET_QUEUE_SIGNING_SECRET to the servers' signing secret for fixture admissions")
    payload = base64url(json.dumps({
        "performanceId": performance_id,
        "userId": user_id,
        "expiresAt": time.time_ns() // 1_000_000 + 120_000,
    }, separators=(",", ":"), ensure_ascii=False).encode("utf-8"))
    signature = base64url(hmac.digest(secret.encode("utf-8"), payload, "sha256"))
    return {"X-Admission-Token": (payload + b"." + signature).decode("ascii")}
