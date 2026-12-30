# OkHttp / Okio consumer rules are bundled with the artifacts.
# BuildConfig, javax.crypto and org.json need no rules (framework / generated).
-dontwarn org.bouncycastle.**
-dontwarn org.conscrypt.**
-dontwarn org.openjsse.**
