"""Source-level wiring regressions for responsive account/settings/rules screens.

These checks are deliberately not screenshots or Android instrumentation. They pin useful
layout and event contracts in environments where the Android toolchain is unavailable.
"""
from pathlib import Path
import unittest

ROOT = Path(__file__).resolve().parents[1] / "app/src/main/java/com/trimail/ui"
ACCOUNTS = (ROOT / "accounts/Accounts.kt").read_text()
SETTINGS = (ROOT / "settings/Settings.kt").read_text()
RULES = (ROOT / "rules/Rules.kt").read_text()


class SettingsAccountsUiTest(unittest.TestCase):
    def test_secondary_screens_use_deck_chrome_and_insets(self):
        for source in (ACCOUNTS, SETTINGS, RULES):
            with self.subTest(screen=source.splitlines()[0]):
                self.assertIn("DeckTopBar(", source)
                self.assertIn("containerColor = Deck.colors.background", source)
                self.assertIn("consumeWindowInsets(padding)", source)

    def test_account_card_actions_wrap_separately_from_email(self):
        self.assertIn("private fun AccountCard(", ACCOUNTS)
        card = ACCOUNTS.split("private fun AccountCard(", 1)[1].split("private fun", 1)[0]
        self.assertIn("Text(a.email", card)
        self.assertIn("FlowRow(", card)
        self.assertIn('Text("Reconnect")', card)
        self.assertIn('Text("Edit")', card)
        self.assertIn('Text("Remove")', card)

    def test_reconnect_dialog_targets_the_selected_yahoo_account(self):
        self.assertIn("reconnect = yahooReconnect", ACCOUNTS)
        dialog = ACCOUNTS.split("private fun YahooDialog(", 1)[1]
        self.assertIn('mutableStateOf(reconnect?.email.orEmpty())', dialog)
        self.assertIn("readOnly = reconnect != null", dialog)
        self.assertIn('var pw by remember { mutableStateOf("") }', dialog)
        self.assertIn("dismissOnClickOutside = !busy", dialog)
        self.assertIn("enabled = !busy", dialog)

    def test_yahoo_connection_error_is_visible_inside_the_dialog(self):
        self.assertIn("error = yahooError", ACCOUNTS)
        dialog = ACCOUNTS.split("private fun YahooDialog(", 1)[1]
        self.assertIn("if (error != null) Text(error", dialog)
        self.assertIn("yahooError.value = null", ACCOUNTS)
        self.assertIn("yahooError.value =", ACCOUNTS)

    def test_form_content_scrolls_with_keyboard(self):
        edit = ACCOUNTS.split('editing?.let', 1)[1].split('confirmRemove?.let', 1)[0]
        yahoo = ACCOUNTS.split('private fun YahooDialog(', 1)[1]
        editor = RULES.split('editing?.let', 1)[1]
        for source in (edit, yahoo, editor):
            self.assertIn("imePadding()", source)
            self.assertIn("verticalScroll(rememberScrollState())", source)
            self.assertIn("fillMaxWidth()", source)

    def test_color_selection_wraps_and_has_accessible_targets(self):
        self.assertIn("selectableGroup()", ACCOUNTS)
        self.assertIn(".size(48.dp)", ACCOUNTS)
        self.assertIn("role = Role.RadioButton", ACCOUNTS)
        self.assertIn("contentDescription = colorNames[i]", ACCOUNTS)

    def test_loading_is_distinct_from_empty_collection(self):
        self.assertIn("StateFlow<List<MailAccount>?>", ACCOUNTS)
        self.assertIn("accounts == null", ACCOUNTS)
        self.assertIn('Text("No accounts connected', ACCOUNTS)
        self.assertIn("StateFlow<List<SenderRule>?>", RULES)
        self.assertIn("rules == null", RULES)
        self.assertIn('Text("No rules yet', RULES)
        self.assertIn("StateFlow<AppSettings?>", SETTINGS)

    def test_settings_toggle_has_one_accessible_switch_action(self):
        toggle = SETTINGS.split("private fun Toggle(", 1)[1].split("private fun", 1)[0]
        self.assertIn(".toggleable(", toggle)
        self.assertIn("role = Role.Switch", toggle)
        self.assertIn("onCheckedChange = null", toggle)
        self.assertIn('"Sync requested', SETTINGS)

    def test_rules_edit_delete_and_apply_actions_are_explicit(self):
        self.assertIn("editing = r", RULES)
        self.assertIn("confirmDelete = r", RULES)
        self.assertIn("confirmDelete?.let", RULES)
        self.assertIn('Text("Apply to existing mail")', RULES)
        self.assertIn("confirmApply = true", RULES)
        self.assertIn("if (confirmApply)", RULES)
        self.assertIn("bottomBar =", RULES)
        self.assertIn("navigationBarsPadding()", RULES)

    def test_label_rule_requires_nonempty_label(self):
        self.assertIn("action != RuleAction.LABEL || label.isNotBlank()", RULES)


if __name__ == "__main__":
    unittest.main()
