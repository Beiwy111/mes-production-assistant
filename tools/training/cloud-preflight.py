"""Read-only release checks. Never echo compose output, env values or private keys."""
import argparse
import datetime as dt
import json
import os
from pathlib import Path
import re
import ssl
import subprocess
import sys

from cryptography import x509

ROOT = Path(__file__).resolve().parents[2]
DEPLOY = ROOT / "backend/deploy/training"
SECRETS = ("MYSQL_PRIMARY_ROOT_PASSWORD", "MYSQL_REPLICA_ROOT_PASSWORD", "MYSQL_APP_PASSWORD",
           "MYSQL_READ_PASSWORD", "NOTIFICATION_DB_PASSWORD", "MES_SERVICE_SECRET",
           "MES_JWT_SECRET", "RABBITMQ_PASSWORD", "INVENTORY_TOKEN", "MES_FILES_TOKEN")


def require(ok, message):
    if not ok:
        raise ValueError(message)


def run(args, error):
    result = subprocess.run(args, capture_output=True, timeout=45)
    require(result.returncode == 0, error)
    return result.stdout


def check(stage, require_images=False):
    stage = stage.resolve(strict=True)
    require(ROOT != stage and ROOT not in stage.parents, "Keep cloud files outside Git")
    env = stage / "cloud.env"
    config = {}
    for line in env.read_text(encoding="utf-8-sig").splitlines():
        if not line.strip() or line.lstrip().startswith("#"):
            continue
        name, sep, value = line.partition("=")
        require(sep and re.fullmatch("[A-Z][A-Z0-9_]*", name) and name not in config,
                "Use unique unquoted KEY=value lines")
        config[name] = value
    require(not any(k in os.environ and os.environ[k] != v for k, v in config.items()),
            "Shell overrides cloud.env, use a clean deployment shell")
    project = config.get("TRAINING_PROJECT", "")
    require(re.fullmatch(r"mes-cloud-[a-z0-9-]+", project), "Use a dedicated mes-cloud- project")
    domain = config.get("MES_DOMAIN", "")
    require(re.fullmatch(r"(?:[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?\.)+[a-z]{2,63}", domain),
            "Invalid MES_DOMAIN")
    release = config.get("MES_RELEASE", "")
    require(re.fullmatch("[a-z0-9][a-z0-9._-]{5,63}", release) and release != "20261130",
            "Set a separate release tag")
    for name in SECRETS:
        require(re.fullmatch("[a-fA-F0-9]{64}", config.get(name, "")), "Generate 32 random bytes in hex for " + name)
    require(len({config[k] for k in SECRETS}) == len(SECRETS), "Do not reuse credentials")
    require(config.get("TRAINING_ACCEPTANCE_ENABLED", "false") == "false", "Disable test endpoints")
    require(config.get("TRAINING_CONFIG_DIR") == stage.as_posix() and
            config.get("TRAINING_DATA_DIR") == (stage / "data").as_posix(), "Check absolute cloud paths")
    for name in ("frontend/index.html", "nginx-active.conf", "tls/fullchain.pem", "tls/privkey.pem"):
        require((stage / name).is_file() and (stage / name).stat().st_size, "Missing " + name)
    require((stage / "data/init").is_dir(), "Missing dedicated data/init directory")
    if os.name != "nt":
        for private in (env, stage / "tls/privkey.pem"):
            require(private.stat().st_mode & 0o077 == 0, "Restrict cloud.env and private key to owner")
    cert = stage / "tls/fullchain.pem"
    ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER).load_cert_chain(cert, stage / "tls/privkey.pem", password="")
    leaf = x509.load_pem_x509_certificate(cert.read_bytes())
    names = leaf.extensions.get_extension_for_class(x509.SubjectAlternativeName).value
    require(domain in names.get_values_for_type(x509.DNSName), "Certificate must include exact domain in SAN")
    now = dt.datetime.now(dt.timezone.utc)
    require(leaf.not_valid_before_utc <= now and leaf.not_valid_after_utc > now + dt.timedelta(days=7),
            "Certificate invalid or expires within seven days")
    command = ["docker", "compose", "--env-file", str(env), "-p", project, "-f", str(DEPLOY / "compose.yaml"),
               "-f", str(DEPLOY / "cloud.yaml"), "--profile", "*", "config", "--format", "json"]
    model = json.loads(run(command, "Compose validation failed, check inputs and !override support"))
    services = model["services"]
    ports = [(name, str(p["published"]), p["target"]) for name, s in services.items() for p in s.get("ports", [])]
    require(ports == [("edge", "443", 443)], "Only edge HTTPS may be published")
    require(all(v["name"].startswith(project + "_") for v in model["volumes"].values()), "Foreign volume detected")
    for node in ("mes-a", "mes-b"):
        values = services[node]["environment"]
        require(values["MES_PUBLIC_ORIGIN"] == "https://" + domain and
                values["TRAINING_ACCEPTANCE_ENABLED"] == "false" and
                values["MES_FILES_TOKEN"] == services["file-service"]["environment"]["MES_FILES_TOKEN"] and
                values["INVENTORY_TOKEN"] == services["inventory-query"]["environment"]["INVENTORY_TOKEN"],
                "Invalid MES service configuration")
        require(all(m["target"] == "/var/log/mes" for m in services[node]["volumes"]), "Unexpected local file volume")
    require(services["inventory-query"]["environment"]["INVENTORY_DB_USER"] == "mes_training_read",
            "Inventory service requires the read account")
    if require_images:
        for service in ("mes-a", "notification-service", "integration-service"):
            image = services[service]["image"]
            require(image.endswith(":" + release), "Release tag mismatch for " + service)
            run(["docker", "image", "inspect", image], "Release image missing for " + service)
    for name, source in (("edge", DEPLOY / "nginx/edge.conf.template"), ("nginx", stage / "nginx-active.conf")):
        args = ["docker", "run", "--rm", "--pull=never", "--network=none"]
        if name == "edge":
            args += ["-e", "MES_DOMAIN=" + domain, "-e", "NGINX_ENVSUBST_FILTER=^MES_DOMAIN$",
                     "-v", str(stage / "tls") + ":/etc/nginx/tls:ro",
                     "-v", str(source) + ":/etc/nginx/templates/default.conf.template:ro"]
        else:
            args += ["-v", str(source) + ":/etc/nginx/nginx.conf:ro"]
        run(args + [services[name]["image"], "nginx", "-t"], "NGINX check failed for " + name)
    return {"project": project, "release": release, "services": len(services), "publicPorts": [443],
            "configChecked": True, "deployed": False}


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("--stage", type=Path, required=True)
    parser.add_argument("--require-images", action="store_true")
    args = parser.parse_args()
    try:
        print(json.dumps(check(args.stage, args.require_images)))
    except ValueError as exc:
        print("Preflight failed:", exc, file=sys.stderr)
        sys.exit(1)
    except Exception as exc:
        print("Preflight failed, check paths, certificate and Docker:", type(exc).__name__, file=sys.stderr)
        sys.exit(1)
