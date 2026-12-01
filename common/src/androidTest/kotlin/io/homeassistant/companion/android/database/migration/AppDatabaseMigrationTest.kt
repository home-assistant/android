package io.homeassistant.companion.android.database.migration

import android.content.Context
import androidx.room3.migration.Migration
import androidx.room3.testing.MigrationTestHelper
import androidx.sqlite.SQLiteConnection
import androidx.sqlite.driver.AndroidSQLiteDriver
import androidx.sqlite.execSQL
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.homeassistant.companion.android.database.AppDatabase
import io.homeassistant.companion.android.database.DATABASE_VERSION
import java.io.File
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Migration tests for [AppDatabase].
 *
 * These tests verify that database migrations correctly transform the schema
 * and preserve existing data.
 *
 * @see <a href="https://developer.android.com/training/data-storage/room/migrating-db-versions">Room Migration Testing</a>
 */

@RunWith(AndroidJUnit4::class)
class AppDatabaseMigrationTest {
    private val context: Context = ApplicationProvider.getApplicationContext()

    private val helperDbFile: File = context.getDatabasePath("migration-test")

    @get:Rule
    val helper = MigrationTestHelper(
        instrumentation = InstrumentationRegistry.getInstrumentation(),
        file = helperDbFile,
        driver = AndroidSQLiteDriver(),
        databaseClass = AppDatabase::class,
    )

    private val directDbFile: File = context.getDatabasePath("migration-direct-test")

    @After
    fun deleteDbs() {
        helperDbFile.deleteDb()
        directDbFile.deleteDb()
    }

    private fun File.deleteDb() {
        listOf("", "-wal", "-shm", "-journal").forEach { File(path + it).delete() }
    }

    /** Opens a fresh driver connection on a real (non-helper) database file. */
    private fun openDirectDb(): SQLiteConnection {
        directDbFile.deleteDb()
        directDbFile.parentFile?.mkdirs()
        return AndroidSQLiteDriver().open(directDbFile.path)
    }

    private fun migration(startVersion: Int): Migration =
        migrationPath(context).first { it.startVersion == startVersion }

    @Test
    fun migrateFromVersion24ToLatest() = runTest {
        helper.createDatabase(24).close()
        helper.runMigrationsAndValidate(DATABASE_VERSION, migrationPath(context).toList()).close()
    }

    @Test
    fun thermostatMigration56to58PreservesExistingTiles() = runTest {
        assertThermostatMigration(56)
    }

    @Test
    fun thermostatMigration57to58PreservesExistingTiles() = runTest {
        assertThermostatMigration(57)
    }

    private suspend fun assertThermostatMigration(startVersion: Int) {
        helper.createDatabase(startVersion).use { connection ->
            connection.execSQL(
                "INSERT INTO thermostat_tiles (id, entity_id, refresh_interval, " +
                    "target_temperature, show_entity_name) " +
                    "VALUES (8, 'climate.test', 600, 21.5, 0)",
            )
            if (startVersion == 57) {
                connection.execSQL(
                    "UPDATE thermostat_tiles SET show_power_button = 0, presumed_power_on = 1, " +
                        "presumed_power_at = 123456789, target_temperature_at = 987654321 WHERE id = 8",
                )
            }
        }
        helper.runMigrationsAndValidate(DATABASE_VERSION, migrationPath(context).toList()).use { connection ->
            connection.prepare(
                "SELECT entity_id, refresh_interval, target_temperature, show_entity_name, layout_style, " +
                    "show_secondary_buttons, secondary_step, temperature_unit, " +
                    "show_hvac_modes, show_fan_control, show_activity, show_power_button, presumed_power_on, presumed_power_at, target_temperature_at FROM thermostat_tiles WHERE id = 8",
            ).use {
                assertTrue(it.step())
                assertEquals("climate.test", it.getText(0))
                assertEquals(600, it.getInt(1))
                assertEquals(21.5, it.getDouble(2), 0.0)
                assertEquals(0, it.getInt(3))
                assertEquals("classic", it.getText(4))
                assertEquals(0, it.getInt(5))
                assertEquals(3, it.getInt(6))
                assertEquals("default", it.getText(7))
                assertEquals(1, it.getInt(8))
                assertEquals(0, it.getInt(9))
                assertEquals(1, it.getInt(10))
                if (startVersion == 57) {
                    assertEquals(0, it.getInt(11))
                    assertEquals(1, it.getInt(12))
                    assertEquals(123456789L, it.getLong(13))
                    assertEquals(987654321L, it.getLong(14))
                } else {
                    for (column in 11..14) {
                        assertTrue(it.isNull(column))
                    }
                }
            }
        }
    }

