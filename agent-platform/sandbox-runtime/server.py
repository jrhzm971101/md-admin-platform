from __future__ import annotations

import logging
import os
import re
import signal
import subprocess
import tempfile
import time
import uuid
from contextvars import ContextVar
from datetime import datetime
from pathlib import Path
from typing import Any

from fastapi import FastAPI, File, HTTPException, Request, UploadFile
from fastapi.responses import FileResponse, JSONResponse
from pydantic import BaseModel, Field

_REQUEST_ID = ContextVar("request_id", default="-")
_TRACE_ID = ContextVar("trace_id", default="-")
_SANDBOX_ID = ContextVar("sandbox_id", default="-")
_REQUEST_ID_PATTERN = re.compile(r"^[A-Za-z0-9][A-Za-z0-9._:+\-]{7,127}$")


class _RequestContextFilter(logging.Filter):
    def filter(self, record: logging.LogRecord) -> bool:
        record.request_id = _REQUEST_ID.get()
        record.trace_id = _TRACE_ID.get()
        record.sandbox_id = _SANDBOX_ID.get()
        return True


logging.basicConfig(
    level=os.getenv("SANDBOX_LOG_LEVEL", "INFO").upper(),
    format=(
        "%(asctime)s %(levelname)s %(name)s "
        "request_id=%(request_id)s trace_id=%(trace_id)s "
        "sandbox_id=%(sandbox_id)s %(message)s"
    ),
)
for _handler in logging.getLogger().handlers:
    _handler.addFilter(_RequestContextFilter())
logger = logging.getLogger("sandbox-runtime")


def _timestamp_tag() -> str:
    now = datetime.now().astimezone()
    return f"{now:%Y%m%dt%H%M%S}{now.microsecond // 1000:03d}{now:%z}"


def _new_structured_id(kind: str, scope: str, method: str) -> str:
    return (
        f"{kind}-{_timestamp_tag()}-sandbox-{scope}-"
        f"{method.lower()}-{uuid.uuid4().hex}"
    )


def _positive_float(raw: str | None, fallback: float) -> float:
    try:
        value = float(raw) if raw is not None else fallback
        return value if value > 0 else fallback
    except (TypeError, ValueError):
        return fallback


def _positive_int(raw: str | None, fallback: int) -> int:
    try:
        value = int(raw) if raw is not None else fallback
        return value if value > 0 else fallback
    except (TypeError, ValueError):
        return fallback


TIMEOUT_EXIT_CODE = 124
BASE_DIR = Path(os.getenv("SANDBOX_BASE_DIR", "/workspace")).resolve()
DEFAULT_TIMEOUT_SECONDS = _positive_float(
    os.getenv("SANDBOX_DEFAULT_TIMEOUT_SECONDS"), 300.0
)
MAX_TIMEOUT_SECONDS = _positive_float(
    os.getenv("SANDBOX_MAX_TIMEOUT_SECONDS"), 900.0
)
CLEANUP_TIMEOUT_SECONDS = max(
    0.1,
    _positive_float(os.getenv("SANDBOX_CLEANUP_TIMEOUT_SECONDS"), 5.0),
)
MAX_OUTPUT_BYTES = _positive_int(
    os.getenv("SANDBOX_MAX_OUTPUT_BYTES"), 10 * 1024 * 1024
)
MAX_UPLOAD_BYTES = _positive_int(
    os.getenv("SANDBOX_MAX_UPLOAD_BYTES"), 200 * 1024 * 1024
)
MAX_REQUEST_BYTES = _positive_int(
    os.getenv("SANDBOX_MAX_REQUEST_BYTES"), MAX_UPLOAD_BYTES + 2 * 1024 * 1024
)

_PASSTHROUGH_ENV = {
    "PATH",
    "LANG",
    "LANGUAGE",
    "LC_ALL",
    "TERM",
    "TZ",
    "JAVA_HOME",
    "MAVEN_HOME",
    "PYTHONPATH",
    "SSL_CERT_FILE",
    "SSL_CERT_DIR",
}


def _relative_parts(raw_path: str) -> list[str]:
    if any(ord(char) < 32 or ord(char) == 127 for char in raw_path):
        raise HTTPException(status_code=400, detail="Path contains control characters")

    # AgentScope sends workspace-relative POSIX paths. Treat a leading slash as
    # workspace-relative as well so absolute-looking paths cannot escape BASE_DIR.
    parts = [
        part
        for part in raw_path.replace("\\", "/").split("/")
        if part not in ("", ".")
    ]
    if any(part == ".." for part in parts):
        raise HTTPException(status_code=403, detail="Path escapes the sandbox workspace")
    if any(len(part.encode("utf-8")) > 255 for part in parts):
        raise HTTPException(status_code=400, detail="Path component is too long")
    return parts


def _safe_path(raw_path: str) -> Path:
    candidate = BASE_DIR.joinpath(*_relative_parts(raw_path))
    resolved = candidate.resolve(strict=False)
    if resolved != BASE_DIR and BASE_DIR not in resolved.parents:
        raise HTTPException(status_code=403, detail="Path escapes the sandbox workspace")
    return resolved


