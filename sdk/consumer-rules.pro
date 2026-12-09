# The SDK is debug-only and reflects on Compose/framework classes at runtime,
# so nothing it uses needs to survive shrinking. Keep the opt-in entry points only.
-keep class com.curseyoubuild.sdk.CurseYouBuild { public *; }
-keep class com.curseyoubuild.sdk.CybPairingActivity { public *; }
-keep class com.curseyoubuild.sdk.CybLog { public *; }
-keep class com.curseyoubuild.sdk.CybNetwork { public *; }
-keep class com.curseyoubuild.sdk.CybCheck { public *; }
-keep class com.curseyoubuild.sdk.CybConfig { public *; }
-keep class com.curseyoubuild.sdk.internal.CybInitProvider { public *; }
