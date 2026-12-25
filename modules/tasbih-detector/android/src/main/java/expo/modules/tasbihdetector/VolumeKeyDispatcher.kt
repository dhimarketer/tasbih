package expo.modules.tasbihdetector

import android.view.KeyEvent

/**
 * Activity-level hardware volume key interceptor. MainActivity forwards
 * dispatchKeyEvent here; when enabled during an active session, Volume Up
 * emits +1 and Volume Down emits -1 via onHardwareAdjust and consumes the key.
 */
object VolumeKeyDispatcher {
  @Volatile
  var enabled: Boolean = false

  @Volatile
  var onAdjust: ((delta: Int) -> Unit)? = null

  @Volatile
  var activeSession: Boolean = false

  fun dispatchKeyEvent(event: KeyEvent): Boolean {
    if (!enabled || !activeSession) return false
    if (event.action != KeyEvent.ACTION_DOWN) return false
    val delta = when (event.keyCode) {
      KeyEvent.KEYCODE_VOLUME_UP -> 1
      KeyEvent.KEYCODE_VOLUME_DOWN -> -1
      else -> return false
    }
    if (event.repeatCount > 0) return true // consume held repeats
    onAdjust?.invoke(delta)
    return true
  }
}
