"""Source-level UI wiring guards; Android CI builds Compose; device previews remain manual."""
from pathlib import Path
import unittest

ROOT = Path(__file__).resolve().parents[1] / "app/src/main/java/com/trimail/ui"
COMPOSE = (ROOT / "compose/Compose.kt").read_text()
THREAD = (ROOT / "thread/Thread.kt").read_text()


class UiComposeThread(unittest.TestCase):
    def test_composer_error_is_not_an_infinite_loading_state(self):
        self.assertIn("val loadError: String?", COMPOSE)
        self.assertIn("Couldn't open composer", COMPOSE)
        self.assertIn("Retry opening", COMPOSE)

    def test_composer_scrolls_under_keyboard_without_double_insets(self):
        self.assertIn("modifier = Modifier.imePadding()", COMPOSE)
        self.assertIn("consumeWindowInsets(padding)", COMPOSE)
        self.assertIn("KeyboardType.Email", COMPOSE)

    def test_attachments_remain_identifiable_and_removable(self):
        self.assertIn('Icon(Icons.Default.Close, "Remove ${f.name}")', COMPOSE)
        self.assertIn('Text(f.name', COMPOSE)
        self.assertIn('Text(a.filename', THREAD)

    def test_quoted_preview_discloses_truncation_and_can_expand(self):
        self.assertIn('Show full quoted text', COMPOSE)
        self.assertIn('showFullQuote', COMPOSE)

    def test_thread_action_matches_current_selection_not_stale_message(self):
        self.assertIn("lookup.key == selectedKey", THREAD)
        self.assertIn("key.value != expectedKey", THREAD)
        self.assertIn("displayedThread", THREAD)

    def test_stale_event_does_not_close_or_open_in_another_thread(self):
        self.assertIn("if (vm.selectedKey.value != eventKey) return@collect", THREAD)

    def test_thread_has_loading_missing_and_retry_states(self):
        self.assertIn("ThreadLookup", THREAD)
        self.assertIn("Message is no longer available", THREAD)
        self.assertIn("Retry loading", THREAD)

    def test_narrow_thread_toolbar_keeps_secondary_actions_in_overflow(self):
        self.assertIn("BoxWithConstraints", THREAD)
        self.assertIn("compact", THREAD)
        self.assertIn('text = { Text("Snooze") }', THREAD)
        self.assertIn('text = { Text("Mark unread") }', THREAD)

    def test_message_exposes_sender_and_expand_state(self):
        self.assertIn("stateDescription", THREAD)
        self.assertIn("m.fromEmail", THREAD)
        self.assertIn("rememberSaveable(m.key)", THREAD)


if __name__ == "__main__":
    unittest.main()

class ThreadPartsFailureTest(unittest.TestCase):
    def test_thread_and_attachment_errors_have_retry_feedback(self):
        from pathlib import Path
        thread = (Path(__file__).resolve().parents[1] / "app/src/main/java/com/trimail/ui/thread/Thread.kt").read_text()
        self.assertTrue("_threadError.value = it.message" in thread)
        self.assertTrue("_attachmentError.value = it.message" in thread)
        self.assertTrue("Some conversation details could not load" in thread)
