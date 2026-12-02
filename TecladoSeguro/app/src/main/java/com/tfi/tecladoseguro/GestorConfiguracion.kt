package com.tfi.tecladoseguro

import android.content.Context
import android.content.SharedPreferences
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey

class GestorConfiguracion(context: Context) {

    companion object {
        private const val PREFS_LEGACY = "ConfiguracionTecladoTFI"
        private const val PREFS_CIFRADO = "ConfiguracionTecladoTFI_Seguro"
    }

    private val appContext = context.applicationContext

    // Clave maestra AES-256-GCM gestionada por Android Keystore
    private val masterKey: MasterKey = MasterKey.Builder(appContext)
        .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
        .build()

    // Preferencias cifradas: claves en AES256_SIV y valores en AES256_GCM
    private val prefs: SharedPreferences = EncryptedSharedPreferences.create(
        appContext,
        PREFS_CIFRADO,
        masterKey,
        EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
        EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
    )

    init {
        migrarYEliminarPrefsLegacy()
    }

    // Si existía el archivo XML anterior sin cifrar, migra los datos al cifrado y borra el viejo
    private fun migrarYEliminarPrefsLegacy() {
        val legacyPrefs = appContext.getSharedPreferences(PREFS_LEGACY, Context.MODE_PRIVATE)
        if (legacyPrefs.all.isNotEmpty()) {
            val editor = prefs.edit()
            val numPrincipal = legacyPrefs.getString("numero_principal", "") ?: ""
            val numRespaldo = legacyPrefs.getString("numero_respaldo", "") ?: ""
            val tamano = legacyPrefs.getString("tamano_teclado", "Normal") ?: "Normal"

            if (numPrincipal.isNotEmpty() && obtenerNumeroPrincipal().isEmpty()) {
                editor.putString("numero_principal", numPrincipal)
            }
            if (numRespaldo.isNotEmpty() && obtenerNumeroRespaldo().isEmpty()) {
                editor.putString("numero_respaldo", numRespaldo)
            }
            if (tamano != "Normal") {
                editor.putString("tamano_teclado", tamano)
            }
            editor.apply()

            // Limpia y elimina el archivo XML en texto plano del disco
            legacyPrefs.edit().clear().apply()
            appContext.deleteSharedPreferences(PREFS_LEGACY)
        }
    }

    // --- 1. CONTACTO PRINCIPAL ---
    fun guardarNumeroPrincipal(numero: String) {
        prefs.edit().putString("numero_principal", numero).apply()
    }

    fun obtenerNumeroPrincipal(): String {
        return prefs.getString("numero_principal", "") ?: ""
    }

    // --- 2. CONTACTO DE RESPALDO ---
    fun guardarNumeroRespaldo(numero: String) {
        prefs.edit().putString("numero_respaldo", numero).apply()
    }

    fun obtenerNumeroRespaldo(): String {
        return prefs.getString("numero_respaldo", "") ?: ""
    }

    // --- 3. TAMAÑO DEL TECLADO ---
    // Guardamos el tamaño, por defecto será "Normal" si el usuario aún no configuró nada
    fun guardarTamanoTeclado(tamano: String) {
        prefs.edit().putString("tamano_teclado", tamano).apply()
    }

    fun obtenerTamanoTeclado(): String {
        return prefs.getString("tamano_teclado", "Normal") ?: "Normal"
    }
}