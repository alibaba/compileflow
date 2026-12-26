#!/usr/bin/env python3
"""Build and smoke-test both public Compose topologies with disposable resources."""

from __future__ import annotations

import argparse
import html.parser
import json
import os
from pathlib import Path
import re
import secrets
import signal
import subprocess
import sys
import tempfile
import time
import urllib.error
import urllib.request

WORKBENCH = Path(__file__).resolve().parents[1]
ROOT = WORKBENCH.parent
STACKS = (
    ("all-in-one", "docker-compose.all-in-one.yml", "workbench",
     ("workbench",), ("/actuator/health", "/actuator/health/readiness")),
    ("split", "docker-compose.yml", "local-gateway",
     ("workbench-server", "web", "local-gateway"), ("/health",)),
)
CONFIG_KEY = re.compile(r"""("(?:\\.|[^"\\])*"|'(?:[^']|'')*'|[A-Za-z_][\w-]*)\s*:""")
FILE_REFERENCES = {"env_file", "include", "extends", "secrets", "configs"}


class DeliveryError(RuntimeError):
    pass


def check_template(path: Path) -> None:
    # --env-file replaces interpolation input; it does not override env_file,
    # include/extends, or file-backed secrets/configs. Reject these before Compose
    # can resolve them. This check is scoped to the two repository-owned templates.
    source = "\n".join(line for line in path.read_text().splitlines()
                       if not line.lstrip().startswith("#"))
    for match in CONFIG_KEY.finditer(source):
        key = match[1]
        if key.startswith('"'):
            try:
                key = json.loads(key)
            except json.JSONDecodeError as error:
                raise DeliveryError(f"Review the quoted Compose key in {path.name}") from error
        elif key.startswith("'"):
            key = key[1:-1].replace("''", "'")
        if key in FILE_REFERENCES:
            raise DeliveryError(f"{path.name}: {key} requires an explicit isolated fixture")


def isolate_ports(model: dict, project: str, frontend: str) -> dict:
    # Compose resolves relative build paths before the model is moved to a
    # temporary directory. Only project-owned volumes/networks are eligible.
    if model.get("name") != project:
        raise DeliveryError("Compose did not retain the explicit test project name")
    for kind in ("volumes", "networks"):
        for resource in model.get(kind, {}).values():
            if resource.get("external") or not resource.get("name", "").startswith(project + "_"):
                raise DeliveryError(f"Compose {kind} must belong to the test project")
    for name, service in model["services"].items():
        if service.get("container_name") or service.get("network_mode"):
            raise DeliveryError(f"{name}: a fixed container name/network mode cannot be isolated")
        for volume in service.get("volumes", []):
            if volume.get("type") != "volume" or volume.get("source") not in model.get("volumes", {}):
                raise DeliveryError(f"{name}: smoke tests require project-owned named volumes")
        build = service.get("build")
        if build:
            context = Path(build["context"]).resolve()
            dockerfile = (context / build.get("dockerfile", "Dockerfile")).resolve()
            expected_context = WORKBENCH if name in {"web", "local-gateway"} else ROOT
            expected_file = {
                "workbench": "Dockerfile.all-in-one",
                "workbench-server": "Dockerfile.workbench-server",
                "web": "Dockerfile.web",
                "local-gateway": "Dockerfile.local-gateway",
            }.get(name)
            if context != expected_context or dockerfile != WORKBENCH / "docker" / str(expected_file):
                raise DeliveryError(f"{name}: unexpected build context or Dockerfile")
            if service.get("image"):
                service["image"] = f"{project}-{name}:smoke"
        service.pop("ports", None)
    model["services"][frontend]["ports"] = [{
        "target": 8080, "published": "0", "host_ip": "127.0.0.1", "protocol": "tcp",
    }]
    return model


