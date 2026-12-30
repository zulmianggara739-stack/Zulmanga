package mihon.core.migration.migrations

import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoSet
import dev.zacsweers.metro.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import logcat.LogPriority
import mihon.core.migration.Migration
import mihon.core.migration.MigrationContext
import mihon.domain.extension.repository.ExtensionStoreRepository
import tachiyomi.core.common.util.system.logcat

/**
 * ZulManga fork: seed the Zulmeo Extensions store (NSFW-only filtered mirror of Keiyoushi, Apache-2.0, synced daily) so extensions are
 * available inside the app on first launch without pasting a link.
 *
 * Runs on every launch (Migration.ALWAYS, which is also the only kind that
 * runs on a fresh install) but only inserts when the store is missing, so
 * refreshed store metadata is never overwritten. If the user removes the
 * store it is re-seeded on next launch: it is a built-in store.
 */
@Inject
@ContributesIntoSet(AppScope::class)
class SeedKeiyoushiStoreMigration(
    private val repository: ExtensionStoreRepository,
) : Migration {
    override val version: Float = Migration.ALWAYS

    override suspend fun invoke(migrationContext: MigrationContext): Boolean = withContext(Dispatchers.IO) {
        try {
            val existing = repository.getAll()
            val ours = existing.firstOrNull { it.indexUrl == ZULMANGA_INDEX_URL }
            if (ours != null && ours.name != STORE_NAME) {
                // Store renamed to Zulmeo Extensions: update the existing
                // entry in place instead of seeding a duplicate.
                repository.upsert(ours.copy(name = STORE_NAME))
            }
            if (ours == null) {
                // Prefer fetching the real store metadata (name, signing key);
                // fall back to a placeholder row when offline. The placeholder
                // still lists extensions, and refreshAll() later replaces it
                // with the real metadata.
                val inserted = repository.insert(ZULMANGA_INDEX_URL)
                if (inserted.isFailure) {
                    repository.insertFromPreference(
                        indexUrl = ZULMANGA_INDEX_URL,
                        name = STORE_NAME,
                    )
                }
            }
        } catch (e: Exception) {
            logcat(LogPriority.ERROR, e) { "Error seeding Zulmeo Extensions store" }
        }
        return@withContext true
    }

    companion object {
        const val STORE_NAME = "Zulmeo Extensions"
        const val ZULMANGA_INDEX_URL = "https://raw.githubusercontent.com/zulmianggara739-stack/Zulmanga/main/store/index.json"
    }
}
