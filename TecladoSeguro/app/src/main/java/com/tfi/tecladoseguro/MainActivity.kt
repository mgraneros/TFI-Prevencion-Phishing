package com.tfi.tecladoseguro

import android.Manifest
import android.app.Dialog
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.os.Bundle
import android.provider.Settings
import android.util.Patterns
import android.view.View
import android.view.Window
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.EditText
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat

class MainActivity : AppCompatActivity() {

    private lateinit var gestorConfig: GestorConfiguracion
    private val CODIGO_PERMISO_SMS = 100
    private var estaAutenticado = false

    // Variables para la Tarjeta de Estado del Teclado
    private lateinit var tvEstadoTeclado: TextView
    private lateinit var btnActivarTeclado: Button
    private lateinit var vistaRaiz: View

    private val REGEX_TELEFONO_ESTRICTA = Regex("^\\+?[0-9\\s\\-()]{7,20}$")

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        vistaRaiz = findViewById(android.R.id.content)
        // Ocultamos la interfaz hasta superar el control de acceso local
        vistaRaiz.visibility = View.INVISIBLE

        // 1. Inicializamos nuestro motor de configuración
        gestorConfig = GestorConfiguracion(this)

        // 2. Vincular los elementos visuales
        tvEstadoTeclado = findViewById(R.id.tvEstadoTeclado)
        btnActivarTeclado = findViewById(R.id.btnActivarTeclado)
        val etNumeroPrincipal = findViewById<EditText>(R.id.etNumeroPrincipal)
        val etNumeroRespaldo = findViewById<EditText>(R.id.etNumeroRespaldo)
        val rgTamanoTeclado = findViewById<RadioGroup>(R.id.rgTamanoTeclado)
        val rbNormal = findViewById<RadioButton>(R.id.rbNormal)
        val rbGrande = findViewById<RadioButton>(R.id.rbGrande)
        val rbExtraGrande = findViewById<RadioButton>(R.id.rbExtraGrande)
        val btnGuardar = findViewById<Button>(R.id.btnGuardar)

        // 3. Cargar configuración guardada
        etNumeroPrincipal.setText(gestorConfig.obtenerNumeroPrincipal())
        etNumeroRespaldo.setText(gestorConfig.obtenerNumeroRespaldo())

        when (gestorConfig.obtenerTamanoTeclado()) {
            "Grande" -> rbGrande.isChecked = true
            "Extra Grande" -> rbExtraGrande.isChecked = true
            else -> rbNormal.isChecked = true
        }

        // 4. Acción del Botón Inteligente de Activación
        btnActivarTeclado.setOnClickListener {
            manejarFlujoActivacionTeclado()
        }

        // 5. Acción del Botón Guardar Configuración (con validación estricta de teléfonos)
        btnGuardar.setOnClickListener {
            val numeroPrincipal = etNumeroPrincipal.text.toString().trim()
            val numeroRespaldo = etNumeroRespaldo.text.toString().trim()

            if (numeroPrincipal.isEmpty()) {
                etNumeroPrincipal.error = "Debe ingresar un número principal para las alertas"
                return@setOnClickListener
            }

            if (!esTelefonoValido(numeroPrincipal)) {
                etNumeroPrincipal.error = "Ingrese un número de teléfono válido (7 a 15 dígitos, sin letras)"
                return@setOnClickListener
            }

            if (numeroRespaldo.isNotEmpty() && !esTelefonoValido(numeroRespaldo)) {
                etNumeroRespaldo.error = "Ingrese un número de respaldo válido (7 a 15 dígitos, sin letras)"
                return@setOnClickListener
            }

            val tamanoSeleccionado = when (rgTamanoTeclado.checkedRadioButtonId) {
                R.id.rbGrande -> "Grande"
                R.id.rbExtraGrande -> "Extra Grande"
                else -> "Normal"
            }

            gestorConfig.guardarNumeroPrincipal(numeroPrincipal)
            gestorConfig.guardarNumeroRespaldo(numeroRespaldo)
            gestorConfig.guardarTamanoTeclado(tamanoSeleccionado)

            com.google.android.material.snackbar.Snackbar.make(
                vistaRaiz,
                "✅ Configuración guardada exitosamente",
                com.google.android.material.snackbar.Snackbar.LENGTH_LONG
            )
                .setBackgroundTint(Color.parseColor("#2E7D32"))
                .setTextColor(Color.WHITE)
                .show()
        }

