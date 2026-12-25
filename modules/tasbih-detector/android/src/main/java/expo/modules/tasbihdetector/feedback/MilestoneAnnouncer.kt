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

/**
 * Milestone feedback: bundled chime, Android TTS voice, haptic, or silent.
 * Requests transient-may-duck audio focus and notifies [beforePlay] so the
 * fusion engine can mute audio matching for the duration (+350 ms) BEFORE any
 * sound is produced, preventing self-counting.
 */
class MilestoneAnnouncer(private val context: Context) {
  private var tts: TextToSpeech? = null
  private var ttsReady = false
  private var pendingSpeak: Triple<String, Bundle, (Long) -> Unit>? = null

  fun announce(
    type: String,
    text: String? = null,
    beforePlay: (muteDurationMs: Long) -> Unit = {},
  ) {
    val durationMs = estimateDurationMs(type, text)
    // Always mute the microphone matcher first (self-chime / self-TTS immunity).
    beforePlay(durationMs + 350L)

    when (type) {
      "chime" -> playChime()
      "voice" -> speak(text ?: "33", beforePlay)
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

  private fun playChime() {
    val resId = context.resources.getIdentifier("milestone_chime", "raw", context.packageName)
    if (resId == 0) return

    val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    val focusRequest = requestFocus(audioManager, AudioAttributes.USAGE_ASSISTANCE_SONIFICATION)
    runCatching {
      val afd = context.resources.openRawResourceFd(resId)
      if (afd == null) {
        abandonFocus(audioManager, focusRequest)
        return
      }
      val player = MediaPlayer()
      val attrs = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_ASSISTANCE_SONIFICATION)
        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
        .build()
      player.setAudioAttributes(attrs)
      afd.use {
        player.setDataSource(it.fileDescriptor, it.startOffset, it.length)
      }
      player.setOnCompletionListener { mp ->
        runCatching { mp.release() }
        abandonFocus(audioManager, focusRequest)
      }
      player.setOnErrorListener { mp, _, _ ->
        runCatching { mp.release() }
        abandonFocus(audioManager, focusRequest)
        true
      }
      player.prepare()
      player.start()
    }.onFailure {
      abandonFocus(audioManager, focusRequest)
    }
  }

  private fun speak(text: String, beforePlay: (Long) -> Unit) {
    val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    val focusRequest = requestFocus(audioManager, AudioAttributes.USAGE_ASSISTANT)

    val bundle = Bundle().apply {
      putInt(TextToSpeech.Engine.KEY_PARAM_STREAM, AudioManager.STREAM_MUSIC)
      putFloat(TextToSpeech.Engine.KEY_PARAM_VOLUME, 1.0f)
    }

    val ready = ttsReady && tts != null
    if (ready) {
      tts!!.speak(text, TextToSpeech.QUEUE_FLUSH, bundle, "tasbih-milestone")
      android.os.Handler(android.os.Looper.getMainLooper()).postDelayed(
        { abandonFocus(audioManager, focusRequest) },
        estimateDurationMs("voice", text),
      )
      return
    }

    pendingSpeak = Triple(text, bundle, beforePlay)
    val engine = TextToSpeech(context) { status ->
      if (status == TextToSpeech.SUCCESS) {
        ttsReady = true
        val pending = pendingSpeak
        pendingSpeak = null
        runCatching {
          val attrs = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_ASSISTANT)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
            .build()
          tts?.setAudioAttributes(attrs)
          tts?.language = Locale.US
          if (pending != null) {
            // Re-arm the audio mute right when delayed first-time TTS actually begins speaking.
            pending.third(estimateDurationMs("voice", pending.first) + 350L)
            tts?.speak(pending.first, TextToSpeech.QUEUE_FLUSH, pending.second, "tasbih-milestone")
          }
        }
      }
    }
    tts = engine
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
