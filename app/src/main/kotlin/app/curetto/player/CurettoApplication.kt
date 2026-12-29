package app.curetto.player

import android.app.Activity
import android.app.Application
import android.os.Bundle
import androidx.hilt.work.HiltWorkerFactory
import androidx.work.Configuration
import app.curetto.player.core.designsystem.image.CurettoImageLoader
import app.curetto.player.core.model.SafTreeUriProvider
import app.curetto.player.core.scanner.ScanBootstrap
import dagger.hilt.android.HiltAndroidApp
import javax.inject.Inject

@HiltAndroidApp
class CurettoApplication :
    Application(),
    Configuration.Provider {
    @Inject lateinit var workerFactory: HiltWorkerFactory

    @Inject lateinit var scanBootstrap: ScanBootstrap

    @Inject lateinit var safTreeUriProvider: SafTreeUriProvider

    override val workManagerConfiguration: Configuration
        get() = Configuration.Builder()
            .setWorkerFactory(workerFactory)
            .build()

    override fun onCreate() {
        super.onCreate()
        // Coil must be configured before the first image request is issued.
        CurettoImageLoader.install(this, safTreeUriProvider)
        scanBootstrap.start()
        registerActivityLifecycleCallbacks(
            object : ActivityLifecycleCallbacks {
                private var startedActivities = 0

                override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) =
                    Unit

                override fun onActivityStarted(activity: Activity) {
                    if (startedActivities == 0) {
                        scanBootstrap.onForegroundChanged(true)
                    }
                    startedActivities += 1
                }

                override fun onActivityResumed(activity: Activity) = Unit

                override fun onActivityPaused(activity: Activity) = Unit

                override fun onActivityStopped(activity: Activity) {
                    val wasForeground = startedActivities > 0
                    startedActivities = (startedActivities - 1).coerceAtLeast(0)
                    if (wasForeground && startedActivities == 0) {
                        scanBootstrap.onForegroundChanged(false)
                    }
                }

                override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) =
                    Unit

                override fun onActivityDestroyed(activity: Activity) = Unit
            }
        )
    }
}
