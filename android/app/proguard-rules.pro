# The native library finds these classes by name.
-keep class fr.acinq.secp256k1.** { *; }
-dontwarn org.slf4j.**
# Stack traces stay readable without shipping a mapping file.
-dontobfuscate
