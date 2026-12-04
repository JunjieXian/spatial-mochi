package com.sprixel.spatialpet.platform

import android.app.Application
import com.pico.spatial.ui.foundation.dsl.launch
import com.sprixel.spatialpet.mainApp

class SpatialApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        launch(::mainApp)
    }
}
