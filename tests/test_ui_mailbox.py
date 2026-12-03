"""Regression contracts for Compose wiring when an Android SDK isn't installed locally."""
from pathlib import Path
import unittest
ROOT = Path(__file__).resolve().parents[1]
UI = ROOT / "app/src/main/java/com/trimail/ui"
MAILBOX = (UI / "mailbox/MailboxScreen.kt").read_text()
VM = (UI / "mailbox/MailboxViewModel.kt").read_text()
DECK = (UI / "components/Deck.kt").read_text()
COMPONENTS = (UI / "components/Components.kt").read_text()
THEME = (UI / "theme/Theme.kt").read_text()

class MailboxUiTest(unittest.TestCase):
    def test_dock_gets_real_reserved_space_not_overlay(self):
        self.assertIn("bottomBar = {", MAILBOX)
        self.assertIn("navigationBarsPadding()", MAILBOX)
        self.assertNotIn("bottom = 120.dp", MAILBOX)
        self.assertNotIn("SnackbarHost(snackbar, Modifier.padding(bottom", MAILBOX)
    def test_search_can_use_full_width_on_compact_screens(self):
        self.assertIn("val stackedSearch", MAILBOX)
        self.assertIn("if (stackedSearch)", MAILBOX)
        self.assertIn("OutlinedTextField(", MAILBOX)
        self.assertIn("ImeAction.Search", MAILBOX)
        self.assertIn("label = { Text(\"Search cached mail\") }", MAILBOX)
    def test_keyboard_hides_nonessential_chrome(self):
        self.assertTrue("accounts.isNotEmpty() && !keyboardVisible" in MAILBOX)
        self.assertTrue("if (!keyboardVisible || !stackedSearch)" in MAILBOX)
    def test_select_all_scope_and_actions_are_not_accidentally_wider(self):
        self.assertIn("visibleSelectionKeys(", MAILBOX)
        self.assertNotIn("vm.selectAll(messages.map", MAILBOX)
        self.assertIn("if (env.selection.isEmpty()) env.settings.swipeLeft else SwipeAction.NONE", MAILBOX)
        self.assertIn("if (env.selection.isEmpty()) Trailing(env, m)", MAILBOX)
        self.assertIn("if (mode.value != value) clearSelection()", VM)
    def test_inflight_swipe_cannot_act_in_selection_mode(self):
        self.assertTrue("val left by rememberUpdatedState(swipeLeft)" in COMPONENTS)
        self.assertTrue("val right by rememberUpdatedState(swipeRight)" in COMPONENTS)
        self.assertTrue("if (selection.value.isNotEmpty() || action == SwipeAction.NONE) return" in VM)
    def test_controls_are_accessible_and_readable(self):
        self.assertIn("size(48.dp)", DECK)
        self.assertIn("heightIn(min = 48.dp)", DECK)
        self.assertIn("color.readableOn(", DECK)
        self.assertIn("Role.Tab", DECK)
        self.assertIn("overflow = TextOverflow.Ellipsis", DECK)
        self.assertIn("readableOn(", THEME)
    def test_mailbox_tabs_have_distinct_accessibility_names(self):
        radar = MAILBOX.split("private fun TriageRadar(", 1)[1].split("@Composable", 1)[0]
        self.assertIn('contentDescription = "Open ${item.label} mailbox"', radar)
        self.assertIn("Role.Tab", radar)
    def test_message_card_uses_two_line_subject_and_selection_semantics(self):
        self.assertIn("maxLines = 2, overflow = TextOverflow.Ellipsis", COMPONENTS)
        self.assertIn("semantics { this.selected = checked ||", COMPONENTS)
    def test_system_bars_follow_the_actual_app_theme(self):
        activity = (UI.parent / "MainActivity.kt").read_text()
        self.assertTrue("isAppearanceLightStatusBars = !dark" in activity)
        self.assertTrue("isAppearanceLightNavigationBars = !dark" in activity)
    def test_empty_state_is_scrollable(self):
        empty = MAILBOX.split("fun EmptyState(", 1)[1]
        self.assertIn("verticalScroll", empty)

if __name__ == "__main__":
    unittest.main()
