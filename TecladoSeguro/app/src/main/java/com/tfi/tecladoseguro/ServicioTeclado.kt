package com.tfi.tecladoseguro

import android.content.Context
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.inputmethodservice.InputMethodService
import android.media.AudioManager
import android.text.InputType
import android.view.HapticFeedbackConstants
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.Button
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.PopupWindow
import android.widget.TextView

class ServicioTeclado : InputMethodService() {

    private lateinit var gestorPrivacidad: GestorPrivacidad
    private lateinit var gestorConfig: GestorConfiguracion
    private lateinit var barraAlertaDlp: TextView
    private lateinit var indicadorCapsLock: View
    private var isCaps = false
    private var isCapsLocked = false
    private var isNumericMode = false
    private lateinit var listaBotonesNumeros: List<Button>
    private lateinit var listaBotonesLetras: List<Button>
    private var palabraActual = StringBuilder()

    // Globito flotante para selección de tildes
    private var popupTildes: PopupWindow? = null

    // Guardamos solo el hash (Int) en lugar de un String inmutable para no retener texto pegado en el Heap
    private var ultimoHashTextoPegado = 0

    // Bandera para desactivar buffer y motor DLP en campos de contraseña
    private var esContrasenaActiva = false

    // Variable para detectar si el usuario cambió el tamaño en la app
    private var tamanoActualAplicado = ""

    // Bandera para mantener fija la alerta si hay una llamada sospechosa en curso
    private var alertaVishingActiva = false

    // Apps de acceso remoto (riesgo crítico en llamada)
    private val appsAccesoRemoto = setOf(
        "com.anydesk.anydeskandroid",
        "com.teamviewer.teamviewer.market.mobile",
        "com.teamviewer.quicksupport.market"
    )

    // Apps financieras y de pago legítimas (Whitelist cuando NO hay llamada en curso)
    private val appsFinancieras = setOf(
        "com.mercadopago.wallet",
        "com.mercadolibre",
        "com.playdigital.modo",
        "ar.com.bapro.cuentadni",
        "ar.com.bancar.uala",
        "com.brubank",
        "ar.com.bancogalicia.android",
        "ar.com.santander.rio.mbanking",
        "com.bbva.nxt_argentina",
        "com.macro.mobile",
        "ar.com.bna.plus",
        "com.naranjax.app",
        "com.personal.pay",
        "com.paypal.android.p2pmobile"
    )

    // Apps de mensajería y correo (riesgo de filtración de datos y Vishing)
    private val appsMensajeria = setOf(
        "com.whatsapp",
        "com.whatsapp.w4b",
        "org.telegram.messenger",
        "com.google.android.gm",
        "com.microsoft.office.outlook"
    )

    private val letrasQwerty = listOf(
        "q", "w", "e", "r", "t", "y", "u", "i", "o", "p",
        "a", "s", "d", "f", "g", "h", "j", "k", "l", "ñ",
        "z", "x", "c", "v", "b", "n", "m"
    )

    // Símbolos al tocar ?123 (los números quedan fijos en la fila superior)
    private val caracteresSimbolos = listOf(
        "@", "#", "$", "_", "&", "-", "+", "(", ")", "/",
        "*", "\"", "'", ":", ";", "!", "?", "¡", "¿", "%",
        "=", "\\", "<", ">", "[", "]", "~"
    )

    // Opciones de tildes para el globito flotante al mantener presionada una vocal
    private val mapaTildes = mapOf(
        "a" to listOf("á"),
        "e" to listOf("é"),
        "i" to listOf("í"),
        "o" to listOf("ó"),
        "u" to listOf("ú", "ü")
    )

    override fun onCreate() {
        super.onCreate()
        gestorPrivacidad = GestorPrivacidad(this)
        gestorConfig = GestorConfiguracion(this)
        tamanoActualAplicado = gestorConfig.obtenerTamanoTeclado()
    }

