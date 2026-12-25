package expo.modules.tasbihdetector.feedback

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaPlayer
import android.os.Build
import android.os.Bundle
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.speech.tts.TextToSpeech
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Milestone feedback: bundled chime, Android TTS voice, haptic, or silent.
 * Requests transient-may-duck audio focus and notifies [beforePlay] so the
 * fusion engine can mute audio matching for the duration (+350 ms) BEFORE any
 * sound is produced, preventing self-counting.
 */
class MilestoneAnnouncer(private val context: Context) {
  private var tts: TextToSpeech? = null
  private var ttsReady = false
  private var pendingSpeak: Pair<String, Bundle>? = null

  fun announce(
    type: String,
    text: String? = null,
    beforePlay: (muteDurationMs: Long) -> Unit = {},
  ) {
    val durationMs = estimateDurationMs(type, text)
    // Always mute the microphone matcher first (self-chime / self-TTS immunity).
    beforePlay(durationMs + 350L)

    when (type) {
      "chime" -> playChime(durationMs)
      "voice" -> speak(text ?: "33")
      "haptic" -> vibrate()
      "silent" -> Unit
      else -> Unit
    }
  }

  fun estimateDurationMs(type: String, text: String?): Long = when (type) {
    "chime" -> 400L
    "voice" -> {
      val t = text ?: "33"
      maxOf(1200L, 500L + t.length * 90L)
    }
    "haptic" -> 250L
    else -> 0L
  }

  fun release() {
    runCatching { tts?.stop() }
    runCatching { tts?.shutdown() }
    tts = null
    ttsReady = false
    pendingSpeak = null
  }

  private fun playChime(durationMs: Long) {
    val resId = context.resources.getIdentifier("milestone_chime", "raw", context.packageName)
    if (resId == 0) {
      // Fallback: tiny synthesized beep via ToneGenerator is not needed; stay quiet.
      return
    }
    val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    val focusRequest = requestFocus(audioManager, AudioAttributes.USAGE_ASSISTANCE_SONIFICATION)
    runCatching {
      val player = MediaPlayer.create(context, resId)
      if (player != null) {
        player.setOnCompletionListener { mp ->
          runCatching { mp.release() }
          abandonFocus(audioManager, focusRequest)
        }
        player.start()
      } else {
        abandonFocus(audioManager, focusRequest)
      }
    }.onFailure {
      abandonFocus(audioManager, focusRequest)
    }
  }

  private fun speak(text: String) {
    val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    val focusRequest = requestFocus(audioManager, AudioAttributes.USAGE_ASSISTANT)

    val bundle = Bundle().apply {
      putInt(TextToSpeech.Engine.KEY_PARAM_STREAM, android.media.AudioManager.STREAM_MUSIC)
      putFloat(TextToSpeech.Engine.KEY_PARAM_VOLUME, 1.0f)
    }

    val ready = ttsReady && tts != null
    if (ready) {
      tts!!.speak(text, TextToSpeech.QUEUE_FLUSH, bundle, "tasbih-milestone")
      // Abandon focus after an estimated TTS duration.
      android.os.Handler(android.os.Looper.getMainLooper()).postDelayed(
        { abandonFocus(audioManager, focusRequest) },
        estimateDurationMs("voice", text),
      )
      return
    }

    pendingSpeak = text to bundle
    val engine = TextToSpeech(context) { status ->
      if (status == TextToSpeech.SUCCESS) {
        ttsReady = true
        val pending = pendingSpeak
        pendingSpeak = null
        runCatching {
          tts?.language = Locale.US
          if (pending != null) {
            tts?.speak(pending.first, TextToSpeech.QUEUE_FLUSH, pending.second, "tasbih-milestone")
          }
        }
      }
    }
    tts = engine
    // Fallback focus release if TTS engine never initializes.
    android.os.Handler(android.os.Looper.getMainLooper()).postDelayed(
      { abandonFocus(audioManager, focusRequest) },
      3_000L,
    )
  }

  private fun vibrate() {
    val vibrator: Vibrator? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
      val manager = context.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager
      manager?.defaultVibrator
    } else {
      @Suppress("DEPRECATION")
      context.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
    }
    runCatching {
      if (vibrator != null && vibrator.hasVibrator()) {
        vibrator.vibrate(VibrationEffect.createOneShot(140L, VibrationEffect.DEFAULT_AMPLITUDE))
      }
    }
  }

  private fun requestFocus(audioManager: AudioManager, usage: Int): AudioFocusRequest {
    val attrs = AudioAttributes.Builder()
      .setUsage(usage)
      .setContentType(
        if (usage == AudioAttributes.USAGE_ASSISTANT) {
          AudioAttributes.CONTENT_TYPE_SPEECH
        } else {
          AudioAttributes.CONTENT_TYPE_SONIFICATION
        }
      )
      .build()
    val request = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
      .setAudioAttributes(attrs)
      .setAcceptsDelayedFocusGain(false)
      .setOnAudioFocusChangeListener { }
      .build()
    runCatching { audioManager.requestAudioFocus(request) }
    return request
  }

  private fun abandonFocus(audioManager: AudioManager, request: AudioFocusRequest) {
    runCatching { audioManager.abandonAudioFocusRequest(request) }
  }
}
