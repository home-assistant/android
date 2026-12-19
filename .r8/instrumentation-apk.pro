# R8 rules for the instrumentation test APK of a release build made with -PtestBuildType=release.

# Optional integrations of LeakCanary and Hilt testing that the test APK does not ship.
-dontwarn android.support.v4.app.Fragment
-dontwarn android.support.v4.app.FragmentActivity
-dontwarn android.support.v4.app.FragmentManager
-dontwarn android.support.v4.app.FragmentManager$FragmentLifecycleCallbacks
-dontwarn androidx.work.multiprocess.RemoteListenableWorker
-dontwarn com.google.auto.value.AutoValue