def _reject_symlink_components(path: Path) -> None:
    if path == BASE_DIR:
        return
    current = BASE_DIR
    for part in path.relative_to(BASE_DIR).parts:
        current = current / part
        try:
            if current.is_symlink():
                raise HTTPException(
                    status_code=403,
                    detail=f"Symlink paths are not allowed for writes: {current}",
                )
        except OSError as exc:
            raise HTTPException(status_code=500, detail=f"Cannot inspect path: {exc}") from exc


def _child_environment() -> dict[str, str]:
    env = {key: value for key, value in os.environ.items() if key in _PASSTHROUGH_ENV}

    extra = os.getenv("SANDBOX_PASSTHROUGH_ENV", "")
    for key in (item.strip() for item in extra.split(",")):
        if key and key in os.environ:
            env[key] = os.environ[key]

    env.setdefault("PATH", "/usr/local/bin:/usr/bin:/bin")
    env["HOME"] = "/tmp"
    env["TMPDIR"] = "/tmp"
    env["MAVEN_CONFIG"] = "/tmp/.m2"
    env["NPM_CONFIG_CACHE"] = "/tmp/.npm"
    return env


def _read_limited(stream: Any, limit: int) -> tuple[str, bool]:
    stream.seek(0)
    data = stream.read(limit + 1)
    truncated = len(data) > limit
    if truncated:
        data = data[:limit]
    return data.decode("utf-8", errors="replace"), truncated


def _run_command(command: str, timeout_seconds: float) -> dict[str, Any]:
    started = time.monotonic()
    timed_out = False

    with tempfile.TemporaryFile(mode="w+b") as stdout_file, tempfile.TemporaryFile(
        mode="w+b"
    ) as stderr_file:
        try:
            process = subprocess.Popen(
                ["/bin/sh", "-c", command],
                cwd=str(BASE_DIR),
                env=_child_environment(),
                stdin=subprocess.DEVNULL,
                stdout=stdout_file,
                stderr=stderr_file,
                start_new_session=True,
            )
        except OSError as exc:
            logger.exception("Failed to start sandbox command")
            return {
                "stdout": "",
                "stderr": f"Failed to start command: {exc}",
                "exit_code": 127,
                "timed_out": False,
                "truncated": False,
                "duration_ms": int((time.monotonic() - started) * 1000),
            }

        try:
            process.wait(timeout=timeout_seconds)
        except subprocess.TimeoutExpired:
            timed_out = True
            logger.warning("Sandbox command timed out after %.3fs", timeout_seconds)
            try:
                os.killpg(process.pid, signal.SIGKILL)
            except ProcessLookupError:
                pass
            try:
                process.wait(timeout=CLEANUP_TIMEOUT_SECONDS)
            except subprocess.TimeoutExpired:
                logger.error("Timed-out command could not be reaped")

        stdout, stdout_truncated = _read_limited(stdout_file, MAX_OUTPUT_BYTES)
        stderr, stderr_truncated = _read_limited(stderr_file, MAX_OUTPUT_BYTES)
        truncated = stdout_truncated or stderr_truncated

        if stdout_truncated:
            stdout += f"\n[stdout truncated at {MAX_OUTPUT_BYTES} bytes]"
        if stderr_truncated:
            stderr += f"\n[stderr truncated at {MAX_OUTPUT_BYTES} bytes]"
        if timed_out:
            stderr = (
                (stderr.rstrip() + "\n") if stderr else ""
            ) + f"Command timed out after {timeout_seconds:g} seconds"

        return {
            "stdout": stdout,
            "stderr": stderr,
            "exit_code": TIMEOUT_EXIT_CODE if timed_out else process.returncode,
            "timed_out": timed_out,
            "truncated": truncated,
            "duration_ms": int((time.monotonic() - started) * 1000),
        }


class ExecuteRequest(BaseModel):
    command: str = Field(min_length=1)
    timeout_seconds: float | None = Field(default=None, gt=0)


app = FastAPI(title="AgentScope Sandbox Runtime", version="1.0.0")


@app.middleware("http")
async def bind_request_context(request: Request, call_next):
    raw_request_id = request.headers.get("x-request-id", "")
    request_id = (
        raw_request_id.lower()
        if _REQUEST_ID_PATTERN.fullmatch(raw_request_id)
        else _new_structured_id("req", "runtime", request.method)
    )
    raw_trace_id = request.headers.get("x-trace-id", "")
    trace_id = (
        raw_trace_id.lower()
        if _REQUEST_ID_PATTERN.fullmatch(raw_trace_id)
        else _new_structured_id("trc", "runtime", request.method)
    )
    request_token = _REQUEST_ID.set(request_id)
    trace_token = _TRACE_ID.set(trace_id)
    sandbox_token = _SANDBOX_ID.set(request.headers.get("x-sandbox-id", "-"))
    try:
        response = await call_next(request)
        response.headers["X-Request-ID"] = request_id
        response.headers["X-Trace-ID"] = trace_id
        return response
    finally:
        _SANDBOX_ID.reset(sandbox_token)
        _TRACE_ID.reset(trace_token)
        _REQUEST_ID.reset(request_token)


