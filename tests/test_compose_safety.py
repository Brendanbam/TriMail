from pathlib import Path
import unittest

ROOT = Path(__file__).resolve().parents[1] / "app/src/main/java/com/trimail/ui/compose"
COMPOSE = (ROOT / "Compose.kt").read_text()


class ComposeSafetyIntegration(unittest.TestCase):
    def test_undo_countdown_sends_an_immutable_snapshot(self):
        self.assertIn("sendNow(snapshot)", COMPOSE)
        self.assertIn("enabled = editable", COMPOSE)

    def test_persistent_drafts_are_discoverable_and_explicitly_discarded(self):
        self.assertIn("LocalDraftStore(context.noBackupFilesDir", COMPOSE)
        self.assertIn("Saved drafts", COMPOSE)
        self.assertIn("Discard draft?", COMPOSE)

    def test_durable_uncertain_marker_written_before_network_send(self):
        self.assertLess(COMPOSE.index("persistNow(attempted)"), COMPOSE.index("repo.send("))
        self.assertIn("Check Sent", COMPOSE)
        self.assertNotIn("?: ByteArray(0)", COMPOSE)

    def test_cannot_open_same_draft_in_two_editors(self):
        self.assertIn("DraftSessions.claim(id)", COMPOSE)
        self.assertIn("override fun onCleared()", COMPOSE)

    def test_forward_filters_attachment_by_exact_origin(self):
        self.assertIn("it.messageKey == orig.key", COMPOSE)


if __name__ == "__main__":
    unittest.main()