    // Limpia explícitamente los buffers en memoria
    private fun limpiarBuffersMemoria() {
        palabraActual.setLength(0)
        ultimoHashTextoPegado = 0
    }

    // Detecta si el campo de entrada actual es una contraseña (texto, web o PIN numérico)
    private fun esCampoContrasena(info: EditorInfo?): Boolean {
        val inputType = info?.inputType ?: return false
        val clase = inputType and InputType.TYPE_MASK_CLASS
        val variacion = inputType and InputType.TYPE_MASK_VARIATION

        val esTextoPass = clase == InputType.TYPE_CLASS_TEXT && (
                variacion == InputType.TYPE_TEXT_VARIATION_PASSWORD ||
                        variacion == InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD ||
                        variacion == InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
                )
        val esNumeroPass = clase == InputType.TYPE_CLASS_NUMBER &&
                variacion == InputType.TYPE_NUMBER_VARIATION_PASSWORD

        return esTextoPass || esNumeroPass
    }

    // Verifica si la app actual es una billetera, banco o app de pago legítima
    private fun esAppFinancieraLegitima(packageName: String?): Boolean {
        val pkg = packageName?.lowercase() ?: return false
        return appsFinancieras.contains(pkg) ||
                pkg.contains("banco") ||
                pkg.contains("bank") ||
                pkg.contains("wallet") ||
                pkg.contains("pay") ||
                pkg.contains("pago")
    }

    // Detecta llamadas telefónicas tradicionales y llamadas VoIP (WhatsApp, Telegram, Meet)
    private fun hayLlamadaEnCurso(): Boolean {
        val audioManager = getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return false
        return audioManager.mode == AudioManager.MODE_IN_CALL ||
                audioManager.mode == AudioManager.MODE_IN_COMMUNICATION
    }

    // Evalúa si el usuario está en llamada dentro de una app sensible
    private fun verificarRiesgoVishing(packageName: String?) {
        if (!::barraAlertaDlp.isInitialized) return

        val pkg = packageName?.lowercase() ?: ""
        if (hayLlamadaEnCurso() && pkg.isNotEmpty()) {
            val esAccesoRemoto = appsAccesoRemoto.contains(pkg) || pkg.contains("anydesk") || pkg.contains("teamviewer")
            val esAppSensible = esAppFinancieraLegitima(pkg) || appsMensajeria.contains(pkg)

            when {
                esAccesoRemoto -> {
                    alertaVishingActiva = true
                    barraAlertaDlp.setBackgroundColor(Color.parseColor("#B71C1C")) // Rojo oscuro crítico
                    barraAlertaDlp.text = "🚨 PELIGRO VISHING: No des acceso remoto en llamada"
                    barraAlertaDlp.visibility = View.VISIBLE
                    barraAlertaDlp.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                }
                esAppSensible -> {
                    alertaVishingActiva = true
                    barraAlertaDlp.setBackgroundColor(Color.parseColor("#E65100")) // Naranja preventivo
                    barraAlertaDlp.text = "⚠️ LLAMADA EN CURSO: No compartas claves ni códigos"
                    barraAlertaDlp.visibility = View.VISIBLE
                    barraAlertaDlp.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                }
                else -> {
                    alertaVishingActiva = false
                    barraAlertaDlp.visibility = View.GONE
                }
            }
        } else {
            alertaVishingActiva = false
            barraAlertaDlp.visibility = View.GONE
        }
    }

