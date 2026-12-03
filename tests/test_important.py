"""Run actual Room query and migration SQL against the previous exported schema."""
import json
import pathlib
import re
import sqlite3
import unittest

ROOT = pathlib.Path(__file__).resolve().parents[1]
LOCAL = ROOT / "app/src/main/java/com/trimail/data/local"
SOURCE = (LOCAL / "Daos.kt").read_text()
QUERIES = dict((name, sql) for sql, name in re.findall(
    r'@Query\(\s*"""((?:(?!""").)*)"""\s*\)\s*abstract\s+(?:suspend\s+)?fun\s+(\w+)', SOURCE, re.S))
QUERIES.update((name, sql) for sql, name in re.findall(
    r'@Query\("([^"]+)"\)\s*abstract\s+(?:suspend\s+)?fun\s+(\w+)', SOURCE))
LIGHT = {
    name: ''.join(re.findall(r'"([^"]*)"', body))
    for name, body in re.findall(r'const val (LIGHT_COLUMNS(?:_Q)?) = (.*?)(?=\n\n)',
                                  (LOCAL / "Entities.kt").read_text(), re.S)
}
DB = (LOCAL / "TriMailDatabase.kt").read_text()

class ImportantTest(unittest.TestCase):
    def setUp(self):
        self.db = sqlite3.connect(":memory:")
        self.addCleanup(self.db.close)
        schema = json.loads((ROOT / "app/schemas/com.trimail.data.local.TriMailDatabase/4.json").read_text())["database"]
        for entity in schema["entities"]:
            self.db.execute(entity["createSql"].replace("${TABLE_NAME}", entity["tableName"]))
            for index in entity.get("indices", []):
                self.db.execute(index["createSql"].replace("${TABLE_NAME}", entity["tableName"]))
        for entity in schema["entities"]:
            for trigger in entity.get("contentSyncTriggers", []):
                self.db.execute(trigger)
        cols = self.db.execute("PRAGMA table_info(messages)").fetchall()
        names = [c[1] for c in cols if c[1] != "id"]
        for i, (acct, folder) in enumerate([("gmail", "INBOX"), ("yahoo", "ARCHIVE"), ("gmail", "TRASH"), ("yahoo", "SPAM"), ("gmail", "INBOX")], 1):
            values = [None if not c[3] else (0 if c[2] == "INTEGER" else "") for c in cols if c[1] != "id"]
            for k, v in dict(msgKey=f"k{i}", accountId=acct, remoteId=f"r{i}", threadKey=f"thread{i}",
                             subject=f"Preserve mail {i}", bodyText="cached body", dateMillis=i,
                             folder=folder, isRead=1, category="NEWSLETTERS").items():
                values[names.index(k)] = v
            self.db.execute("INSERT INTO messages ("+",".join(names)+") VALUES ("+",".join("?" for _ in names)+")", values)
        self.assertIn("val MIGRATION_4_5 =", DB, "Important needs an additive migration of existing mail")
        migration = DB.split("val MIGRATION_4_5 =",1)[1].split("val ALL_MIGRATIONS")[0]
        for sql in re.findall(r'db.execSQL\("([^"]+)"\)', migration):
            self.db.execute(sql)

    def query(self, name, **params):
        self.assertIn(name, QUERIES, f"Missing DAO operation {name}")
        sql = re.sub(r'\$(LIGHT_COLUMNS(?:_Q)?)', lambda m: LIGHT[m[1]], QUERIES[name])
        if name == "cleanCandidates":
            params.setdefault("afterId", 0)
        cursor = self.db.execute(sql, params)
        return [dict(zip([d[0] for d in cursor.description], row)) for row in cursor] if cursor.description else []

    def test_migration_defaults_to_unmarked_and_retains_cached_mail(self):
        self.assertEqual(self.db.execute("SELECT subject,bodyText,important FROM messages WHERE msgKey='k1'").fetchone(), ("Preserve mail 1","cached body",0))
        self.assertEqual(self.db.execute("SELECT COUNT(*) FROM messages_fts WHERE messages_fts MATCH 'Preserve'").fetchone(), (5,))

    def test_flag_queue_is_account_scoped_and_count_matches(self):
        for i in range(1, 5):
            self.query("setImportant", key=f"k{i}", important=1)
        self.assertEqual([r["msgKey"] for r in self.query("observeImportant", accountId=None)], ["k2","k1"])
        self.assertEqual([r["msgKey"] for r in self.query("observeImportant", accountId="gmail")], ["k1"])
        self.assertEqual([r["msgKey"] for r in self.query("observeImportant", accountId="yahoo")], ["k2"])
        self.assertEqual(list(self.query("countImportant")[0].values()), [2])
        self.query("setImportant", key="k1", important=0)
        self.assertEqual([r["msgKey"] for r in self.query("observeImportant", accountId=None)], ["k2"])

    def test_primary_automated_mail_is_available_for_expanded_cleanup(self):
        self.db.execute("UPDATE messages SET category='PRIMARY', fromEmail='no-reply@example.com' WHERE msgKey='k1'")
        self.assertEqual([r["msgKey"] for r in self.query("cleanCandidates", olderThan=999)], ["k1", "k5"])

    def test_marked_message_retains_flag_in_search_and_is_excluded_from_clean_candidates(self):
        self.query("setImportant", key="k1", important=1)
        search = self.query("search", query="Preserve", accountId="gmail")
        self.assertEqual(next(r for r in search if r["msgKey"]=="k1")["important"], 1)
        candidates = self.query("cleanCandidates", olderThan=999)
        self.assertEqual([r["msgKey"] for r in candidates], ["k5"])
        self.query("setImportant", key="k1", important=0)
        self.assertEqual([r["msgKey"] for r in self.query("cleanCandidates", olderThan=999)], ["k1","k5"])

if __name__ == "__main__":
    unittest.main()
