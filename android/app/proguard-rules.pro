# The native library finds these classes by name.
-keep class fr.acinq.secp256k1.** { *; }
-dontwarn org.slf4j.**
# Stack traces stay readable without shipping a mapping file.
-dontobfuscate
# Unused code is removed, but the rest stays as it was compiled. R8's optimizer gives slightly different results
# from one run to the next, and then nobody could check that a download matches the source.
-dontoptimize