    // Muestra un globito flotante encima de la tecla con las vocales acentuadas
    private fun mostrarPopupTildes(botonAncla: Button, opciones: List<String>) {
        popupTildes?.dismiss()

        val density = resources.displayMetrics.density
        val padPx = (6 * density).toInt()
        val btnSizePx = (48 * density).toInt()

        val contenedor = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(padPx, padPx, padPx, padPx)
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#0A1929"))
                setStroke((2 * density).toInt(), Color.parseColor("#00E676"))
                cornerRadius = 12 * density
            }
        }

        for (opcion in opciones) {
            val textoOpcion = if (isCaps) opcion.uppercase() else opcion
            val btnOpcion = Button(this).apply {
                text = textoOpcion
                textSize = 22f
                setTextColor(Color.WHITE)
                setBackgroundColor(Color.TRANSPARENT)
                setPadding(0, 0, 0, 0)
                layoutParams = LinearLayout.LayoutParams(btnSizePx, btnSizePx)
                setOnClickListener {
                    performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                    currentInputConnection?.commitText(textoOpcion, 1)

                    if (!esContrasenaActiva) {
                        palabraActual.append(textoOpcion)
                        if (palabraActual.length > 150) {
                            palabraActual.delete(0, palabraActual.length - 150)
                        }
                        evaluarTextoEscrito(palabraActual.toString())
                    }

                    if (isCaps && !isCapsLocked) {
                        isCaps = false
                        actualizarTextosBotones()
                    }

                    popupTildes?.dismiss()
                }
            }
            contenedor.addView(btnOpcion)
        }

        contenedor.measure(
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
        )

        val popup = PopupWindow(
            contenedor,
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
            false
        ).apply {
            isOutsideTouchable = true
            elevation = 12 * density
        }

        val xOff = (botonAncla.width - contenedor.measuredWidth) / 2
        val yOff = -(botonAncla.height + contenedor.measuredHeight + (8 * density).toInt())
        popup.showAsDropDown(botonAncla, xOff, yOff)
        popupTildes = popup
    }

    // Este método se ejecuta cada vez que el teclado "aparece" en la pantalla
    override fun onStartInputView(info: EditorInfo?, restarting: Boolean) {
        super.onStartInputView(info, restarting)
        popupTildes?.dismiss()
        limpiarBuffersMemoria()
        esContrasenaActiva = esCampoContrasena(info)

        val nuevoTamano = gestorConfig.obtenerTamanoTeclado()
        if (nuevoTamano != tamanoActualAplicado) {
            tamanoActualAplicado = nuevoTamano
            setInputView(onCreateInputView())
        }

        verificarRiesgoVishing(info?.packageName)
    }

    // Limpieza inmediata de memoria al cerrar el teclado o perder foco
    override fun onFinishInputView(finishingInput: Boolean) {
        popupTildes?.dismiss()
        limpiarBuffersMemoria()
        esContrasenaActiva = false
        super.onFinishInputView(finishingInput)
    }

    // Limpieza adicional si se oculta la ventana del teclado o se bloquea la pantalla
    override fun onWindowHidden() {
        popupTildes?.dismiss()
        limpiarBuffersMemoria()
        esContrasenaActiva = false
        super.onWindowHidden()
    }

    // Resincroniza el buffer al mover el cursor/borrar y detecta texto pegado (ej. CBU o tarjeta)
    override fun onUpdateSelection(
        oldSelStart: Int,
        oldSelEnd: Int,
        newSelStart: Int,
        newSelEnd: Int,
        candidatesStart: Int,
        candidatesEnd: Int
    ) {
        super.onUpdateSelection(oldSelStart, oldSelEnd, newSelStart, newSelEnd, candidatesStart, candidatesEnd)

        if (esContrasenaActiva) return

        val textoAntes = currentInputConnection?.getTextBeforeCursor(100, 0)?.toString() ?: ""
        val textoDespues = currentInputConnection?.getTextAfterCursor(100, 0)?.toString() ?: ""
        val textoCompleto = textoAntes + textoDespues

        // Resincronizar palabraActual con el contenido real del campo si el cursor se movió o se borró texto
        palabraActual.setLength(0)
        palabraActual.append(textoCompleto.takeLast(150))

        val saltoCaracteres = newSelStart - oldSelStart
        if (saltoCaracteres > 1 && newSelStart == newSelEnd && oldSelStart >= 0) {
            val hashActual = textoCompleto.hashCode()
            if (textoCompleto.isNotBlank() && hashActual != ultimoHashTextoPegado) {
                ultimoHashTextoPegado = hashActual
                evaluarTextoEscrito(textoCompleto)
            }
        }
    }

    fun evaluarTextoEscrito(textoIngresado: String) {
        // Nunca evaluar ni retener contenido en campos de contraseña
        if (esContrasenaActiva) return

        // Si está operando en una app financiera legítima y NO hay llamada de Vishing, permitimos operar con normalidad
        val paqueteActual = currentInputEditorInfo?.packageName
        if (esAppFinancieraLegitima(paqueteActual) && !alertaVishingActiva) {
            return
        }

        if (textoIngresado.isNotBlank()) {
            val riesgoDetectado = gestorPrivacidad.procesarTexto(textoIngresado)

            if (riesgoDetectado != null) {
                // Bloqueo activo: borramos hacia izquierda Y derecha del cursor para evitar bypass por movimiento de cursor
                val esDatoSensible = riesgoDetectado.contains("CBU") ||
                        riesgoDetectado.contains("Tarjeta") ||
                        riesgoDetectado.contains("CVV/PIN")

                if (esDatoSensible) {
                    val antesLen = currentInputConnection?.getTextBeforeCursor(200, 0)?.length ?: textoIngresado.length
                    val despuesLen = currentInputConnection?.getTextAfterCursor(200, 0)?.length ?: 0
                    currentInputConnection?.deleteSurroundingText(antesLen, despuesLen)
                    ultimoHashTextoPegado = 0
                }

                barraAlertaDlp.setBackgroundColor(Color.parseColor("#D32F2F")) // Rojo alerta DLP
                barraAlertaDlp.text = "⚠️ BLOQUEADO: $riesgoDetectado SENSIBLE"
                barraAlertaDlp.visibility = View.VISIBLE

                barraAlertaDlp.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                palabraActual.setLength(0)

                android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({
                    if (alertaVishingActiva) {
                        verificarRiesgoVishing(currentInputEditorInfo?.packageName)
                    } else {
                        barraAlertaDlp.visibility = View.GONE
                    }
                }, 3000)
            }
        }
    }

    override fun onCreateInputView(): View {
        val vista = layoutInflater.inflate(R.layout.vista_teclado, null)

        barraAlertaDlp = vista.findViewById(R.id.barraAlertaDlp)
        indicadorCapsLock = vista.findViewById(R.id.indicadorCapsLock)

        // Fila 0: Números fijos superiores
        val botonesNumerosIds = listOf(
            R.id.btn1, R.id.btn2, R.id.btn3, R.id.btn4, R.id.btn5,
            R.id.btn6, R.id.btn7, R.id.btn8, R.id.btn9, R.id.btn0
        )
        listaBotonesNumeros = botonesNumerosIds.map { vista.findViewById<Button>(it) }

        for (botonNum in listaBotonesNumeros) {
            botonNum.setOnClickListener {
                popupTildes?.dismiss()
                botonNum.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                val numero = botonNum.text.toString()
                currentInputConnection?.commitText(numero, 1)

                if (!esContrasenaActiva) {
                    palabraActual.append(numero)
                    if (palabraActual.length > 150) {
                        palabraActual.delete(0, palabraActual.length - 150)
                    }
                    evaluarTextoEscrito(palabraActual.toString())
                }
            }
        }

        // Filas 1, 2 y 3: Letras / Símbolos
        val botonesLetrasIds = listOf(
            R.id.btnQ, R.id.btnW, R.id.btnE, R.id.btnR, R.id.btnT, R.id.btnY, R.id.btnU, R.id.btnI, R.id.btnO, R.id.btnP,
            R.id.btnA, R.id.btnS, R.id.btnD, R.id.btnF, R.id.btnG, R.id.btnH, R.id.btnJ, R.id.btnK, R.id.btnL, R.id.btnEnie,
            R.id.btnZ, R.id.btnX, R.id.btnC, R.id.btnV, R.id.btnB, R.id.btnN, R.id.btnM
        )

        listaBotonesLetras = botonesLetrasIds.map { vista.findViewById<Button>(it) }

        for (boton in listaBotonesLetras) {
            boton.setOnClickListener {
                popupTildes?.dismiss()
                boton.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)

                val textoAEscribir = boton.text.toString()
                currentInputConnection?.commitText(textoAEscribir, 1)

                if (!esContrasenaActiva) {
                    palabraActual.append(textoAEscribir)
                    if (palabraActual.length > 150) {
                        palabraActual.delete(0, palabraActual.length - 150)
                    }
                    evaluarTextoEscrito(palabraActual.toString())
                }

                if (!isNumericMode && isCaps && !isCapsLocked) {
                    isCaps = false
                    actualizarTextosBotones()
                }
            }

            // Pulsación larga en vocales: abre el globito flotante con las opciones con tilde
            boton.setOnLongClickListener {
                if (!isNumericMode) {
                    val letraBase = boton.text.toString().lowercase()
                    val opciones = mapaTildes[letraBase]
                    if (opciones != null) {
                        boton.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                        mostrarPopupTildes(boton, opciones)
                        return@setOnLongClickListener true
                    }
                }
                false
            }
        }

        actualizarTextosBotones()

        vista.findViewById<Button>(R.id.btnComa).setOnClickListener {
            popupTildes?.dismiss()
            it.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
            currentInputConnection?.commitText(",", 1)
            if (!esContrasenaActiva) {
                palabraActual.append(",")
                evaluarTextoEscrito(palabraActual.toString())
            }
        }

        vista.findViewById<Button>(R.id.btnPunto).setOnClickListener {
            popupTildes?.dismiss()
            it.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
            currentInputConnection?.commitText(".", 1)
            if (!esContrasenaActiva) {
                palabraActual.append(".")
                evaluarTextoEscrito(palabraActual.toString())
            }
        }

        vista.findViewById<Button>(R.id.btnEspacio).setOnClickListener {
            popupTildes?.dismiss()
            it.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
            currentInputConnection?.commitText(" ", 1)
            if (!esContrasenaActiva) {
                palabraActual.append(" ")
                if (palabraActual.length > 150) {
                    palabraActual.delete(0, palabraActual.length - 150)
                }
                evaluarTextoEscrito(palabraActual.toString())
            }
        }

        val btnBorrar = vista.findViewById<ImageButton>(R.id.btnBorrar)
        val handlerBorrado = android.os.Handler(android.os.Looper.getMainLooper())
        var borrando = false

        val accionBorrar = object : Runnable {
            override fun run() {
                if (borrando) {
                    currentInputConnection?.sendKeyEvent(android.view.KeyEvent(android.view.KeyEvent.ACTION_DOWN, android.view.KeyEvent.KEYCODE_DEL))
                    currentInputConnection?.sendKeyEvent(android.view.KeyEvent(android.view.KeyEvent.ACTION_UP, android.view.KeyEvent.KEYCODE_DEL))

                    if (palabraActual.isNotEmpty()) {
                        palabraActual.deleteCharAt(palabraActual.length - 1)
                    }
                    handlerBorrado.postDelayed(this, 100)
                }
            }
        }

        btnBorrar.setOnTouchListener { v, event ->
            when (event.action) {
                android.view.MotionEvent.ACTION_DOWN -> {
                    popupTildes?.dismiss()
                    v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                    borrando = true
                    handlerBorrado.post(accionBorrar)
                    true
                }
                android.view.MotionEvent.ACTION_UP, android.view.MotionEvent.ACTION_CANCEL -> {
                    borrando = false
                    handlerBorrado.removeCallbacks(accionBorrar)
                    true
                }
                else -> false
            }
        }

        val btnEnter = vista.findViewById<ImageButton>(R.id.btnEnter)
        btnEnter.setOnClickListener {
            popupTildes?.dismiss()
            it.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
            currentInputConnection?.sendKeyEvent(android.view.KeyEvent(android.view.KeyEvent.ACTION_DOWN, android.view.KeyEvent.KEYCODE_ENTER))
            currentInputConnection?.sendKeyEvent(android.view.KeyEvent(android.view.KeyEvent.ACTION_UP, android.view.KeyEvent.KEYCODE_ENTER))

            if (!esContrasenaActiva) {
                evaluarTextoEscrito(palabraActual.toString())
            }
            palabraActual.setLength(0)
        }

        val btnMayus = vista.findViewById<ImageButton>(R.id.btnMayus)
        btnMayus.setOnClickListener {
            popupTildes?.dismiss()
            it.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
            if (isCapsLocked) {
                isCapsLocked = false
                isCaps = false
            } else {
                isCaps = !isCaps
            }
            actualizarTextosBotones()
        }
        btnMayus.setOnLongClickListener {
            popupTildes?.dismiss()
            it.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
            isCapsLocked = true
            isCaps = true
            actualizarTextosBotones()
            true
        }

        val btnSimbolos = vista.findViewById<Button>(R.id.btnSimbolos)
        btnSimbolos.setOnClickListener {
            popupTildes?.dismiss()
            it.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
            isNumericMode = !isNumericMode
            btnSimbolos.text = if (isNumericMode) "ABC" else "?123"

            if (!isNumericMode) {
                isCaps = false
                isCapsLocked = false
            }
            actualizarTextosBotones()
        }

        aplicarTamanoDinamico(vista, btnBorrar, btnEnter, btnMayus, btnSimbolos)

        return vista
    }

    private fun aplicarTamanoDinamico(vista: View, btnBorrar: View, btnEnter: View, btnMayus: View, btnSimbolos: View) {
        val tamanoSeleccionado = gestorConfig.obtenerTamanoTeclado()

        val alturaDp = when (tamanoSeleccionado) {
            "Grande" -> 56f
            "Extra Grande" -> 68f
            else -> 44f // Normal
        }

        val tamanoFuenteSp = when (tamanoSeleccionado) {
            "Grande" -> 20f
            "Extra Grande" -> 24f
            else -> 16f // Normal
        }

        val alturaPx = (alturaDp * resources.displayMetrics.density).toInt()
        val alturaNumerosPx = ((alturaDp * 0.85f) * resources.displayMetrics.density).toInt()

        for (botonNum in listaBotonesNumeros) {
            botonNum.layoutParams = botonNum.layoutParams.apply {
                height = alturaNumerosPx
            }
            botonNum.textSize = tamanoFuenteSp - 1f
        }

        val todosLosBotones = listaBotonesLetras.toMutableList<View>()
        todosLosBotones.addAll(listOf(
            vista.findViewById<Button>(R.id.btnComa),
            vista.findViewById<Button>(R.id.btnPunto),
            vista.findViewById<Button>(R.id.btnEspacio),
            btnBorrar, btnEnter, btnMayus, btnSimbolos
        ))

        for (boton in todosLosBotones) {
            boton.layoutParams = boton.layoutParams.apply {
                height = alturaPx
            }
            if (boton is Button) {
                boton.textSize = tamanoFuenteSp
            }
        }
    }

    private fun actualizarTextosBotones() {
        for ((index, boton) in listaBotonesLetras.withIndex()) {
            if (isNumericMode) {
                boton.text = caracteresSimbolos[index]
            } else {
                val letra = letrasQwerty[index]
                boton.text = if (isCaps) letra.uppercase() else letra.lowercase()
            }
        }

        if (::indicadorCapsLock.isInitialized) {
            indicadorCapsLock.visibility = if (isCapsLocked && !isNumericMode) View.VISIBLE else View.GONE
        }
    }
}