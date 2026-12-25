package com.fanqie.media.data
import android.content.Context
import androidx.room.*
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
@Database(
    entities = [SourceEntity::class, ProbeLogEntity::class, CandidateCacheEntity::class, HistoryEntity::class, FavoriteEntity::class, MediaMetaEntity::class, MediaSourceItemEntity::class, MangaShelfEntity::class, MangaProgressEntity::class, MangaHistoryEntity::class,],
    version = 3, exportSchema = false)
abstract class FanqieDatabase : RoomDatabase() {
    abstract fun sourceDao(): SourceDao
    abstract fun probeLogDao(): ProbeLogDao
    abstract fun candidateCacheDao(): CandidateCacheDao
    abstract fun historyDao(): HistoryDao
    abstract fun favoriteDao(): FavoriteDao
    abstract fun mediaMetaDao(): MediaMetaDao
    abstract fun mediaSourceItemDao(): MediaSourceItemDao
    abstract fun mangaShelfDao(): MangaShelfDao
    abstract fun mangaProgressDao(): MangaProgressDao
    abstract fun mangaHistoryDao(): MangaHistoryDao
    companion object {
        const val NAME = "fanqie.db"
        private val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `media_meta` (" + "`stable_key` TEXT NOT NULL, " + "`merge_key` TEXT NOT NULL, " + "`title` TEXT NOT NULL, " +
                        "`year` INTEGER, " + "`media_type` TEXT NOT NULL, " + "`cover` TEXT, " + "`rating` REAL, " + "`region` TEXT, " +
                        "`genres_json` TEXT NOT NULL, " + "`intro` TEXT, " + "`actors_json` TEXT NOT NULL, " + "`director` TEXT, " + "`douban_id` TEXT, " +
                        "`meta_source` TEXT NOT NULL, " + "`updated_at` INTEGER NOT NULL, " + "`stale` INTEGER NOT NULL DEFAULT 0, " + "PRIMARY KEY(`stable_key`))",)
                db.execSQL("CREATE INDEX IF NOT EXISTS `idx_media_meta_type_updated` " + "ON `media_meta` (`media_type`, `updated_at`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `idx_media_meta_merge` " + "ON `media_meta` (`merge_key`)")
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `media_source_item` (" + "`stable_key` TEXT NOT NULL, " + "`source_id` TEXT NOT NULL, " +
                        "`line_name` TEXT NOT NULL, " + "`vod_id` TEXT NOT NULL, " + "`play_url_json` TEXT NOT NULL, " + "`episode_count` INTEGER NOT NULL, " +
                        "`skipped_segments` INTEGER NOT NULL, " + "`remarks` TEXT, " + "`fetched_at` INTEGER NOT NULL, " + "`ttl_ms` INTEGER NOT NULL, " +
                        "PRIMARY KEY(`stable_key`, `source_id`, `line_name`))",)
            }
        }
        private val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `manga_shelf` (" + "`source_id` TEXT NOT NULL, " + "`path` TEXT NOT NULL, " + "`title` TEXT NOT NULL, " +
                        "`cover` TEXT, " + "`author` TEXT, " + "`status` TEXT, " + "`added_at` INTEGER NOT NULL, " + "`last_chapter_index` INTEGER NOT NULL, " +
                        "`last_chapter_title` TEXT, " + "`last_page_index` INTEGER NOT NULL, " + "`last_read_at` INTEGER NOT NULL, " +
                        "PRIMARY KEY(`source_id`, `path`))",)
                db.execSQL("CREATE INDEX IF NOT EXISTS `idx_manga_shelf_read` ON `manga_shelf` (`last_read_at`)")
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `manga_progress` (" + "`source_id` TEXT NOT NULL, " + "`manga_path` TEXT NOT NULL, " +
                        "`chapter_path` TEXT NOT NULL, " + "`chapter_index` INTEGER NOT NULL, " + "`page_index` INTEGER NOT NULL, " +
                        "`page_count` INTEGER NOT NULL, " + "`read` INTEGER NOT NULL, " + "`updated_at` INTEGER NOT NULL, " +
                        "PRIMARY KEY(`source_id`, `manga_path`, `chapter_path`))",)
                db.execSQL("CREATE INDEX IF NOT EXISTS `idx_manga_progress_manga` " + "ON `manga_progress` (`source_id`, `manga_path`)")
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `manga_history` (" + "`source_id` TEXT NOT NULL, " + "`manga_path` TEXT NOT NULL, " + "`title` TEXT NOT NULL, " +
                        "`cover` TEXT, " + "`chapter_path` TEXT NOT NULL, " + "`chapter_index` INTEGER NOT NULL, " + "`chapter_title` TEXT, " +
                        "`page_index` INTEGER NOT NULL, " + "`read_at` INTEGER NOT NULL, " + "PRIMARY KEY(`source_id`, `manga_path`))",)
            }
        }
        fun build(context: Context): FanqieDatabase = Room.databaseBuilder(context, FanqieDatabase::class.java, NAME).addMigrations(MIGRATION_1_2, MIGRATION_2_3)
                .setJournalMode(JournalMode.WRITE_AHEAD_LOGGING).addCallback(object : Callback() {
                    override fun onOpen(db: SupportSQLiteDatabase) {
                        db.query("PRAGMA busy_timeout = 5000").use { it.moveToFirst() }
                    }
                }).build()
    }
}
