-keep class io.github.stashboy.aa.pwned.** { *; }

# Keep the AA SDK host interface so AaDisplayActivity.goHome() can call CarActivityHost.finish()
# (located reflectively by type) to return Android Auto to its native launcher.
-keep interface com.google.android.gms.car.CarActivityHost { *; }
-keep interface com.google.android.gms.car.CarActivityHost$HostedCarActivity { *; }

# Keep the bundled car SDK intact. Android Auto's SDK implementation (loaded at runtime from
# Android Auto) resolves these classes and members by name through AAPwned's class loader, and
# android.support.car.Car loads CarServiceLoaderGms with Class.forName. Renaming or stripping
# them breaks Car.createCar / CarFirstPartyManager in release builds (Auto Open, Home, phone).
# Rules from sangas's AAPwned fork (GPL-3.0).
-keep class android.support.car.** { *; }
-keep class com.google.android.apps.auto.sdk.** { *; }
-keep class com.google.android.gms.car.** { *; }