        // 6. Control de acceso local antes de mostrar configuración y permisos
        solicitarAutenticacionLocal()
    }

    // --- CONTROL DE ACCESO LOCAL (BIOMÉTRICO / PIN DEL DISPOSITIVO) ---

    private fun solicitarAutenticacionLocal() {
        val autenticadores = BiometricManager.Authenticators.BIOMETRIC_WEAK or
                BiometricManager.Authenticators.DEVICE_CREDENTIAL

        val biometricManager = BiometricManager.from(this)
        if (biometricManager.canAuthenticate(autenticadores) != BiometricManager.BIOMETRIC_SUCCESS) {
            // Si el dispositivo no tiene bloqueo de pantalla configurado, habilitamos el acceso
            desbloquearInterfaz()
            return
        }

        val executor = ContextCompat.getMainExecutor(this)
        val biometricPrompt = BiometricPrompt(
            this,
            executor,
            object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                    super.onAuthenticationSucceeded(result)
                    desbloquearInterfaz()
                }

                override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                    super.onAuthenticationError(errorCode, errString)
                    // Si el usuario cancela o falla la autenticación, cerramos la configuración
                    finish()
                }
            }
        )

        val promptInfo = BiometricPrompt.PromptInfo.Builder()
            .setTitle("Acceso a Teclado Seguro")
            .setSubtitle("Autentíquese para ver o modificar los contactos de emergencia")
            .setAllowedAuthenticators(autenticadores)
            .build()

        biometricPrompt.authenticate(promptInfo)
    }

    private fun desbloquearInterfaz() {
        estaAutenticado = true
        vistaRaiz.visibility = View.VISIBLE
        verificarPrivacidadYPermisos()
        actualizarEstadoVisualTeclado()
    }

    // --- VALIDACIÓN ESTRICTA DE NÚMEROS TELEFÓNICOS ---

    private fun esTelefonoValido(numero: String): Boolean {
        if (!REGEX_TELEFONO_ESTRICTA.matches(numero)) return false
        if (!Patterns.PHONE.matcher(numero).matches()) return false
        val cantidadDigitos = numero.count { it.isDigit() }
        return cantidadDigitos in 7..15
    }

    // Se ejecuta cada vez que el usuario vuelve a la app desde otra pantalla
    override fun onResume() {
        super.onResume()
        if (estaAutenticado) {
            actualizarEstadoVisualTeclado()
        }
    }

    // Se ejecuta cada vez que la app pierde o recupera el foco de la pantalla
    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus && estaAutenticado) {
            actualizarEstadoVisualTeclado()
        }
    }

    // --- FUNCIONES DEL ESTADO DEL TECLADO ---

    private fun actualizarEstadoVisualTeclado() {
        val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
        val miPaquete = packageName
        var estaHabilitado = false

        // 1. Verificamos si el usuario ya habilitó el teclado en los ajustes
        for (teclado in imm.enabledInputMethodList) {
            if (teclado.packageName == miPaquete) {
                estaHabilitado = true
                break
            }
        }

        // 2. Verificamos si actualmente es el teclado predeterminado (seleccionado)
        val tecladoPredeterminado = Settings.Secure.getString(contentResolver, Settings.Secure.DEFAULT_INPUT_METHOD)
        val estaSeleccionado = tecladoPredeterminado?.contains(miPaquete) == true

        // 3. Actualizamos los colores y textos según el estado
        if (estaSeleccionado) {
            tvEstadoTeclado.text = "✅ Teclado Seguro está ACTIVO"
            tvEstadoTeclado.setTextColor(Color.parseColor("#00E676"))
            btnActivarTeclado.text = "TECLADO CONFIGURADO"
            btnActivarTeclado.backgroundTintList = ColorStateList.valueOf(Color.parseColor("#2A3B52"))
            btnActivarTeclado.setTextColor(Color.parseColor("#8AA2B9"))
            btnActivarTeclado.isEnabled = false
        } else if (estaHabilitado) {
            tvEstadoTeclado.text = "⚠️ Teclado habilitado, falta seleccionar"
            tvEstadoTeclado.setTextColor(Color.parseColor("#FFCA28"))
            btnActivarTeclado.text = "2. SELECCIONAR TECLADO"
            btnActivarTeclado.backgroundTintList = ColorStateList.valueOf(Color.parseColor("#00E676"))
            btnActivarTeclado.setTextColor(Color.parseColor("#06111C"))
            btnActivarTeclado.isEnabled = true
        } else {
            tvEstadoTeclado.text = "⚠️ El teclado no está activado"
            tvEstadoTeclado.setTextColor(Color.parseColor("#FF5252"))
            btnActivarTeclado.text = "1. HABILITAR TECLADO"
            btnActivarTeclado.backgroundTintList = ColorStateList.valueOf(Color.parseColor("#00E676"))
            btnActivarTeclado.setTextColor(Color.parseColor("#06111C"))
            btnActivarTeclado.isEnabled = true
        }
    }

    private fun manejarFlujoActivacionTeclado() {
        val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
        val miPaquete = packageName
        var estaHabilitado = false

        for (teclado in imm.enabledInputMethodList) {
            if (teclado.packageName == miPaquete) {
                estaHabilitado = true
                break
            }
        }

        if (!estaHabilitado) {
            val intent = Intent(Settings.ACTION_INPUT_METHOD_SETTINGS)
            startActivity(intent)
        } else {
            imm.showInputMethodPicker()
        }
    }

    // --- FUNCIONES DE CUMPLIMIENTO NORMATIVO ---

    private fun verificarPrivacidadYPermisos() {
        val prefs = getSharedPreferences("TecladoSeguroPrefs", Context.MODE_PRIVATE)
        val privacidadAceptada = prefs.getBoolean("privacidad_aceptada", false)

        if (!privacidadAceptada) {
            mostrarDialogoPrivacidad()
        } else {
            verificarPermisoSMS()
        }
    }

    private fun mostrarDialogoPrivacidad() {
        val dialogo = Dialog(this)
        dialogo.requestWindowFeature(Window.FEATURE_NO_TITLE)
        dialogo.setContentView(R.layout.dialogo_privacidad)
        dialogo.setCancelable(false)
        dialogo.window?.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))

        val btnAceptar = dialogo.findViewById<Button>(R.id.btnAceptar)
        val btnRechazar = dialogo.findViewById<Button>(R.id.btnRechazar)

        btnAceptar.setOnClickListener {
            val prefs = getSharedPreferences("TecladoSeguroPrefs", Context.MODE_PRIVATE)
            prefs.edit().putBoolean("privacidad_aceptada", true).apply()

            dialogo.dismiss()
            verificarPermisoSMS()
        }

        btnRechazar.setOnClickListener {
            dialogo.dismiss()
            finish()
        }

        val anchoPantalla = (resources.displayMetrics.widthPixels * 0.90).toInt()
        dialogo.window?.setLayout(anchoPantalla, android.view.ViewGroup.LayoutParams.WRAP_CONTENT)

        dialogo.show()
    }

    private fun verificarPermisoSMS() {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.SEND_SMS) != PackageManager.PERMISSION_GRANTED) {
            ActivityCompat.requestPermissions(this, arrayOf(Manifest.permission.SEND_SMS), CODIGO_PERMISO_SMS)
        }
    }
}