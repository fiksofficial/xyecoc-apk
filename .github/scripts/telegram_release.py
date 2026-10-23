"""Announce a published GitHub release only after an APK has finished uploading."""

import json
import os
import sys
import time
from urllib.error import HTTPError, URLError
from urllib.parse import quote
from urllib.request import Request, urlopen


class NotificationError(RuntimeError):
    pass


class RateLimited(NotificationError):
    def __init__(self, seconds):
        self.seconds = max(1, int(seconds))
        super().__init__("Telegram rate limit")


def request_json(url, headers, service, payload=None):
    data = None if payload is None else json.dumps(payload, ensure_ascii=False).encode("utf-8")
    request = Request(url, data=data, headers=headers)
    try:
        with urlopen(request, timeout=30) as response:
            result = json.load(response)
    except HTTPError as error:
        if service == "Telegram" and error.code == 429:
            try:
                result = json.loads(error.read())
                raise RateLimited(result.get("parameters", {}).get("retry_after", 5)) from None
            except (ValueError, TypeError):
                raise NotificationError("Telegram returned an invalid rate-limit response") from None
        # Never include the request URL: Telegram URLs contain the bot token.
        raise NotificationError(f"{service} API returned HTTP {error.code}") from None
    except (URLError, TimeoutError, OSError, ValueError):
        raise NotificationError(f"{service} request failed; check the service before retrying") from None
    if service == "Telegram" and not result.get("ok"):
        raise NotificationError("Telegram did not confirm the announcement")
    return result


class GitHub:
    def __init__(self, repository, token, api_url="https://api.github.com"):
        self.base = f"{api_url.rstrip('/')}/repos/{repository}"
        self.headers = {
            "Authorization": f"Bearer {token}",
            "Accept": "application/vnd.github+json",
            "X-GitHub-Api-Version": "2026-03-10",
            "User-Agent": "xyecoc-release-announcement",
        }

    def release(self, tag):
        return request_json(
            f"{self.base}/releases/tags/{quote(tag, safe='')}", self.headers, "GitHub"
        )

    def assets(self, release_id):
        assets = []
        page = 1
        while True:
            batch = request_json(
                f"{self.base}/releases/{release_id}/assets?per_page=100&page={page}",
                self.headers,
                "GitHub",
            )
            assets.extend(batch)
            if len(batch) < 100:
                return assets
            page += 1


def wait_for_apk(github, tag, timeout=900):
    deadline = time.monotonic() + timeout
    while True:
        release = github.release(tag)
        if release.get("draft") or not release.get("published_at"):
            raise NotificationError("The release must be published before it can be announced")
        apks = [
            asset
            for asset in github.assets(release["id"])
            if asset.get("state") == "uploaded"
            and asset.get("size", 0) > 0
            and asset.get("name", "").lower().endswith(".apk")
            and asset.get("browser_download_url", "").startswith("https://")
        ]
        if apks:
            return release, sorted(apks, key=lambda asset: asset["name"].lower())
        remaining = deadline - time.monotonic()
        if remaining <= 0:
            raise NotificationError("No fully uploaded APK appeared; announcement was not sent")
        print("Waiting for a fully uploaded APK...", flush=True)
        time.sleep(min(10, remaining))


def utf16_length(text):
    return len(text.encode("utf-16-le")) // 2


def split_text(text, limit=3500):
    """Keep all release notes, including emoji, within Telegram's text limit."""
    parts, buffer, units = [], [], 0
    for char in text:
        width = 2 if ord(char) > 0xFFFF else 1
        if units + width > limit:
            part = "".join(buffer)
            boundary = max(part.rfind("\n"), part.rfind(" "))
            if boundary >= len(part) // 2:
                parts.append(part[: boundary + 1])
                tail = part[boundary + 1 :]
                buffer, units = list(tail), utf16_length(tail)
            else:
                parts.append(part)
                buffer, units = [], 0
        buffer.append(char)
        units += width
    if buffer:
        parts.append("".join(buffer))
    return parts


def announce(token, chat_id, release, apks):
    title = release.get("name") or release["tag_name"]
    label = "Предварительный релиз" if release.get("prerelease") else "Новый релиз"
    notes = (release.get("body") or "").strip() or "Описание изменений не добавлено."
    text = f"🚀 {label}: {title}\n\nЧто нового:\n\n{notes}"
    parts = split_text(text)
    buttons = [
        [{"text": f"⬇️ {apk['name']}", "url": apk["browser_download_url"]}]
        for apk in apks[:4]
    ]
    buttons.append([{"text": "Открыть релиз", "url": release["html_url"]}])
    for index, part in enumerate(parts):
        payload = {
            "chat_id": chat_id,
            "text": part,
            "link_preview_options": {"is_disabled": True},
        }
        if index == len(parts) - 1:
            payload["reply_markup"] = {"inline_keyboard": buttons}
        for attempt in range(3):
            try:
                request_json(
                    f"https://api.telegram.org/bot{token}/sendMessage",
                    {"Content-Type": "application/json"},
                    "Telegram",
                    payload,
                )
                break
            except RateLimited as error:
                if attempt == 2 or error.seconds > 120:
                    raise NotificationError("Telegram rate limit exceeded; announcement stopped") from None
                time.sleep(error.seconds)
        if index < len(parts) - 1:
            time.sleep(1)
    print(f"Telegram announcement sent ({len(parts)} message(s)).")


def main():
    required = (
        "GITHUB_REPOSITORY", "GITHUB_TOKEN", "RELEASE_TAG",
        "TELEGRAM_BOT_TOKEN", "TELEGRAM_CHAT_ID",
    )
    values = {name: os.environ.get(name, "").strip() for name in required}
    for name, value in values.items():
        if not value:
            raise NotificationError(f"Missing required environment variable: {name}")
    github = GitHub(
        values["GITHUB_REPOSITORY"], values["GITHUB_TOKEN"],
        os.environ.get("GITHUB_API_URL", "https://api.github.com"),
    )
    release, apks = wait_for_apk(
        github, values["RELEASE_TAG"],
        int(os.environ.get("WAIT_FOR_APK_SECONDS", "900")),
    )
    announce(values["TELEGRAM_BOT_TOKEN"], values["TELEGRAM_CHAT_ID"], release, apks)


if __name__ == "__main__":
    try:
        main()
    except (NotificationError, ValueError) as error:
        print(f"Release announcement failed: {error}", file=sys.stderr)
        sys.exit(1)
