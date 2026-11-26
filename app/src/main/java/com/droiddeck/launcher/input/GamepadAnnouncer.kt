package com.droiddeck.launcher.input

import android.app.Activity
import android.hardware.input.InputManager
import android.os.Handler
import android.os.Looper
import android.view.InputDevice
import com.droiddeck.launcher.R
import com.droiddeck.launcher.a11y.A11yCues

/**
 * Future Magic Deck (0.1-test3): speaks the name of a game controller when it is paired/connected or
 * disconnected, so a blind user knows a controller is ready without sighted help. This is the
 * accessibility layer on top of DroidDeck's existing controller passthrough (PadBridge / Steam Input,
 * RumbleComponent, the Guide/QAM chord in PadState+PadBridge); it changes none of that routing.
 *
 * Install it from an Activity's onStart and remove it in onStop. Controllers already connected when it
 * installs are remembered silently, so only genuine connect/disconnect events are announced.
 */
class GamepadAnnouncer(private val activity: Activity) : InputManager.InputDeviceListener {
    private val handler = Handler(Looper.getMainLooper())
    private val names = HashMap<Int, String>()
    private var manager: InputManager? = null

    private fun isGamepad(device: InputDevice?): Boolean {
        if (device == null || device.isVirtual) return false
        val s = device.sources
        return (s and InputDevice.SOURCE_GAMEPAD == InputDevice.SOURCE_GAMEPAD) ||
            (s and InputDevice.SOURCE_JOYSTICK == InputDevice.SOURCE_JOYSTICK)
    }

    private fun label(device: InputDevice): String =
        device.name?.trim()?.takeIf { it.isNotEmpty() } ?: activity.getString(R.string.controller_generic)

    fun install() {
        val mgr = activity.getSystemService(InputManager::class.java) ?: return
        manager = mgr
        // Remember controllers that are already connected, without announcing them.
        for (id in mgr.inputDeviceIds) {
            val device = mgr.getInputDevice(id)
            if (isGamepad(device)) names[id] = label(device!!)
        }
        mgr.registerInputDeviceListener(this, handler)
    }

    fun remove() {
        manager?.unregisterInputDeviceListener(this)
        manager = null
        names.clear()
    }

    private fun announce(text: CharSequence) = A11yCues.announce(activity.window?.decorView, text)

    override fun onInputDeviceAdded(deviceId: Int) {
        val device = manager?.getInputDevice(deviceId) ?: return
        if (!isGamepad(device)) return
        val name = label(device)
        names[deviceId] = name
        announce(activity.getString(R.string.controller_connected, name))
    }

    override fun onInputDeviceRemoved(deviceId: Int) {
        val name = names.remove(deviceId) ?: return  // only announce devices we tracked as controllers
        announce(activity.getString(R.string.controller_disconnected, name))
    }

    override fun onInputDeviceChanged(deviceId: Int) {
        val device = manager?.getInputDevice(deviceId) ?: return
        if (isGamepad(device)) names[deviceId] = label(device) else names.remove(deviceId)
    }
}
