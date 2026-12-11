package local.boc.ledger

import android.test.AndroidTestCase

/** Open preserved emulator ledgers so external before/after logical dumps can compare the migration. */
@Suppress("DEPRECATION")
class UpgradeCurrentTest : AndroidTestCase() {
    fun testOpenExistingLedgersWithoutMutation() {
        for (name in listOf("ledger.db", "demo.db")) {
            LedgerDb(context, name).use { db ->
                assertEquals(LedgerDb.DB_VERSION, db.readableDatabase.version)
                assertTrue(db.categories().contains("餐饮"))
                assertTrue(db.categories(income = true).contains("工资"))
                db.all()
                db.links()
            }
        }
    }
}