def run(command: list[str], env: dict[str, str], cwd: Path, log: Path,
        hidden: tuple[str, ...], timeout: int = 60, capture: bool = False,
        *, stage: str = "Command") -> str:
    process = subprocess.Popen(command, cwd=cwd, env=env, stdout=subprocess.PIPE,
                               stderr=subprocess.PIPE, text=True, start_new_session=True)
    stdout = stderr = ""
    interrupted = False
    try:
        stdout, stderr = process.communicate(timeout=timeout)
    except BaseException:
        interrupted = True
        try:
            os.killpg(process.pid, signal.SIGTERM)
        except ProcessLookupError:
            # The process group can exit between communicate() and killpg().
            pass
        try:
            stdout, stderr = process.communicate(timeout=10)
        except subprocess.TimeoutExpired:
            os.killpg(process.pid, signal.SIGKILL)
            stdout, stderr = process.communicate()
        raise
    finally:
        # Interpolated Compose configuration is captured in memory only. Build and
        # service logs may contain generated test credentials, so redact them too.
        output = stderr if capture else stdout + stderr
        for value in hidden:
            output = output.replace(value, "[REDACTED]")
        try:
            with log.open("a") as target:
                target.write(f"\n[containers] {stage}\n")
                target.write(output)
        except OSError as error:
            if not interrupted:
                raise
            # A log write failure must not replace the original timeout or signal.
            print(f"[containers] Could not retain {log.name} (errno {error.errno})", file=sys.stderr)
    if process.returncode:
        raise DeliveryError(f"{stage} failed (exit {process.returncode}). See {log.name}")
    return stdout


def fetch(url: str) -> bytes:
    opener = urllib.request.build_opener(urllib.request.ProxyHandler({}))
    with opener.open(url, timeout=5) as response:
        return response.read(2 * 1024 * 1024)


class Scripts(html.parser.HTMLParser):
    def __init__(self) -> None:
        super().__init__()
        self.paths: list[str] = []

    def handle_starttag(self, tag: str, attrs: list[tuple[str, str | None]]) -> None:
        if tag == "script":
            self.paths.extend(value for key, value in attrs if key == "src" and value)


def smoke(base_url: str, health_paths: tuple[str, ...], timeout: int) -> list[str]:
    deadline = time.monotonic() + timeout
    while True:
        try:
            if all(json.loads(fetch(base_url + path)).get("status") == "UP" for path in health_paths):
                break
        except (OSError, ValueError):
            pass
        if time.monotonic() >= deadline:
            raise DeliveryError(f"Application health did not become UP within {timeout}s")
        time.sleep(2)
    page = fetch(base_url + "/").decode()
    parser = Scripts()
    parser.feed(page)
    paths = [path for path in parser.paths if path.startswith("/") and not path.startswith("//")]
    if not paths:
        raise DeliveryError("The root page has no bundled JavaScript entry")
    for path in paths:
        body = fetch(base_url + path)
        if not body or body.lstrip().lower().startswith(b"<!doctype html"):
            raise DeliveryError("A bundled JavaScript entry is missing or serves the SPA fallback")
    return paths


def verify_process_api(base_url: str) -> dict:
    # Use the public UI origin without host credentials. In split mode this
    # exercises nginx's API-key injection and a real database-backed repository.
    path = "/api/processes?page=1&pageSize=1"
    opener = urllib.request.build_opener(urllib.request.ProxyHandler({}))
    try:
        with opener.open(base_url + path, timeout=5) as response:
            if response.status != 200:
                raise DeliveryError(f"Process list returned HTTP {response.status}, expected 200")
            if response.headers.get_content_type() != "application/json":
                raise DeliveryError("Process list did not return application/json")
            payload = json.loads(response.read(2 * 1024 * 1024))
    except urllib.error.HTTPError as error:
        raise DeliveryError(f"Process list returned HTTP {error.code}, expected 200") from error
    except ValueError as error:
        raise DeliveryError("Process list did not return valid JSON") from error

    if (not isinstance(payload, dict) or not isinstance(payload.get("data"), list)
            or type(payload.get("page")) is not int or payload["page"] != 1
            or type(payload.get("pageSize")) is not int or payload["pageSize"] != 1
            or type(payload.get("total")) is not int
            or not 0 <= payload["total"] <= 9223372036854775807
            or len(payload["data"]) > 1 or payload["total"] < len(payload["data"])):
        raise DeliveryError("Process list did not match the paginated response contract")
    required_strings = ("code", "name", "createdAt", "updatedAt", "revision", "createdBy")
    for row in payload["data"]:
        if (not isinstance(row, dict)
                or not all(isinstance(row.get(key), str) for key in required_strings)
                or row.get("type") not in ("TBBPM", "BPMN")
                or re.fullmatch(r"[0-9a-fA-F]{8}(?:-[0-9a-fA-F]{4}){3}-[0-9a-fA-F]{12}",
                                row["revision"]) is None
                or not isinstance(row.get("tags"), list)
                or not all(isinstance(tag, str) for tag in row["tags"])
                or ("description" in row and not isinstance(row["description"], str))):
            raise DeliveryError("Process list contained an invalid process summary")
    return {
        "path": path, "status": 200, "page": 1, "pageSize": 1,
        "total": payload["total"], "rowCount": len(payload["data"]),
    }


