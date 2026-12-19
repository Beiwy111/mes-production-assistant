"""Start the prepared local training overlay and verify the same reads as the UI."""
import argparse
import csv
import json
from pathlib import Path
import re
import secrets
import subprocess
import time

import requests

ROOT = Path(__file__).resolve().parents[2]
DEPLOY = ROOT / "backend/deploy/training"
PROJECT = "mes-training-20261130"


def deploy(stage, release):
    config = json.loads((stage / "stack-private.json").read_text("utf-8-sig"))
    env = stage / "stack.env"
    if (ROOT in stage.parents or stage == ROOT or config["project"] != PROJECT or
            config["database"] != "mes_training" or
            "TRAINING_GRAPH_ENABLED=true" not in env.read_text("utf-8-sig").splitlines()):
        raise SystemExit("Use the prepared external training stage with graph enabled.")
    private = stage / "defense-private.env"
    previous = private.read_text("utf-8-sig") if private.exists() else ""
    saved = dict(line.split("=", 1) for line in previous.splitlines() if "=" in line)
    tag = release or saved.get("TRAINING_CORE_RELEASE", "")
    if not re.fullmatch(r"[A-Za-z0-9_][A-Za-z0-9_.-]{0,127}", tag) or tag in {"latest", "20261130"}:
        raise SystemExit("Specify --release with a new, built core image tag.")
    subprocess.run(["docker", "image", "inspect", "mes-training-core:" + tag],
                   stdout=subprocess.DEVNULL, check=True)
    # Never create empty substitutes for missing business data.
    subprocess.run(["docker", "volume", "inspect", *[PROJECT + "_" + name for name in
                    ("training-graph-data", "shared-images", "uploads")]],
                   stdout=subprocess.DEVNULL, check=True)
    if not previous:
        saved = {k: secrets.token_hex(32) for k in ("OPS_MONITOR_TOKEN", "MES_FILES_TOKEN", "INVENTORY_TOKEN")}
        saved.update(TRAINING_GRAPH_MONITOR_LOG="/logs/graph/graph-sync.jsonl", MES_DOMAIN="localhost")
    saved.update(MES_RELEASE=tag, TRAINING_CORE_RELEASE=tag)
    content = "".join(f"{key}={value}\n" for key, value in saved.items())
    if content != previous:
        pending = private.with_suffix(".pending")
        with pending.open("x", encoding="utf-8") as stream:
            stream.write(content)
        pending.replace(private)

    cli = ["docker", "compose", "-p", PROJECT, "--env-file", str(env), "--env-file", str(private)]
    for file in ("compose", "graph-sync", "operations-monitor", "defense"):
        cli += ["-f", str(DEPLOY / (file + ".yaml"))]
    cli += ["--profile", "graph", "--profile", "apps", "--profile", "assistant"]

    def compose(*args):
        subprocess.run([*cli, *args], check=True)

    compose("config", "--quiet")
    # Start existing dependencies only. Do not recreate database, nginx or assistant containers.
    running = subprocess.check_output([*cli, "ps", "--services", "--status", "running"], text=True).splitlines()
    dependencies = ("mysql-primary", "mysql-replica", "rabbitmq", "redis", "memcached",
                    "integration-service", "notification-service")
    if any(name not in running for name in dependencies):
        compose("start", "--wait", "--wait-timeout", "180", *dependencies)
    up = ("up", "-d", "--no-deps", "--pull", "never", "--wait", "--wait-timeout", "210")
    compose(*up, "neo4j", "inventory-query", "file-service")
    compose(*up, "mes-a")
    compose(*up, "graph-sync")
    compose(*up, "mes-b")
    compose(*up, "operations-monitor")
    if "nginx" not in running:
        # Compose start follows nginx's assistant dependencies. Only start the existing proxy.
        proxy = subprocess.check_output([*cli, "ps", "-aq", "nginx"], text=True).strip()
        if not proxy:
            raise SystemExit("Missing prepared training proxy")
        subprocess.run(["docker", "start", proxy], check=True)


def check_workers():
    names = ("inventory-query", "file-service", "graph-sync", "operations-monitor")
    output = subprocess.check_output([
        "docker", "inspect", "--format",
        "{{.State.Status}}{{if .State.Health}} {{.State.Health.Status}}{{end}}",
        *(f"{PROJECT}-{name}-1" for name in names)], text=True)
    for name, state in zip(names, output.splitlines()):
        expected = "running healthy" if name in names[:2] else "running"
        if state.strip() != expected:
            raise SystemExit(f"{name} not ready: {state}")
        print(f"{name}  {state}")


def check(session, base):
    def read(path):
        reply = session.get(base + "/training/" + path, timeout=15, allow_redirects=False)
        reply.raise_for_status()
        packet = reply.json()
        if packet["code"] != 200:
            raise ValueError(f"{path}: {packet['code']}")
        return packet["data"]

    orders = read("graph/samples")
    if not orders:
        raise ValueError("No authorized graph samples")
    for sample in orders:
        graph = read("graph/" + str(int(sample["orderId"])))
        if graph["syncMode"] != "AUTOMATIC" or not graph["sqlMatched"]:
            raise ValueError("Graph sync pending")
    history = read("operations/history?hours=1")
    latest = history["latest"]
    if ({row["node"] for row in latest} != {"mes-a", "mes-b"} or not history["points"] or
            any(not row["available"] or row["graph"] != "HEALTHY" or
                history["asOf"] - row["at"] > max(30000, history["intervalSeconds"] * 3500)
                for row in latest)):
        raise ValueError("Waiting for current samples from both nodes")
    alerts = read("operations/alerts?status=ALL&limit=50")
    if not isinstance(alerts, list):
        raise ValueError("Unexpected alerts response")
    print(f"{base}  verified graphs={len(orders)} samples={len(history['points'])} alerts in page={len(alerts)}")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--stage", type=Path)
    parser.add_argument("--release")
    parser.add_argument("--check", action="store_true", help="Only verify the existing deployment")
    parser.add_argument("--accounts", type=Path, default=ROOT / "tools/performance/jmeter/accounts.local.csv")
    args = parser.parse_args()
    if not args.check and not args.stage:
        parser.error("Provide --stage or --check")
    with args.accounts.open(encoding="utf-8-sig") as f:
        admin = next((r for r in csv.DictReader(f) if r["username"] == "admin"), None)
    if not admin:
        raise SystemExit("Missing training admin in private accounts CSV")
    if not args.check:
        deploy(args.stage.resolve(), args.release)
    check_workers()
    with requests.Session() as session:
        session.trust_env = False
        api = "http://127.0.0.1:28090/api"
        login = session.post(api + "/auth/login", timeout=15, allow_redirects=False,
                             json={"username": "admin", "password": admin["password"]})
        if login.status_code != 200 or login.json().get("code") != 200:
            raise SystemExit("Training administrator login failed")
        session.headers["Authorization"] = "Bearer " + login.json()["data"]["token"]
        deadline = time.monotonic() + 120
        for base in ("http://127.0.0.1:28088", "http://127.0.0.1:28089", api):
            while True:
                try:
                    check(session, base)
                    break
                except (requests.RequestException, ValueError) as exc:
                    if time.monotonic() >= deadline:
                        raise SystemExit(f"{base} not ready: {exc}") from None
                    time.sleep(3)
    print("MES training ready at http://127.0.0.1:28090")


if __name__ == "__main__":
    main()
