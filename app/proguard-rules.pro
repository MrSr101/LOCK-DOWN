# LOCK Down: o R8 só tira o que não é usado; os nomes ficam iguais (erros mais fáceis de ler e nada
# que dependa de nomes, como JNI ou reflexão, se parte).
-dontobfuscate

# LiteRT (modelo da foto): a biblioteca nativa do Google Play chama estas classes pelo nome.
-keep class org.tensorflow.lite.** { *; }
-keep class com.google.android.gms.tflite.** { *; }

# Health Connect usa protobuf "lite" com reflexão.
-keep class androidx.health.platform.client.proto.** { *; }

-dontwarn org.tensorflow.lite.**
-dontwarn javax.annotation.**
-dontwarn org.checkerframework.**
-dontwarn com.google.errorprone.annotations.**
