package com.tfi.tecladoseguro

import android.content.Context
import android.util.Base64
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import net.sqlcipher.database.SQLiteDatabase
import net.sqlcipher.database.SupportFactory
import java.security.SecureRandom

@Database(entities = [LogFraude::class], version = 1, exportSchema = false)
abstract class AppDatabase : RoomDatabase() {

    abstract fun logFraudeDao(): LogFraudeDao

    companion object {
        private const val DB_NAME = "teclado_seguro_db"
        private const val KEY_PREFS = "TecladoSeguro_DB_Keystore"
        private const val KEY_PASSPHRASE = "db_passphrase"
        private const val KEY_LEGACY_WIPED = "db_legacy_wiped"

        @Volatile
        private var INSTANCE: AppDatabase? = null

        fun getDatabase(context: Context): AppDatabase {
            return INSTANCE ?: synchronized(this) {
                val appContext = context.applicationContext
                val passphrase = obtenerOCrearClaveCifrada(appContext)
                val factory = SupportFactory(passphrase)

                val instance = Room.databaseBuilder(
                    appContext,
                    AppDatabase::class.java,
                    DB_NAME
                )
                    .openHelperFactory(factory)
                    .build()

                INSTANCE = instance
                instance
            }
        }

        private fun obtenerOCrearClaveCifrada(context: Context): ByteArray {
            val masterKey = MasterKey.Builder(context)
                .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
                .build()

            val prefs = EncryptedSharedPreferences.create(
                context,
                KEY_PREFS,
                masterKey,
                EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
                EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
            )

            // Si existía una BD sin cifrar de versiones previas, se elimina una sola vez
            if (!prefs.getBoolean(KEY_LEGACY_WIPED, false)) {
                context.deleteDatabase(DB_NAME)
                prefs.edit().putBoolean(KEY_LEGACY_WIPED, true).apply()
            }

            var claveGuardada = prefs.getString(KEY_PASSPHRASE, null)
            if (claveGuardada == null) {
                val randomBytes = ByteArray(32)
                SecureRandom().nextBytes(randomBytes)
                claveGuardada = Base64.encodeToString(randomBytes, Base64.NO_WRAP)
                prefs.edit().putString(KEY_PASSPHRASE, claveGuardada).apply()
            }

            return SQLiteDatabase.getBytes(claveGuardada.toCharArray())
        }
    }
}