def verify_stack(stack: tuple, directory: Path, output: Path, env: dict[str, str],
                 hidden: tuple[str, ...], startup_timeout: int) -> dict:
    label, filename, frontend, applications, health_paths = stack
    project = "cf-delivery-" + label + "-" + secrets.token_hex(6)
    log = output / (label + ".log")
    template = WORKBENCH / filename
    check_template(template)
    common = ["docker", "compose", "--ansi", "never", "--project-name", project,
              "--project-directory", str(WORKBENCH), "--env-file", str(directory / "compose.env")]
    rendered = directory / (label + ".json")

    def invoke(action: str, *args: str, source: Path = rendered, **kwargs) -> str:
        # Only the fixed subcommand is safe to publish. TimeoutExpired includes
        # the entire command, including paths and arguments, in its message.
        stage = f"docker compose {action}"
        command = common + ["-f", str(source), action, *args]
        try:
            return run(command, env, directory, log, hidden, stage=stage, **kwargs)
        except subprocess.TimeoutExpired as error:
            raise DeliveryError(f"{stage} timed out after {error.timeout}s. See {log.name}") from None

    model = json.loads(invoke("config", "--no-interpolate", "--no-env-resolution",
                              "--format", "json", source=template, capture=True))
    model = isolate_ports(model, project, frontend)
    if set(model["services"]) != set(applications) | {"postgres"}:
        raise DeliveryError(f"{filename}: update the smoke check for the changed service topology")
    rendered.write_text(json.dumps(model))
    rendered.chmod(0o600)
    result = {"compose": filename, "project": project, "status": "failed"}
    try:
        print(f"[containers] Build and start {label}", flush=True)
        invoke("up", "--build", "--detach", "--wait", "--wait-timeout", str(startup_timeout), timeout=1200)
        address = invoke("port", frontend, "8080", capture=True).strip()
        if re.fullmatch(r"127\.0\.0\.1:\d+", address) is None:
            raise DeliveryError(f"{label}: frontend port must bind to an ephemeral loopback address")
        result["javascript"] = smoke("http://" + address, health_paths, startup_timeout)
        result["health"] = list(health_paths)
        result["processApi"] = verify_process_api("http://" + address)
        result["users"] = {}
        for service in applications:
            uid = invoke("exec", "-T", service, "id", "-u", capture=True).strip()
            if not uid.isdecimal() or int(uid) == 0:
                raise DeliveryError(f"{service} did not run as a non-root user")
            result["users"][service] = int(uid)
        server = "workbench" if label == "all-in-one" else "workbench-server"
        modules = invoke("exec", "-T", server, "java", "--list-modules", capture=True)
        if not any(line.split("@", 1)[0] == "jdk.compiler" for line in modules.splitlines()):
            raise DeliveryError(f"{server} is missing the runtime Java compiler")
        result["jdkCompiler"] = True
        result["images"] = invoke("images", "--format", "json", capture=True).strip()
        result["status"] = "passed"
        return result
    finally:
        try:
            invoke("logs", "--no-color", "--tail", "150")
        except (DeliveryError, OSError) as error:
            print(f"[containers] Could not collect {label} logs: {error}", file=sys.stderr)
        finally:
            try:
                invoke("down", "--volumes", "--remove-orphans", "--timeout", "80", timeout=150)
            except (DeliveryError, OSError) as error:
                if result["status"] == "passed":
                    raise
                # Preserve the original failure while making cleanup failures visible.
                print(f"[containers] Could not remove {project}: {error}", file=sys.stderr)
            else:
                print(f"[containers] Removed disposable project {project}", flush=True)


