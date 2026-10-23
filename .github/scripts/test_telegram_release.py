import io
import json
import os
import unittest
from unittest.mock import Mock, patch
from urllib.error import HTTPError, URLError

import telegram_release as notify


def published_release(**changes):
    result = {
        "id": 42,
        "tag_name": "v1.0.5",
        "name": "Xyecoc Mail 1.0.5",
        "draft": False,
        "prerelease": False,
        "published_at": "2026-10-23T00:00:00Z",
        "body": "Исправления и новый интерфейс.",
        "html_url": "https://github.com/owner/repo/releases/tag/v1.0.5",
    }
    return result | changes


def apk(**changes):
    result = {
        "name": "app-release.apk",
        "state": "uploaded",
        "size": 1024,
        "browser_download_url": "https://github.com/owner/repo/releases/download/v1.0.5/app-release.apk",
    }
    return result | changes


class ReleaseNotificationTest(unittest.TestCase):
    @patch.object(notify.time, "sleep")
    @patch.object(notify.time, "monotonic", return_value=0)
    def test_waits_for_completed_nonempty_apk_and_uses_fresh_notes(self, clock, sleep):
        github = Mock()
        github.release.side_effect = [published_release(body="Старый текст"), published_release()]
        github.assets.side_effect = [
            [apk(state="new"), apk(name="file.apk.sha256"), apk(size=0)],
            [apk()],
        ]
        release, assets = notify.wait_for_apk(github, "v1.0.5")
        self.assertEqual("Исправления и новый интерфейс.", release["body"])
        self.assertEqual([apk()], assets)
        sleep.assert_called_once_with(10)

    @patch.object(notify.time, "monotonic", side_effect=[0, 900])
    def test_timeout_does_not_treat_aab_or_started_upload_as_ready(self, clock):
        github = Mock()
        github.release.return_value = published_release()
        github.assets.return_value = [apk(state="new"), apk(name="app.aab"), apk(size=0)]
        with self.assertRaisesRegex(notify.NotificationError, "announcement was not sent"):
            notify.wait_for_apk(github, "v1.0.5")

    def test_draft_is_never_announced(self):
        github = Mock()
        github.release.return_value = published_release(draft=True, published_at=None)
        with self.assertRaisesRegex(notify.NotificationError, "must be published"):
            notify.wait_for_apk(github, "v1.0.5")
        github.assets.assert_not_called()

    @patch.object(notify, "request_json")
    def test_assets_are_paginated(self, request):
        request.side_effect = [[apk(name="file.zip")] * 100, [apk()]]
        assets = notify.GitHub("owner/repo", "github-test-token").assets(42)
        self.assertEqual(101, len(assets))
        self.assertIn("page=2", request.call_args.args[0])

    @patch.object(notify, "request_json")
    def test_tag_is_url_encoded(self, request):
        notify.GitHub("owner/repo", "github-test-token").release("test/v1.0.5")
        self.assertTrue(request.call_args.args[0].endswith("/test%2Fv1.0.5"))

    def test_long_unicode_changelog_is_preserved_within_telegram_limit(self):
        text = "Новый релиз 🚀\n" + "Исправления 📨 и улучшения интерфейса.\n" * 350
        parts = notify.split_text(text)
        self.assertEqual(text, "".join(parts))
        self.assertGreater(len(parts), 1)
        self.assertTrue(all(0 < notify.utf16_length(part) <= 3500 for part in parts))

    @patch.object(notify, "request_json")
    def test_announcement_contains_notes_and_download_button_without_evaluating_text(self, request):
        notes = '## Изменения\n$(touch /tmp/never-run) <tag> & "quotes"'
        notify.announce("bot-test-token", "-100123", published_release(body=notes), [apk()])
        payload = request.call_args.args[3]
        self.assertEqual("-100123", payload["chat_id"])
        self.assertIn(notes, payload["text"])
        self.assertNotIn("parse_mode", payload)
        self.assertEqual(apk()["browser_download_url"], payload["reply_markup"]["inline_keyboard"][0][0]["url"])

    @patch.object(notify.time, "sleep")
    @patch.object(notify, "request_json")
    def test_long_notes_are_sent_completely_and_buttons_follow_the_last_part(self, request, sleep):
        notes = "Исправлено 📨\n" * 1000
        notify.announce("bot-test-token", "-100123", published_release(body=notes), [apk()])
        payloads = [call.args[3] for call in request.call_args_list]
        self.assertTrue("".join(p["text"] for p in payloads).endswith(notes.strip()))
        self.assertTrue(all("reply_markup" not in p for p in payloads[:-1]))
        self.assertIn("reply_markup", payloads[-1])

    @patch.object(notify, "urlopen")
    def test_transport_errors_never_expose_the_bot_token(self, open_url):
        token = "bot-test-token"
        open_url.side_effect = URLError(f"https://api.telegram.org/bot{token}/sendMessage")
        with self.assertRaises(notify.NotificationError) as raised:
            notify.request_json(f"https://api.telegram.org/bot{token}/sendMessage", {}, "Telegram", {})
        self.assertNotIn(token, str(raised.exception))

    @patch.object(notify, "urlopen")
    def test_http_403_is_an_error_without_secret_url_in_logs(self, open_url):
        url = "https://api.telegram.org/botbot-test-token/sendMessage"
        open_url.side_effect = HTTPError(url, 403, "Forbidden", {}, io.BytesIO(b"{}"))
        with self.assertRaisesRegex(notify.NotificationError, "HTTP 403") as raised:
            notify.request_json(url, {}, "Telegram", {})
        self.assertNotIn("bot-test-token", str(raised.exception))

    @patch.object(notify.time, "sleep")
    @patch.object(notify, "request_json")
    def test_only_explicit_rate_limit_is_retried(self, request, sleep):
        request.side_effect = [notify.RateLimited(3), {"ok": True}]
        notify.announce("bot-test-token", "-100123", published_release(), [apk()])
        self.assertEqual(2, request.call_count)
        sleep.assert_called_once_with(3)

    @patch.object(notify, "request_json", side_effect=notify.NotificationError("network timeout"))
    def test_ambiguous_send_failure_is_not_automatically_duplicated(self, request):
        with self.assertRaises(notify.NotificationError):
            notify.announce("bot-test-token", "-100123", published_release(), [apk()])
        request.assert_called_once()

    @patch.dict(os.environ, {}, clear=True)
    @patch.object(notify, "request_json")
    def test_missing_configuration_fails_before_any_network_request(self, request):
        with self.assertRaisesRegex(notify.NotificationError, "Missing required"):
            notify.main()
        request.assert_not_called()


if __name__ == "__main__":
    unittest.main()
