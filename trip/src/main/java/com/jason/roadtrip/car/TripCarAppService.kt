package com.jason.roadtrip.car

import android.annotation.SuppressLint
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import androidx.car.app.CarAppService
import androidx.car.app.Screen
import androidx.car.app.Session
import androidx.car.app.hardware.CarHardwareManager
import androidx.car.app.hardware.common.CarValue
import androidx.car.app.hardware.common.OnCarDataAvailableListener
import androidx.car.app.hardware.info.EnergyLevel
import androidx.car.app.validation.HostValidator
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import com.jason.roadtrip.TripEngine

class TripCarAppService : CarAppService() {
    // Sideloaded personal app: accept any Android Auto host.
    @SuppressLint("PrivateResource")
    override fun createHostValidator(): HostValidator = HostValidator.ALLOW_ALL_HOSTS_VALIDATOR

    override fun onCreateSession(): Session = TripSession()
}

class TripSession : Session() {
    override fun onCreateScreen(intent: Intent): Screen {
        TripEngine.init(carContext)
        listenForFuel()
        runCatching { lifecycle.addObserver(CarNav(carContext)) }
        return MapScreen(carContext).also { map = it }
    }

    private var map: MapScreen? = null

    /** Day turned to night, or back. */
    override fun onCarConfigurationChanged(newConfiguration: Configuration) {
        map?.redrawSoon()
    }

    /** Uses the truck's own fuel level if Sync shares it. Without it, fuel is estimated from distance. */
    private fun listenForFuel() {
        if (carContext.carAppApiLevel < 3 ||
            carContext.checkSelfPermission("com.google.android.gms.permission.CAR_FUEL") != PackageManager.PERMISSION_GRANTED
        ) return
        val info = runCatching { carContext.getCarService(CarHardwareManager::class.java).carInfo }.getOrNull() ?: return
        val l = OnCarDataAvailableListener<EnergyLevel> { e ->
            val v = e.fuelPercent
            if (v.status == CarValue.STATUS_SUCCESS) v.value?.let { TripEngine.truckFuel(it.toDouble()) }
        }
        lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onStart(owner: LifecycleOwner) {
                runCatching { info.addEnergyLevelListener(carContext.mainExecutor, l) }
            }

            override fun onStop(owner: LifecycleOwner) {
                runCatching { info.removeEnergyLevelListener(l) }
            }
        })
    }
}
