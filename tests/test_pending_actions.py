"""Run actual Room queue SQL and migrations against SQLite without the Android SDK."""
import pathlib, re, sqlite3, unittest
ROOT = pathlib.Path(__file__).resolve().parents[1]
SRC = ROOT / 'app/src/main/java/com/trimail/data/local'
DAO = (SRC / 'Daos.kt').read_text()
QUERIES = dict((name, sql) for sql,name in re.findall(r'@Query\("([^"]+)"\)\s*(?:abstract\s+)?(?:suspend\s+)?fun\s+(\w+)', DAO))
MIGRATION = (SRC / 'TriMailDatabase.kt').read_text()
class QueueTest(unittest.TestCase):
    def setUp(self):
        self.db = sqlite3.connect(':memory:')
        self.addCleanup(self.db.close)
        self.db.executescript("""
          CREATE TABLE messages (id INTEGER PRIMARY KEY, msgKey TEXT, accountId TEXT, remoteId TEXT, subject TEXT, isStarred INTEGER);
          CREATE TABLE pending_actions (id INTEGER PRIMARY KEY, accountId TEXT, msgKey TEXT, action TEXT, createdAt INTEGER, attempts INTEGER);
          INSERT INTO messages VALUES(1,'m','a','Inbox|3|11','Keep me',0);
          INSERT INTO pending_actions VALUES(1,'a','m','TRASH',1,10);
          INSERT INTO pending_actions VALUES(2,'a','m','READ',2,0);
        """)
    def sql(self, name, **params):
        self.assertIn(name, QUERIES, f"Missing actual DAO query {name}")
        return self.db.execute(QUERIES[name],params)
    def migrate(self):
        part = MIGRATION.split('val MIGRATION_3_4 =',1)
        self.assertEqual(len(part),2,'Missing non-destructive v3 -> v4 migration')
        for statement in re.findall(r'db.execSQL\("([^"]+)"\)',part[1].split('val ALL_MIGRATIONS')[0]):
            self.db.execute(statement)
    def test_migration_preserves_pending_intents_and_mail(self):
        self.migrate()
        self.assertEqual(self.db.execute('SELECT subject,replyTo FROM messages').fetchone(),('Keep me',None))
        self.assertEqual(self.db.execute('SELECT action,expectedRemoteId,attempts FROM pending_actions ORDER BY id').fetchall(),
                         [('TRASH',None,10),('READ',None,0)])
    def test_paused_actions_stay_visible_and_manual_retry_reactivates(self):
        self.migrate()
        self.assertEqual(self.sql('observeFailedCount').fetchone()[0],1)
        self.assertEqual(self.sql('observeCount').fetchone()[0],2)
        self.sql('retryFailed')
        self.assertEqual(self.sql('observeFailedCount').fetchone()[0],0)
        self.assertEqual(self.sql('observeCount').fetchone()[0],2)
    def test_discard_paused_does_not_delete_mail_or_active_actions(self):
        self.migrate()
        self.sql('discardFailed')
        self.assertEqual(self.db.execute('SELECT subject FROM messages').fetchone()[0], 'Keep me')
        self.assertEqual(self.db.execute('SELECT action FROM pending_actions').fetchall(), [('READ',)])
    def test_successful_move_retargets_only_matching_queued_identity(self):
        self.migrate()
        self.db.execute("UPDATE pending_actions SET expectedRemoteId='Inbox|3|11' WHERE id=2")
        self.sql('retarget',key='m',old='Inbox|3|11',newRemoteId='Trash|8|4')
        self.assertEqual(self.db.execute('SELECT expectedRemoteId FROM pending_actions ORDER BY id').fetchall(),[(None,),('Trash|8|4',)])
    def test_remote_star_change_is_account_scoped(self):
        self.db.execute("INSERT INTO messages VALUES(2,'m2','b','Inbox|3|11','Other',0)")
        self.sql('setStarredByRemoteId',accountId='a',remoteId='Inbox|3|11',starred=1)
        self.assertEqual(self.db.execute('SELECT isStarred FROM messages ORDER BY id').fetchall(),[(1,),(0,)])
if __name__=='__main__': unittest.main()
