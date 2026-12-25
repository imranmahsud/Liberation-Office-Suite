package com.liberation.office

import android.app.Application
import com.liberation.office.core.SampleSuiteSeeder

class LiberationApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        SampleSuiteSeeder.ensureSeeded(this)
    }
}
