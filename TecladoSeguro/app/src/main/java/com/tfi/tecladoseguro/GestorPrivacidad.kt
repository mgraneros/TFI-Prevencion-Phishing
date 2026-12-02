package com.tfi.tecladoseguro

import android.Manifest
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.os.Build
import android.telephony.SmsManager
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicBoolean

class GestorPrivacidad(private val context: Context) {

    companion object {
        // Control de frecuencia (rate limiting): máximo 1 SMS cada 5 minutos por tipo de riesgo
        private const val COOLDOWN_SMS_MS = 5 * 60 * 1000L
        // Timeout máximo de espera para desregistrar el BroadcastReceiver si no hay señal / Modo Avión
        private const val RECEIVER_TIMEOUT_MS = 30_000L
    }

    private val dao = AppDatabase.getDatabase(context).logFraudeDao()
    private val scope = CoroutineScope(Dispatchers.IO)

    // Instanciamos nuestro motor de configuración
    private val gestorConfig = GestorConfiguracion(context)

    // Registro de último envío por tipo de riesgo para evitar SMS Flooding
    private val ultimoEnvioPorTipo = mutableMapOf<String, Long>()

    fun procesarTexto(texto: String): String? {
        val resultados = MotorDlp.escanearTexto(texto)

        val tarjetas = resultados["tarjetas_validas"] ?: emptyList()
        val cbus = resultados["cbu_detectados"] ?: emptyList()
        val phishing = resultados["palabras_sospechosas"] ?: emptyList()
        val cvvs = resultados["cvv_potenciales"] ?: emptyList()

        if (tarjetas.isNotEmpty() || cbus.isNotEmpty() || phishing.isNotEmpty() || cvvs.isNotEmpty()) {
            val tipoRiesgo = determinarTipoRiesgo(tarjetas, cbus, phishing, cvvs)
            val nivelRiesgo = if (phishing.isNotEmpty() && (tarjetas.isNotEmpty() || cbus.isNotEmpty() || cvvs.isNotEmpty())) "Crítico" else "Alto"

            // Disparamos el SMS respetando el cooldown de 5 minutos por tipo de riesgo
            enviarAlertaSms(tipoRiesgo)

            // Minimización estricta: nunca persistimos el texto escrito por el usuario en Room
            val resumenSeguro = "[CONTENIDO OMITIDO POR PRIVACIDAD - $tipoRiesgo]"

            scope.launch {
                try {
                    val log = LogFraude(
                        timestamp = System.currentTimeMillis(),
                        tipoDatoDetectado = tipoRiesgo,
                        textoOfuscado = resumenSeguro,
                        nivelRiesgo = nivelRiesgo
                    )
                    dao.insertarLog(log)
                } catch (_: Exception) {
                    // Silencioso en producción para evitar exposición de trazas en logcat
                }
            }
            return tipoRiesgo
        }
        return null
    }

    private fun enviarAlertaSms(tipoRiesgo: String) {
        try {
            // Verificamos permisos antes de actuar
            if (ContextCompat.checkSelfPermission(context, Manifest.permission.SEND_SMS) != PackageManager.PERMISSION_GRANTED) {
                return
            }

            // Limpiamos los números por si el usuario dejó un espacio en blanco sin querer al escribirlos
            val numeroPrincipal = gestorConfig.obtenerNumeroPrincipal().replace("\\s".toRegex(), "")
            val numeroRespaldo = gestorConfig.obtenerNumeroRespaldo().replace("\\s".toRegex(), "")

            val numerosDestino = mutableListOf<String>()
            if (numeroPrincipal.isNotEmpty()) numerosDestino.add(numeroPrincipal)
            if (numeroRespaldo.isNotEmpty()) numerosDestino.add(numeroRespaldo)

            if (numerosDestino.isEmpty()) return

            // Control de frecuencia (rate limiting) sincronizado: máx. 1 SMS cada 5 minutos por tipo de riesgo
            val ahora = System.currentTimeMillis()
            synchronized(ultimoEnvioPorTipo) {
                val ultimoEnvio = ultimoEnvioPorTipo[tipoRiesgo] ?: 0L
                if (ahora - ultimoEnvio < COOLDOWN_SMS_MS) {
                    return
                }
                ultimoEnvioPorTipo[tipoRiesgo] = ahora
            }

            // API vigente (Android 12+ / API 31+) en reemplazo de SmsManager.getDefault()
            val smsManager = context.getSystemService(SmsManager::class.java) ?: return

            // Texto sin tildes ni caracteres especiales para no romper el límite GSM de 160 caracteres
            // Nunca incluye el dato sensible ingresado, únicamente la categoría de riesgo
            val mensaje = "Teclado Seguro: La aplicacion detecto riesgo ($tipoRiesgo). Llame al usuario urgente."

            for (numero in numerosDestino) {
                val sentAccion = "${context.packageName}.SMS_SENT_$numero"
                val intent = Intent(sentAccion).apply {
                    setPackage(context.packageName)
                }

                // Intent inmutable requerido por políticas de seguridad recientes de Android
                val sentIntent = android.app.PendingIntent.getBroadcast(
                    context,
                    numero.hashCode(),
                    intent,
                    android.app.PendingIntent.FLAG_IMMUTABLE or android.app.PendingIntent.FLAG_UPDATE_CURRENT
                )

                val desregistrado = AtomicBoolean(false)

                val receiver = object : BroadcastReceiver() {
                    override fun onReceive(ctx: Context, intent: Intent) {
                        if (desregistrado.compareAndSet(false, true)) {
                            try {
                                ctx.unregisterReceiver(this)
                            } catch (_: IllegalArgumentException) {
                                // Ya fue desregistrado por timeout
                            }
                        }
                    }
                }

                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    context.registerReceiver(receiver, IntentFilter(sentAccion), Context.RECEIVER_NOT_EXPORTED)
                } else {
                    context.registerReceiver(receiver, IntentFilter(sentAccion))
                }

                // Salvaguarda anti-fuga: si no hay señal o está en Modo Avión, desregistra tras 30s
                scope.launch {
                    delay(RECEIVER_TIMEOUT_MS)
                    if (desregistrado.compareAndSet(false, true)) {
                        try {
                            context.unregisterReceiver(receiver)
                        } catch (_: IllegalArgumentException) {
                            // Ya fue desregistrado en onReceive
                        }
                    }
                }

                // Disparo de la red celular
                smsManager.sendTextMessage(numero, null, mensaje, sentIntent, null)
            }

        } catch (_: Exception) {
            // Evitamos que un fallo de red celular crashee el teclado
        }
    }

    private fun determinarTipoRiesgo(tarjetas: List<String>, cbus: List<String>, phishing: List<String>, cvvs: List<String>): String {
        val tipos = mutableListOf<String>()
        if (tarjetas.isNotEmpty()) tipos.add("Tarjeta")
        if (cbus.isNotEmpty()) tipos.add("CBU")
        if (cvvs.isNotEmpty()) tipos.add("CVV/PIN")
        if (phishing.isNotEmpty()) tipos.add("Ingenieria Social")
        return tipos.joinToString(" + ")
    }
}