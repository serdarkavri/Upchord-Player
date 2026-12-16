#!/usr/bin/env python3
"""Post a Turkish release announcement to a Telegram channel.

The release is read from the GitHub API, its English notes are translated
(DeepL when DEEPL_API_KEY is set, Google Translate otherwise), and the result
is sent through the Telegram Bot API. Only the standard library is used, so
the workflow needs no pip step.

Environment:
  GITHUB_REPOSITORY   owner/repo, supplied by Actions
  GH_TOKEN            optional, for private repositories and higher rate limits
  RELEASE_TAG         tag to announce; empty means the latest release
  TELEGRAM_BOT_TOKEN  bot token from @BotFather
  TELEGRAM_CHAT_ID    @channel name or numeric channel id
  DEEPL_API_KEY       optional; a free key ends in :fx
  TELEGRAM_APK_PATH   optional; APK sent as a .zip with the announcement (50 MB max)
  DRY_RUN             print the message instead of sending it
"""

from __future__ import annotations

import html
import http.client
import json
import os
import re
import sys
import tempfile
import time
import zipfile
import urllib.error
import urllib.parse
import urllib.request

GITHUB_API = "https://api.github.com"
TELEGRAM_API = "https://api.telegram.org"
GOOGLE_TRANSLATE = "https://translate.googleapis.com/translate_a/single"
MAX_MESSAGE = 3_900
MAX_UPLOAD = 49 * 1024 * 1024  # Bot API refuses uploads above 50 MB.
TRANSLATE_CHUNK = 3_500


def env(name: str, default: str = "") -> str:
    return os.environ.get(name, default).strip()


def log(message: str) -> None:
    print(message, file=sys.stderr)


def retry_wait(body: str, attempt: int) -> float:
    """Seconds to wait before another try: what the server asked for, else a backoff."""
    try:
        asked = json.loads(body).get("parameters", {}).get("retry_after")
    except (ValueError, AttributeError):
        asked = None
    if isinstance(asked, (int, float)) and asked > 0:
        return min(float(asked), 30.0)
    return min(2.0 * 2 ** (attempt - 1), 20.0)


def read_json(
    url: str,
    *,
    data: bytes | None = None,
    headers: dict[str, str] | None = None,
    timeout: int = 30,
    label: str | None = None,
    attempts: int = 1,
) -> dict:
    """GET or POST and decode the JSON reply.

    With attempts above one, a dropped connection, a timeout, HTTP 429 or a 5xx
    is tried again after a pause. A 4xx other than 429 is the server's answer
    about the request itself, so it is never retried.
    """
    name = label or "request"
    for attempt in range(1, attempts + 1):
        request = urllib.request.Request(url, data=data, headers=headers or {})
        last = attempt == attempts
        try:
            with urllib.request.urlopen(request, timeout=timeout) as response:
                return json.loads(response.read().decode("utf-8"))
        except urllib.error.HTTPError as error:
            body = error.read().decode("utf-8", "replace")[:500]
            if last or not (error.code == 429 or error.code >= 500):
                raise RuntimeError(f"{name} failed with HTTP {error.code}: {body}") from error
            wait = retry_wait(body, attempt)
            log(f"{name} got HTTP {error.code}; trying again in {wait:.0f}s ({attempt}/{attempts})")
        except (OSError, http.client.HTTPException) as error:
            # URLError, resets, timeouts and TLS errors are all OSErrors.
            reason = getattr(error, "reason", None) or error
            if last:
                raise RuntimeError(f"{name} failed: {reason}") from error
            wait = retry_wait("", attempt)
            log(f"{name} failed ({reason}); trying again in {wait:.0f}s ({attempt}/{attempts})")
        time.sleep(wait)
    raise RuntimeError(f"{name} failed")  # Unreachable: the last attempt raises above.


def github_release(repo: str, tag: str) -> dict:
    headers = {
        "Accept": "application/vnd.github+json",
        "User-Agent": "upchord-telegram",
    }
    token = env("GH_TOKEN") or env("GITHUB_TOKEN")
    if token:
        headers["Authorization"] = f"Bearer {token}"
    path = f"/repos/{repo}/releases/tags/{urllib.parse.quote(tag, safe='')}" if tag else f"/repos/{repo}/releases/latest"
    return read_json(GITHUB_API + path, headers=headers, label="GitHub release")