    @Test
    fun migration5to6_restructuresStaticWidgetAndKeepsData() = runTest {
        val connection = openDirectDb()
        connection.use { connection ->
            connection.execSQL(
                "CREATE TABLE `static_widget` (`id` INTEGER NOT NULL, `entity_id` TEXT NOT NULL, " +
                    "`attribute_id` TEXT, `label` TEXT, `text_size` FLOAT NOT NULL DEFAULT '30', " +
                    "`separator` TEXT NOT NULL DEFAULT ' ', PRIMARY KEY(`id`))",
            )
            connection.execSQL(
                "INSERT INTO `static_widget` (`id`,`entity_id`,`attribute_id`,`label`,`text_size`,`separator`) " +
                    "VALUES (1,'light.kitchen','brightness','Kitchen',24.0,' - ')",
            )

            migration(5).migrate(connection)

            connection.prepare(
                "SELECT `entity_id`,`attribute_ids`,`label`,`state_separator`,`attribute_separator` " +
                    "FROM `static_widget` WHERE `id` = 1",
            ).use {
                assertTrue(it.step())
                assertEquals("light.kitchen", it.getText(0))
                assertEquals("brightness", it.getText(1)) // attribute_id copied into attribute_ids
                assertEquals("Kitchen", it.getText(2))
                assertEquals(" - ", it.getText(3)) // separator copied into state_separator
                assertEquals(" ", it.getText(4)) // attribute_separator defaulted
            }
        }
    }

    @Test
    fun migration16to17_renamesEverySettingAndKeepsAllRows() = runTest {
        val connection = openDirectDb()
        connection.use { connection ->
            connection.execSQL(
                "CREATE TABLE `sensor_settings` (`sensor_id` TEXT NOT NULL, `name` TEXT NOT NULL, " +
                    "`value` TEXT NOT NULL, `value_type` TEXT NOT NULL DEFAULT 'string', " +
                    "`enabled` INTEGER NOT NULL DEFAULT '1', PRIMARY KEY(`sensor_id`, `name`))",
            )
            // Every row must be migrated and renamed; the original bug skipped the first one.
            connection.execSQL(
                "INSERT INTO `sensor_settings` VALUES ('next_alarm','Allow List','a','string',1)",
            )
            connection.execSQL(
                "INSERT INTO `sensor_settings` VALUES ('geocoded_location','Minimum Accuracy','50','string',1)",
            )

            migration(16).migrate(connection)

            val names = buildList {
                connection.prepare("SELECT `sensor_id`,`name` FROM `sensor_settings` ORDER BY `sensor_id`").use {
                    while (it.step()) add(it.getText(0) to it.getText(1))
                }
            }
            assertEquals(
                listOf(
                    "geocoded_location" to "geocode_minimum_accuracy",
                    "next_alarm" to "nextalarm_allow_list",
                ),
                names,
            )
        }
    }

    @Test
    fun migration55to56_enabledSensorWithoutStoredSetting_storesContentsOn() = runTest {
        assertEquals(
            listOf("true", "toggle", "1", ""),
            contentsSettingAfterMigration55to56(sensorEnabled = true, storedValue = null),
        )
    }

    @Test
    fun migration55to56_enabledSensorWithStoredSetting_keepsStoredValue() = runTest {
        assertEquals(
            listOf("false", "toggle", "1", ""),
            contentsSettingAfterMigration55to56(sensorEnabled = true, storedValue = "false"),
        )
    }

    @Test
    fun migration55to56_sensorNotEnabled_storesNothing() = runTest {
        assertNull(contentsSettingAfterMigration55to56(sensorEnabled = false, storedValue = null))
    }

    /**
     * Runs the 55 to 56 migration on a database holding the active notification count sensor, the
     * contents setting when [storedValue] is set, and an unrelated enabled sensor.
     *
     * @return the `value`, `value_type`, `enabled` and `entries` of the stored contents setting, `null`
     * when there is none
     */
    private suspend fun contentsSettingAfterMigration55to56(
        sensorEnabled: Boolean,
        storedValue: String?,
    ): List<String>? {
        helper.createDatabase(55).use { connection ->
            connection.execSQL(
                "INSERT INTO `sensors` (`id`,`server_id`,`enabled`,`state`,`state_type`,`type`,`icon`,`name`) " +
                    "VALUES ('last_notification',0,1,'','','','','')," +
                    "('active_notification_count',0,${if (sensorEnabled) 1 else 0},'','','','','')",
            )
            if (storedValue != null) {
                connection.execSQL(
                    "INSERT INTO `sensor_settings` VALUES ('active_notification_count'," +
                        "'active_notification_count_content_attrs','$storedValue','toggle',1,'')",
                )
            }
        }

        return helper.runMigrationsAndValidate(56, migrationPath(context).toList()).use { connection ->
            connection.prepare(
                "SELECT `value`,`value_type`,`enabled`,`entries` FROM `sensor_settings` " +
                    "WHERE `sensor_id` = 'active_notification_count' " +
                    "AND `name` = 'active_notification_count_content_attrs'",
            ).use {
                if (it.step()) {
                    listOf(it.getText(0), it.getText(1), it.getLong(2).toString(), it.getText(3))
                } else {
                    null
                }
            }
        }
    }

    // Note: Migration40to41 maps stored icon ids to MDI names via `mdi_id_map.json`, which is an
    // :app asset not present in the :common instrumentation context, so its icon-mapping-with-data
    // path cannot be exercised here. The migration still runs (with empty widget/tile tables) as
    // part of [migrateFromVersion24ToLatest], which validates its structure end to end.
}
