"""Compare migrated SQLite structure to Room's compiler-exported v4 schema."""
import json
import pathlib
import re
import sqlite3
import unittest
ROOT = pathlib.Path(__file__).resolve().parents[1]
SCHEMA = ROOT / 'app/schemas/com.trimail.data.local.TriMailDatabase/4.json'
DB_SOURCE = ROOT / 'app/src/main/java/com/trimail/data/local/TriMailDatabase.kt'

class SchemaUpgradeTest(unittest.TestCase):
    def test_v3_layout_upgrades_to_exported_v4_with_mail_and_queue_intact(self):
        schema = json.loads(SCHEMA.read_text())['database']
        fresh = sqlite3.connect(':memory:')
        old = sqlite3.connect(':memory:')
        self.addCleanup(fresh.close); self.addCleanup(old.close)
        for db in (fresh, old):
            for entity in schema['entities']:
                table = entity['tableName']
                db.execute(entity['createSql'].replace('${TABLE_NAME}', table))
                for index in entity.get('indices', []):
                    db.execute(index['createSql'].replace('${TABLE_NAME}', table))
            for entity in schema['entities']:
                for trigger in entity.get('contentSyncTriggers', []):
                    db.execute(trigger)
        # v3 differs only by these additive v4 fields/table; derive its prior layout
        # from the compiler export, independently of the actual migration SQL.
        old.execute('ALTER TABLE messages DROP COLUMN replyTo')
        old.execute('ALTER TABLE pending_actions DROP COLUMN expectedRemoteId')
        old.execute('ALTER TABLE pending_actions DROP COLUMN cleanup')
        old.execute('DROP TABLE clean_history')
        cols = old.execute('PRAGMA table_info(messages)').fetchall()
        names = [c[1] for c in cols if c[1] != 'id']
        values = [None if not c[3] else (0 if c[2] == 'INTEGER' else '') for c in cols if c[1] != 'id']
        for k, value in {'msgKey':'msg','accountId':'acct','remoteId':'remote','subject':'Preserve me','bodyText':'original body','folder':'INBOX'}.items():
            values[names.index(k)] = value
        old.execute('INSERT INTO messages ('+','.join(names)+') VALUES ('+','.join('?' for _ in names)+')',values)
        old.execute("INSERT INTO pending_actions(accountId,msgKey,action,createdAt,attempts) VALUES ('acct','msg','TRASH',1,2)")
        migration = DB_SOURCE.read_text().split('val MIGRATION_3_4 =',1)[1].split('val ALL_MIGRATIONS')[0]
        for sql in re.findall(r'db.execSQL\("([^"]+)"\)', migration):
            old.execute(sql)
        for entity in schema['entities']:
            table = entity['tableName']
            self.assertEqual(fresh.execute(f'PRAGMA table_info({table})').fetchall(), old.execute(f'PRAGMA table_info({table})').fetchall(), table)
            self.assertEqual(fresh.execute(f'PRAGMA index_list({table})').fetchall(), old.execute(f'PRAGMA index_list({table})').fetchall(), table)
        self.assertEqual(old.execute('SELECT subject,bodyText,replyTo FROM messages').fetchall(), [('Preserve me','original body',None)])
        self.assertEqual(old.execute('SELECT action,attempts,expectedRemoteId,cleanup FROM pending_actions').fetchall(), [('TRASH',2,None,None)])
        self.assertEqual(old.execute("SELECT rowid FROM messages_fts WHERE messages_fts MATCH 'Preserve'").fetchall(), [(1,)])

if __name__ == '__main__': unittest.main()
