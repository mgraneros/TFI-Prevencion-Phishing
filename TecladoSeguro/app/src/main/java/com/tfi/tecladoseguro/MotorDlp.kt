package com.tfi.tecladoseguro

import java.text.Normalizer
import java.util.Locale

object MotorDlp {

    // 1. Buscador maestro de bloques numéricos (Soporta espacios, guiones, puntos y barras; clases disjuntas anti-ReDoS)
    private val REGEX_BLOQUE_NUMEROS = Regex("(?<!\\d)(?:\\d[\\s.\\-/]*){3,}(?!\\d)")

    // Contempla conectores como "de tarjeta" y CAPTURA SOLO LOS NÚMEROS (Grupo 1)
    private val REGEX_CVV_PIN_CONTEXTO = Regex("(?i)(?:codigo|cvv|cve|pin|clave|tarjeta)\\s*(?:de\\s*tarjeta\\s*)?[:\\-]?\\s*(?:es\\s*)?(\\d{3,5})\\b")

    private val REGEX_VENCIMIENTO = Regex("\\b(0[1-9]|1[0-2])[-/]([0-9]{2}|[0-9]{4})\\b")

    private val REGEX_DIACRITICOS = Regex("\\p{InCombiningDiacriticalMarks}+")

    // Lista normalizada en minúsculas y sin tildes (cubre variantes acentuadas como "suspensión" o "transferí")
    private val PALABRAS_CLAVE_PHISHING = listOf(
        "urgente", "bloqueo", "soporte", "transferi",
        "validar", "cuenta", "suspension", "suspendida", "asesor", "fraude"
    )

    // Elimina tildes/diacríticos y convierte a minúsculas de forma segura
    private fun normalizarSinTildes(texto: String): String {
        val descompuesto = Normalizer.normalize(texto, Normalizer.Form.NFD)
        return REGEX_DIACRITICOS.replace(descompuesto, "").lowercase(Locale.ROOT)
    }

    // 2. Filtro Matemático (Algoritmo de Luhn)
    private fun validarLuhn(numeroLimpio: String): Boolean {
        val digitos = numeroLimpio.filter { it.isDigit() }.map { it.digitToInt() }
        if (digitos.size !in 13..19) return false

        var sumaTotal = 0
        val digitosReversos = digitos.reversed()

        for ((i, digito) in digitosReversos.withIndex()) {
            var valor = digito
            if (i % 2 == 1) {
                valor *= 2
                if (valor > 9) valor -= 9
            }
            sumaTotal += valor
        }
        return sumaTotal % 10 == 0
    }

    // 3. MOTOR DLP ORQUESTADOR
    fun escanearTexto(texto: String): Map<String, List<String>> {
        val textoNormalizado = normalizarSinTildes(texto)

        val cbusDetectados = mutableListOf<String>()
        val tarjetasValidas = mutableListOf<String>()
        val dnisDetectados = mutableListOf<String>()

        // Extrae EXCLUSIVAMENTE los números limpios (ej: "1234" en lugar de "tarjeta 1234")
        val cvvsPotenciales = REGEX_CVV_PIN_CONTEXTO.findAll(textoNormalizado)
            .mapNotNull { it.groups[1]?.value }
            .toMutableList()

        val bloquesEncontrados = REGEX_BLOQUE_NUMEROS.findAll(texto)

        for (bloque in bloquesEncontrados) {
            val numerosPuros = bloque.value.filter { it.isDigit() }

            when (numerosPuros.length) {
                22 -> cbusDetectados.add(numerosPuros)
                in 13..19 -> {
                    if (validarLuhn(numerosPuros)) {
                        tarjetasValidas.add(numerosPuros)
                    }
                }
                7, 8 -> dnisDetectados.add(numerosPuros)
            }
        }

        return mapOf(
            "cbu_detectados" to cbusDetectados,
            "tarjetas_validas" to tarjetasValidas,
            "dni_detectados" to dnisDetectados,
            "cvv_potenciales" to cvvsPotenciales,
            "vencimientos_detectados" to REGEX_VENCIMIENTO.findAll(texto).map { it.value }.toList(),
            "palabras_sospechosas" to PALABRAS_CLAVE_PHISHING.filter { textoNormalizado.contains(it) }
        )
    }
}