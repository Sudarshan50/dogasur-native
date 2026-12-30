package com.anonymous.bleunlock

import android.app.Application
import com.anonymous.bleunlock.di.AppContainer

class DogasurApp : Application() {

    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)
    }
}
