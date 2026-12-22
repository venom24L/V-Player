package com.example

import android.app.Application
import dagger.hilt.android.HiltAndroidApp

/**
 * Application entry point initializing Hilt dependency injection across all V-Player modules.
 */
@HiltAndroidApp
class VPlayerApplication : Application()
