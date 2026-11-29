# Paho MQTT laadt netwerkmodules en logging via reflectie/ServiceLoader.
-keep class org.eclipse.paho.client.mqttv3.** { *; }
-dontwarn org.eclipse.paho.client.mqttv3.**
-dontwarn javax.net.ssl.**
# Leesbare stacktraces in het logboek.
-keepattributes SourceFile,LineNumberTable
# Tink (via security-crypto) verwijst naar annotaties die niet meegeleverd worden.
-dontwarn com.google.errorprone.annotations.**
-dontwarn javax.annotation.**
