"""UI wiring guards for tracker and Auto-Clean; actual layout needs a device test."""
from pathlib import Path
import unittest

ROOT = Path(__file__).resolve().parents[1] / "app/src/main/java/com/trimail/ui"
CLEAN = (ROOT / "clean/AutoClean.kt").read_text()
TRACKER = (ROOT / "tracker/Tracker.kt").read_text()
TRACK_ACTIVITY = (ROOT / "tracker/TrackActivity.kt").read_text()


class TrackerAndCleanUiTest(unittest.TestCase):
    def test_cleanup_preview_failure_is_not_treated_as_a_tidy_inbox(self):
        self.assertNotIn("getOrDefault(CleanPlan(emptyList()))", CLEAN)
        self.assertIn("preview.policy == s.copy(enabled = true)", CLEAN)
        self.assertIn("Could not calculate cleanup estimate", CLEAN)
        self.assertIn("Refresh estimate", CLEAN)

    def test_sender_actions_require_explicit_confirmation(self):
        sender_rows = CLEAN.split("items(visibleSenders", 1)[-1].split("confirmPlan?.let", 1)[0]
        self.assertIn("confirmSender = SenderConfirmation(st,", sender_rows)
        self.assertNotIn("vm.autoArchive(st)", sender_rows)
        self.assertNotIn("vm.unsubscribe(st)", sender_rows)
        self.assertIn("Create archive rule?", CLEAN)
        self.assertIn("Unsubscribe from this sender?", CLEAN)
        self.assertIn("vm.autoArchive(confirmed.sender)", CLEAN)
        self.assertIn("vm.unsubscribe(confirmed.sender)", CLEAN)

    def test_cleanup_never_hides_sender_when_archive_request_fails(self):
        fn = CLEAN.split("fun autoArchive(", 1)[1].split("@Composable", 1)[0]
        self.assertNotIn("getOrDefault(0)", fn)
        self.assertIn("repo.autoArchiveSender", fn)
        self.assertIn("handledSenders.value += s.email", fn)
        self.assertIn("check Sender rules", fn)

    def test_high_risk_clean_confirmation_uses_snapshot_and_move_breakdown(self):
        dialog = CLEAN.split("confirmPlan?.let", 1)[1]
        self.assertIn("vm.cleanNow(confirmed)", dialog)
        self.assertIn("confirmed.items.count", dialog)
        self.assertIn("No email is permanently deleted", dialog)
        self.assertIn("enabled = !working", dialog)

    def test_tracker_shows_loading_and_errors_separately_from_empty_cache(self):
        self.assertIn("TrackerLoad", TRACKER)
        self.assertIn("Could not load packages", TRACKER)
        self.assertIn("Could not load bills", TRACKER)
        self.assertIn("Retry loading", TRACKER)
        self.assertIn("rememberSaveable", TRACKER)

    def test_background_carrier_check_cannot_take_focus_and_recheck_can_finish(self):
        self.assertIn("IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS", TRACKER)
        self.assertIn("isFocusable = false", TRACKER)
        self.assertIn("if (queue.isNotEmpty())", TRACKER)
        self.assertIn("fun finishCheck()", TRACKER)
        self.assertIn("checkQueue.value = emptyList()", TRACKER)
        self.assertIn("onFinished = vm::finishCheck", TRACKER)

    def test_tracking_page_reports_main_frame_failure_without_noisy_subresource_errors(self):
        self.assertIn("override fun onReceivedError", TRACK_ACTIVITY)
        self.assertIn("override fun onReceivedHttpError", TRACK_ACTIVITY)
        self.assertIn("if (request.isForMainFrame)", TRACK_ACTIVITY)
        self.assertIn("Could not load tracking page", TRACK_ACTIVITY)
        self.assertIn("Retry", TRACK_ACTIVITY)
        self.assertIn("Open in browser", TRACK_ACTIVITY)
        self.assertIn("onRelease =", TRACK_ACTIVITY)

if __name__ == "__main__":
    unittest.main()
