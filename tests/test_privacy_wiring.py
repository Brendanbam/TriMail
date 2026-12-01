"""Security-sensitive Android wiring checks, runnable without the Android SDK.

These assert configuration/call-site constraints; JVM tests cover pure policy/parser logic.
An Android device test is still needed for actual WebView and lock-screen behavior.
"""
from pathlib import Path
import unittest

ROOT = Path(__file__).resolve().parents[1] / "app/src/main/java/com/trimail"
THREAD = (ROOT / "ui/thread/Thread.kt").read_text()
COMPONENTS = (ROOT / "ui/components/Components.kt").read_text()
NOTIFICATIONS = (ROOT / "sync/Notifications.kt").read_text()


class PrivacyWiringTest(unittest.TestCase):
    def test_print_is_offline_and_never_opens_links(self):
        print_fn = THREAD.split("private fun printThread(", 1)[1]
        self.assertIn("web.settings.blockNetworkLoads = true", print_fn)
        self.assertIn("web.settings.blockNetworkImage = true", print_fn)
        self.assertIn("web.settings.allowContentAccess = false", print_fn)
        self.assertIn("default-src 'none'", print_fn)
        self.assertIn("override fun shouldOverrideUrlLoading", print_fn)
        self.assertIn("= true", print_fn)

    def test_thread_uses_central_suspicious_email_image_policy(self):
        self.assertIn("EmailSafety.imagePolicy(", THREAD)
        self.assertIn("if (policy == ImagePolicy.BLOCK_ALL)", THREAD)
        self.assertIn("Remote images are allowed for this message", THREAD)
        self.assertIn("wv.settings.blockNetworkLoads = blockAll", COMPONENTS)

    def test_html_renderer_only_opens_links_after_a_user_gesture(self):
        self.assertIn("!request.isForMainFrame || !request.hasGesture()", COMPONENTS)

    def test_mail_notification_has_safe_public_version_and_secret_codes(self):
        self.assertIn("NotificationCompat.VISIBILITY_SECRET", NOTIFICATIONS)
        self.assertIn(".setPublicVersion(", NOTIFICATIONS)
        self.assertIn("NotificationCompat.VISIBILITY_PRIVATE", NOTIFICATIONS)
        self.assertIn('"Copy code"', NOTIFICATIONS)
        self.assertNotIn('"Copy $code"', NOTIFICATIONS)

    def test_notification_actions_require_unlock_and_clipboard_has_no_secret_toast(self):
        self.assertIn(".setAuthenticationRequired(true)", NOTIFICATIONS)
        receive = NOTIFICATIONS.split("override fun onReceive(", 1)[1].split("val pending = goAsync()", 1)[0]
        self.assertIn("isDeviceLocked", receive)
        self.assertIn("isKeyguardLocked", receive)
        clipboard = NOTIFICATIONS.split("object CodeClipboard", 1)[1]
        self.assertIn("isDeviceLocked", clipboard)
        self.assertIn("isKeyguardLocked", clipboard)
        self.assertIn("EXTRA_IS_SENSITIVE", clipboard)
        self.assertNotIn('"Code $code copied"', clipboard)

    def test_thread_actions_restore_exact_message_followup_and_mailbox(self):
        self.assertIn("repo.restore(it)", THREAD)
        self.assertIn("head?.folder in setOf(Folder.ARCHIVE, Folder.TRASH)", THREAD)
        self.assertIn('Text("Restore to inbox")', THREAD)
        self.assertIn("repo.restoreFollowUp(msgKey)", THREAD)
        self.assertIn("onResumeFollowUp = { vm.resumeFollowUp(m.key) }", THREAD)
        self.assertIn("if (m.followUpDismissed)", THREAD)
        self.assertIn("head.needsReply && !head.followUpDismissed", THREAD)


if __name__ == "__main__":
    unittest.main()
