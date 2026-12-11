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
 * PigluReader customization: pre-trusts the Keiyoushi extension repository so a fresh install
 * has sources available without the user having to add a repo manually. Runs on every launch
 * (fresh installs only run ALWAYS migrations) but only inserts when no repo is configured yet,
 * so a repo the user deliberately removes doesn't come back.
 */
@Inject
@ContributesIntoSet(AppScope::class)
class SeedDefaultExtensionRepoMigration(
    private val repository: ExtensionStoreRepository,
) : Migration {
    override val version: Float = Migration.ALWAYS

    override suspend fun invoke(migrationContext: MigrationContext): Boolean = withContext(Dispatchers.IO) {
        if (repository.getAll().isNotEmpty()) return@withContext true

        repository.insert(KEIYOUSHI_INDEX_URL)
            .onFailure {
                logcat(LogPriority.ERROR, it) { "Failed to seed default extension repo" }
            }
        return@withContext true
    }

    companion object {
        private const val KEIYOUSHI_INDEX_URL = "https://raw.githubusercontent.com/keiyoushi/extensions/repo/index.pb"
    }
}