def isolated_environment(source: dict[str, str]) -> dict[str, str]:
    # Preserve the selected Docker endpoint/configuration, but prevent ambient
    # application/Compose settings from redirecting the disposable test stack.
    env = {key: value for key, value in source.items()
           if not key.startswith(("COMPOSE_", "COMPILEFLOW_", "VITE_COMPILEFLOW_",
                                  "SPRING_", "POSTGRES_"))}
    env.update({"COMPOSE_DISABLE_ENV_FILE": "true", "COMPOSE_PARALLEL_LIMIT": "1",
                "BUILDKIT_PROGRESS": "plain"})
    return env


def write_fixture(directory: Path, password: str, api_key: str) -> None:
    if directory.resolve().is_relative_to(ROOT):
        raise DeliveryError("Temporary credentials must be outside the Docker build context")
    env_file = directory / "compose.env"
    with open(env_file, "x", opener=lambda path, flags: os.open(path, flags, 0o600)) as target:
        target.write(
            "COMPILEFLOW_WORKBENCH_DATABASE_NAME=compileflow_container_test\n"
            "COMPILEFLOW_WORKBENCH_DATABASE_USERNAME=compileflow\n"
            f"COMPILEFLOW_WORKBENCH_DATABASE_PASSWORD={password}\n"
            f"COMPILEFLOW_WORKBENCH_SERVER_CONFIG_AUTHENTICATION_API_KEY={api_key}\n"
            "COMPILEFLOW_WORKBENCH_SERVER_CONFIG_AUTHENTICATION_SERVICE_PRINCIPAL=container-delivery\n"
            "COMPILEFLOW_WORKBENCH_SERVER_CONFIG_PREVIEW_EXECUTION_ENABLED=false\n"
            "VITE_COMPILEFLOW_DEBUG=false\n"
            "VITE_COMPILEFLOW_USE_BUILT_IN_EXAMPLES=false\n")


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--output", type=Path, default=WORKBENCH / "test-results/container-delivery")
    parser.add_argument("--startup-timeout", type=int, default=180)
    args = parser.parse_args()
    if args.startup_timeout < 1:
        parser.error("--startup-timeout must be positive")
    args.output.mkdir(parents=True, exist_ok=True)
    report: dict = {"status": "failed", "stacks": []}
    password, api_key = secrets.token_hex(24), secrets.token_hex(24)
    hidden = (password, api_key)
    env = isolated_environment(dict(os.environ))
    try:
        with tempfile.TemporaryDirectory(prefix="cf-container-delivery-") as temporary:
            directory = Path(temporary).resolve()
            write_fixture(directory, password, api_key)
            report["engine"] = json.loads(run(
                ["docker", "version", "--format", "{{json .}}"], env, directory,
                args.output / "engine.log", hidden, capture=True, stage="docker version"))
            for stack in STACKS:
                report["stacks"].append(verify_stack(
                    stack, directory, args.output, env, hidden, args.startup_timeout))
        report["status"] = "passed"
        print("[containers] Both Compose topologies passed", flush=True)
        return 0
    except (DeliveryError, OSError, ValueError, subprocess.TimeoutExpired) as error:
        message = str(error)
        for value in hidden:
            message = message.replace(value, "[REDACTED]")
        report["error"] = message
        print("[containers] " + message, file=sys.stderr)
        return 1
    except BaseException as error:
        message = str(error) or type(error).__name__
        for value in hidden:
            message = message.replace(value, "[REDACTED]")
        report["error"] = message
        raise
    finally:
        (args.output / "result.json").write_text(json.dumps(report, indent=2) + "\n")


if __name__ == "__main__":
    def terminate(_signal: int, _frame: object) -> None:
        raise SystemExit("Container verification interrupted")
    signal.signal(signal.SIGTERM, terminate)
    sys.exit(main())
