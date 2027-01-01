package com.zamotkin.extrahealthgarmin.omron.data

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase

/**
 * Room database for blood-pressure records (task tefal2garmin-4uy, epic
 * tefal2garmin-939). Version 2 (task tefal2garmin-app-redesign-v3-xlg.2)
 * adds [BloodPressureRecordEntity.sourceId] and widens the unique index to
 * (timestampEpochSec, userSlot, sourceId). Schema not exported — the schema
 * lives in code review, not in migration JSONs.
 *
 * Version 2 has NO migration path by product-owner decision (2026-10-25,
 * epic tefal2garmin-app-redesign-v3 R11): blood-pressure data is re-read
 * fresh from the sources, so legacy rows are not preserved — the database
 * builder falls back to a destructive migration instead. All Room
 * annotations stay on the entity/DAO/database; the repository depends only
 * on the [BloodPressureDao] interface, so nothing downstream needs Android
 * to compile or test.
 */
@Database(
    entities = [BloodPressureRecordEntity::class],
    version = 2,
    exportSchema = false
)
abstract class BloodPressureDatabase : RoomDatabase() {

    /** The single DAO of this database. */
    abstract fun dao(): BloodPressureDao

    companion object {
        /**
         * Database file name (databases/ dir). Wiring must use this constant so
         * the backup-exclusion rules (res/xml/backup_rules.xml,
         * res/xml/data_extraction_rules.xml — task tefal2garmin-lnm) match the
         * actual file: medical rows stay out of cloud backup by design.
         */
        const val DATABASE_NAME = "blood_pressure.db"

        /** The one Room database of the app, memoized process-wide. */
        @Volatile
        private var instance: BloodPressureDatabase? = null

        /**
         * The memoized database accessor (task tefal2garmin-szf; previously
         * MeasurementsViewModelFactory.database): one SQLite connection must
         * serve every caller — the Measurements tab, the MainViewModel's BP
         * gateway, the Settings/devices wiring and the SyncWorker's BLE BP
         * phase — so every construction site reaches the database through
         * here. Living in omron/data (next to the schema it owns) rather
         * than a UI factory means the worker and the health wiring do not
         * import UI classes for it. The [MeasurementsViewModelFactory]
         * .database() pattern: @Volatile + double-checked, and the memo
         * holds the APPLICATION context, never an Activity.
         */
        fun get(context: Context): BloodPressureDatabase =
            instance ?: synchronized(this) {
                instance ?: Room.databaseBuilder(
                    context.applicationContext,
                    BloodPressureDatabase::class.java,
                    DATABASE_NAME
                )
                    // Schema v2 (task tefal2garmin-app-redesign-v3-xlg.2) has
                    // no migration path by product-owner decision: BP data is
                    // re-read from sources, legacy rows are not preserved.
                    .fallbackToDestructiveMigration(dropAllTables = false)
                    .build().also { instance = it }
            }
    }
}