def clean_markdown(text: str) -> str:
    text = re.sub(r"<!--.*?-->", "", text, flags=re.S)
    text = re.sub(r"\[([^\]]+)\]\((https?://[^)]+)\)", r"\1 (\2)", text)
    text = re.sub(r"^\s*#{1,6}\s*", "", text, flags=re.M)
    text = re.sub(r"^\s*[-*]\s+", "• ", text, flags=re.M)
    text = text.replace("**", "").replace("__", "").replace("`", "")
    text = re.sub(r"\n{3,}", "\n\n", text)
    return text.strip()


def split_chunks(text: str, limit: int) -> list[str]:
    chunks: list[str] = []
    rest = text.strip()
    while len(rest) > limit:
        cut = rest.rfind("\n", 0, limit)
        if cut < limit // 2:
            cut = rest.rfind(". ", 0, limit) + 1
        if cut < limit // 2:
            cut = limit
        chunks.append(rest[:cut].strip())
        rest = rest[cut:].strip()
    if rest:
        chunks.append(rest)
    return chunks


def google_translate(text: str) -> str:
    translated: list[str] = []
    for chunk in split_chunks(text, TRANSLATE_CHUNK):
        body = urllib.parse.urlencode(
            {"client": "gtx", "sl": "en", "tl": "tr", "dt": "t", "q": chunk}
        ).encode()
        payload = read_json(
            GOOGLE_TRANSLATE,
            data=body,
            headers={"User-Agent": "upchord-telegram"},
            label="Google Translate",
        )
        translated.append(
            "".join(part[0] for part in payload[0] if part and part[0])
        )
    return "\n".join(translated)


def deepl_translate(text: str) -> str:
    key = env("DEEPL_API_KEY")
    endpoint = (
        "https://api-free.deepl.com/v2/translate"
        if key.endswith(":fx")
        else "https://api.deepl.com/v2/translate"
    )
    body = urllib.parse.urlencode(
        {
            "text": text,
            "source_lang": "EN",
            "target_lang": "TR",
            "preserve_formatting": "1",
        }
    ).encode()
    payload = read_json(
        endpoint,
        data=body,
        headers={
            "Authorization": f"DeepL-Auth-Key {key}",
            "User-Agent": "upchord-telegram",
        },
        label="DeepL",
    )
    return "".join(entry["text"] for entry in payload["translations"])


def apply_audio_terms(text: str) -> str:
    """Keep the handful of terms Google reads as ordinary English in context."""
    replacements = (
        (r"(?i)\balbüm kazanma modu\b", "albüm kazancı modu"),
        (r"(?i)\balbüm kazanım modu\b", "albüm kazancı modu"),
        (r"(?i)\balbüm kazanç modu\b", "albüm kazancı modu"),
        (r"(?i)\bkazanım modu\b", "kazanç modu"),
        (r"(?i)\bparça kazanma\b", "parça kazancı"),
        (r"(?i)\bgerçek zirve\b", "gerçek tepe"),
        (r"(?i)\btepe noktası sınırlama\b", "tepe sınırlama"),
        (r"(?i)\bvokal çatışma varlığı düşüşü\b", "vokal çakışmasında presence düşüşü"),
    )
    for pattern, replacement in replacements:
        text = re.sub(pattern, replacement, text)
    return text


def translate(text: str) -> tuple[str, bool]:
    if not text:
        return "", True
    try:
        if env("DEEPL_API_KEY"):
            return apply_audio_terms(deepl_translate(text)), True
        return apply_audio_terms(google_translate(text)), True
    except Exception as error:  # Translation is an enhancement, not a gate.
        log(f"Translation failed: {error}")
        return text, False


def message_for(release: dict) -> str:
    title = (release.get("name") or release.get("tag_name") or "UpChord").strip()
    body = clean_markdown(release.get("body") or "")
    body, translated = translate(body)
    if not body:
        body = "Sürüm notu bulunmuyor."

    lines = [f"{title} yayında.", ""]
    if not translated:
        lines += ["Otomatik çeviri alınamadı; sürüm notları İngilizce:", ""]
    lines.append(body)

    assets = release.get("assets") or []
    apk = next(
        (asset for asset in assets if str(asset.get("name", "")).endswith(".apk")),
        None,
    )
    if apk:
        lines += ["", "APK:", apk["browser_download_url"]]
    if release.get("html_url"):
        lines += ["", "Sürüm sayfası:", release["html_url"]]
    return "\n".join(lines).strip()


