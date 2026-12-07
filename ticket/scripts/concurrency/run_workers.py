"""Run the chapter 5 HTTP tests against two JVMs serving the same jar and database."""

import argparse
from contextlib import ExitStack
import os
from pathlib import Path
from secrets import token_urlsafe
import socket
import subprocess
import sys
import tempfile
import time
from urllib.error import URLError
from urllib.request import ProxyHandler, build_opener


ROOT = Path(__file__).resolve().parents[2]
LOCAL_HTTP = build_opener(ProxyHandler({}))


def stop_worker(process):
    if process.poll() is None:
        process.terminate()
        try:
            process.wait(timeout=10)
        except subprocess.TimeoutExpired:
            process.kill()
            process.wait()


def wait_until_ready(process, url, log):
    deadline = time.monotonic() + 90
    while time.monotonic() < deadline and process.poll() is None:
        try:
            with LOCAL_HTTP.open(url + "/api/performances", timeout=2) as response:
                if response.status == 200 and process.poll() is None:
                    return
        except (URLError, TimeoutError):
            time.sleep(0.25)
    raise RuntimeError(f"worker at {url} did not start (exit={process.poll()})\n"
                       + log.read_text(errors="replace")[-5000:])


def run_workers(jar, ports, phase):
    java_home = os.environ.get("JAVA_HOME")
    java = str(Path(java_home) / "bin" / "java") if java_home else "java"
    env = dict(os.environ)
    env["TICKET_QUEUE_SIGNING_SECRET"] = env.get("TICKET_QUEUE_SIGNING_SECRET") or token_urlsafe(32)
    urls = []
    with ExitStack() as stack:
        # Fail before launching if a port cannot be bound or already has a server.
        for port in ports:
            with socket.socket() as probe:
                probe.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
                probe.bind(("127.0.0.1", port))
        directory = Path(stack.enter_context(tempfile.TemporaryDirectory(prefix="ticket-workers-")))
        for port in ports:
            url = f"http://127.0.0.1:{port}"
            log = directory / f"worker-{port}.log"
            stream = stack.enter_context(log.open("w"))
            process = subprocess.Popen(
                [java, "-jar", str(jar), "--server.address=127.0.0.1", f"--server.port={port}",
                 "--management.server.port=-1"],
                cwd=ROOT, env=env, stdout=stream, stderr=subprocess.STDOUT,
            )
            stack.callback(stop_worker, process)
            wait_until_ready(process, url, log)
            urls.append(url)

        env["TICKET_CONCURRENCY_URLS"] = ",".join(urls)
        command = [sys.executable, str(Path(__file__).with_name("booking_concurrency.py"))]
        if phase:
            command.append(phase)
        return subprocess.run(command, cwd=ROOT, env=env, check=False).returncode


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("jar", type=Path)
    parser.add_argument("--ports", type=int, nargs=2, default=(18080, 18081))
    phase = parser.add_mutually_exclusive_group()
    phase.add_argument("--holds-only", action="store_const", const="--holds-only", dest="phase")
    phase.add_argument("--confirm-only", action="store_const", const="--confirm-only", dest="phase")
    args = parser.parse_args()
    if not args.jar.is_file():
        parser.error(f"jar does not exist: {args.jar}")
    if len(set(args.ports)) != 2 or any(not 0 < port < 65536 for port in args.ports):
        parser.error("provide two distinct TCP ports between 1 and 65535")
    try:
        return run_workers(args.jar.resolve(), args.ports, args.phase)
    except (OSError, RuntimeError) as error:
        print(f"INFRASTRUCTURE BLOCKED: {error}", file=sys.stderr)
        return 2


if __name__ == "__main__":
    sys.exit(main())
