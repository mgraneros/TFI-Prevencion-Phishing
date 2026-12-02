# Proteger estructura básica de Room Database en builds ofuscados
-keep class * extends androidx.room.RoomDatabase
-dontwarn androidx.room.paging.**

# Eliminar logs de depuración en producción (release)
-assumenosideeffects class android.util.Log {
    public static boolean isLoggable(java.lang.String, int);
    public static int v(...);
    public static int d(...);
    public static int i(...);
}

# Evita error de R8 por anotaciones opcionales en librerías de cifrado
-dontwarn javax.annotation.**

# Protege SQLCipher frente a la ofuscación en release
-keep class net.sqlcipher.** { *; }
-keep class net.sqlcipher.database.** { *; }