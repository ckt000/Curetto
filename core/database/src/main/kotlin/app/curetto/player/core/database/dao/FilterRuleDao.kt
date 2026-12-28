package app.curetto.player.core.database.dao

import androidx.room3.Dao
import androidx.room3.Query
import androidx.room3.Upsert
import app.curetto.player.core.database.entity.FilterRuleEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface FilterRuleDao {
    @Query("SELECT * FROM filter_rules ORDER BY id ASC")
    fun observeRules(): Flow<List<FilterRuleEntity>>

    @Query("SELECT * FROM filter_rules ORDER BY id ASC")
    suspend fun getRules(): List<FilterRuleEntity>

    @Query("SELECT * FROM filter_rules WHERE id = :id LIMIT 1")
    suspend fun getRule(id: Long): FilterRuleEntity?

    /**
     * Inserts the rule when no row carries its primary key and updates the existing row otherwise.
     *
     * `OnConflictStrategy.REPLACE` deletes the conflicting row and inserts a new one, which fires
     * delete triggers and `ON DELETE CASCADE` children; `@Upsert` keeps the row and its rowid.
     * Returns the `rowid` of a newly inserted row and `-1` when an existing row was updated.
     */
    @Upsert
    suspend fun upsert(rule: FilterRuleEntity): Long

    @Query("UPDATE filter_rules SET isEnabled = :enabled WHERE id = :id")
    suspend fun setEnabled(id: Long, enabled: Boolean)

    @Query("DELETE FROM filter_rules WHERE id = :id")
    suspend fun deleteRule(id: Long)
}