@app.middleware("http")
async def reject_oversized_requests(request: Request, call_next):
    content_length = request.headers.get("content-length")
    if content_length:
        try:
            if int(content_length) > MAX_REQUEST_BYTES:
                return JSONResponse(
                    status_code=413,
                    content={"detail": f"Request exceeds {MAX_REQUEST_BYTES} bytes"},
                )
        except ValueError:
            return JSONResponse(status_code=400, content={"detail": "Invalid Content-Length"})
    return await call_next(request)


@app.on_event("startup")
def ensure_workspace() -> None:
    BASE_DIR.mkdir(parents=True, exist_ok=True)
    logger.info(
        "Sandbox runtime ready: base_dir=%s default_timeout=%ss max_timeout=%ss",
        BASE_DIR,
        DEFAULT_TIMEOUT_SECONDS,
        MAX_TIMEOUT_SECONDS,
    )


@app.get("/")
@app.get("/health")
@app.get("/healthz")
def health() -> dict[str, str]:
    return {"status": "ok"}


@app.get("/capabilities")
def capabilities() -> dict[str, Any]:
    return {
        "execute": {
            "timeout_seconds": True,
            "max_timeout_seconds": int(MAX_TIMEOUT_SECONDS),
            "cleanup_timeout_seconds": int(CLEANUP_TIMEOUT_SECONDS),
        }
    }


@app.post("/execute")
async def execute(request: ExecuteRequest) -> dict[str, Any]:
    requested = (
        request.timeout_seconds
        if request.timeout_seconds is not None
        else DEFAULT_TIMEOUT_SECONDS
    )
    timeout_seconds = min(float(requested), MAX_TIMEOUT_SECONDS)

    import asyncio

    result = await asyncio.to_thread(_run_command, request.command, timeout_seconds)
    result["request_id"] = _REQUEST_ID.get()
    return result


@app.post("/upload")
async def upload(file: UploadFile = File(...)) -> dict[str, Any]:
    filename = file.filename or ""
    target = _safe_path(filename)
    if target == BASE_DIR:
        raise HTTPException(status_code=400, detail="Upload path must name a file")

    _reject_symlink_components(target)
    target.parent.mkdir(parents=True, exist_ok=True)

    temp_path = target.parent / f".{target.name}.upload-{uuid.uuid4().hex}"
    total = 0
    try:
        with temp_path.open("xb") as output:
            while chunk := await file.read(1024 * 1024):
                total += len(chunk)
                if total > MAX_UPLOAD_BYTES:
                    raise HTTPException(
                        status_code=413,
                        detail=f"Upload exceeds {MAX_UPLOAD_BYTES} bytes",
                    )
                output.write(chunk)
        os.replace(temp_path, target)
    except HTTPException:
        temp_path.unlink(missing_ok=True)
        raise
    except OSError as exc:
        temp_path.unlink(missing_ok=True)
        raise HTTPException(status_code=500, detail=f"Upload failed: {exc}") from exc
    finally:
        await file.close()

    return {
        "message": f"Uploaded {filename}",
        "bytes": total,
        "request_id": _REQUEST_ID.get(),
    }


@app.get("/download/{file_path:path}")
def download(file_path: str) -> FileResponse:
    target = _safe_path(file_path)
    if not target.exists():
        raise HTTPException(status_code=404, detail="File not found")
    if not target.is_file():
        raise HTTPException(status_code=400, detail="Path is not a file")
    return FileResponse(
        path=target,
        media_type="application/octet-stream",
        filename=target.name,
    )


@app.get("/list/{file_path:path}")
def list_directory(file_path: str) -> list[dict[str, Any]]:
    target = _safe_path(file_path)
    if not target.exists():
        raise HTTPException(status_code=404, detail="Directory not found")
    if not target.is_dir():
        raise HTTPException(status_code=400, detail="Path is not a directory")

    entries: list[dict[str, Any]] = []
    try:
        with os.scandir(target) as iterator:
            for entry in iterator:
                stat = entry.stat(follow_symlinks=False)
                entries.append(
                    {
                        "name": entry.name,
                        "size": stat.st_size,
                        "type": "directory" if entry.is_dir(follow_symlinks=False) else "file",
                        "mod_time": stat.st_mtime,
                    }
                )
    except OSError as exc:
        raise HTTPException(status_code=500, detail=f"List failed: {exc}") from exc

    entries.sort(key=lambda item: (item["type"] != "directory", item["name"]))
    return entries


@app.get("/exists/{file_path:path}")
def exists(file_path: str) -> dict[str, bool]:
    target = _safe_path(file_path)
    return {"exists": target.exists()}