def telegram_send(token: str, chat_id: str, text: str) -> None:
    body = urllib.parse.urlencode(
        {
            "chat_id": chat_id,
            "text": text,
            "parse_mode": "HTML",
            "disable_web_page_preview": "false",
        }
    ).encode()
    payload = read_json(
        f"{TELEGRAM_API}/bot{token}/sendMessage",
        data=body,
        headers={"User-Agent": "upchord-telegram"},
        label="Telegram sendMessage",
        attempts=4,
    )
    if not payload.get("ok"):
        raise RuntimeError(f"Telegram refused the message: {payload}")


def send_message(message: str) -> None:
    token = env("TELEGRAM_BOT_TOKEN")
    chat_id = env("TELEGRAM_CHAT_ID")
    if not token or not chat_id:
        raise RuntimeError(
            "TELEGRAM_BOT_TOKEN and TELEGRAM_CHAT_ID must both be set"
        )

    chunks = split_chunks(message, MAX_MESSAGE)
    total = len(chunks)
    for index, chunk in enumerate(chunks, start=1):
        if total > 1:
            chunk = f"({index}/{total})\n{chunk}"
        telegram_send(token, chat_id, html.escape(chunk, quote=False))
        if index < total:
            time.sleep(1)


def telegram_send_document(token: str, chat_id: str, path: str, caption: str) -> None:
    boundary = "----upchord" + os.urandom(8).hex()
    parts: list[bytes] = []
    for name, value in (("chat_id", chat_id), ("caption", caption)):
        parts.append(
            (
                f"--{boundary}\r\nContent-Disposition: form-data; "
                f'name="{name}"\r\n\r\n{value}\r\n'
            ).encode()
        )
    with open(path, "rb") as handle:
        content = handle.read()
    parts.append(
        (
            f"--{boundary}\r\nContent-Disposition: form-data; "
            f'name="document"; filename="{os.path.basename(path)}"\r\n'
            "Content-Type: application/zip\r\n\r\n"
        ).encode()
        + content
        + b"\r\n"
    )
    parts.append(f"--{boundary}--\r\n".encode())
    payload = read_json(
        f"{TELEGRAM_API}/bot{token}/sendDocument",
        data=b"".join(parts),
        headers={
            "Content-Type": f"multipart/form-data; boundary={boundary}",
            "User-Agent": "upchord-telegram",
        },
        timeout=300,
        label="Telegram sendDocument",
        attempts=3,
    )
    if not payload.get("ok"):
        raise RuntimeError(f"Telegram refused the document: {payload}")


def send_apk(caption: str) -> None:
    path = env("TELEGRAM_APK_PATH")
    if not path:
        return
    if not os.path.isfile(path):
        log(f"APK not found, skipping the attachment: {path}")
        return
    with tempfile.TemporaryDirectory() as folder:
        archive = os.path.join(
            folder, os.path.splitext(os.path.basename(path))[0] + ".zip"
        )
        with zipfile.ZipFile(archive, "w", zipfile.ZIP_DEFLATED, compresslevel=9) as bundle:
            bundle.write(path, os.path.basename(path))
        size = os.path.getsize(archive)
        if size > MAX_UPLOAD:
            log(f"ZIP is {size} bytes, over the Bot API upload limit; link only")
            return
        telegram_send_document(
            env("TELEGRAM_BOT_TOKEN"), env("TELEGRAM_CHAT_ID"), archive, caption
        )
        log(f"Attached {os.path.basename(archive)} ({size} bytes)")


def main() -> int:
    repo = env("GITHUB_REPOSITORY") or env("REPO")
    if not repo:
        raise RuntimeError("GITHUB_REPOSITORY is not set")
    tag = env("RELEASE_TAG")
    release = github_release(repo, tag)
    message = message_for(release)
    if env("DRY_RUN").lower() in {"1", "true", "yes"}:
        print(message)
        return 0
    send_message(message)
    send_apk(f"{release.get('name') or release.get('tag_name') or 'UpChord'} - arm64 APK (zip)")
    log(f"Announced {release.get('tag_name') or tag} on Telegram")
    return 0


if __name__ == "__main__":
    try:
        sys.exit(main())
    except Exception as error:
        log(f"error: {error}")
        sys.exit(1)
