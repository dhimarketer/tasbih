package expo.modules.tasbihdetector.audio

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.audiofx.NoiseSuppressor
import android.os.Process
import android.os.SystemClock
import kotlin.math.max

/**
 * 16 kHz mono PCM16 capture on a dedicated high-priority thread.
 *
 * Uses VOICE_RECOGNITION source (tuned for speech rather than media), reads
 * 512-sample (32 ms) blocks, timestamps each chunk at end-of-read on the shared
 * monotonic clock, and optionally attaches Android's hardware NoiseSuppressor.
 * Raw audio is never written to disk.
 */
class AudioCaptureController(
  private val useHardwareNoiseSuppressor: Boolean,
  private val onChunk: (samples: ShortArray, timestampNs: Long) -> Unit,
) {
  companion object {
    const val SAMPLE_RATE = 16_000
    const val CHUNK_SAMPLES = 512
  }

  @Volatile
  private var running = false
  private var thread: Thread? = null
  private var record: AudioRecord? = null
  private var noiseSuppressor: NoiseSuppressor? = null

  val isRunning: Boolean
    get() = running

  @SuppressLint("MissingPermission")
  fun start() {
    if (running) return

    val minBuffer = AudioRecord.getMinBufferSize(
      SAMPLE_RATE,
      AudioFormat.CHANNEL_IN_MONO,
      AudioFormat.ENCODING_PCM_16BIT,
    )
    val bufferSizeBytes = max(minBuffer * 2, 4096)
    val audioRecord = AudioRecord(
      MediaRecorder.AudioSource.VOICE_RECOGNITION,
      SAMPLE_RATE,
      AudioFormat.CHANNEL_IN_MONO,
      AudioFormat.ENCODING_PCM_16BIT,
      bufferSizeBytes,
    )
    if (audioRecord.state != AudioRecord.STATE_INITIALIZED) {
      runCatching { audioRecord.release() }
      error("AudioRecord failed to initialize")
    }
    record = audioRecord

    if (useHardwareNoiseSuppressor) {
      runCatching {
        if (NoiseSuppressor.isAvailable()) {
          val ns = NoiseSuppressor.create(audioRecord.audioSessionId)
          if (ns != null) {
            ns.enabled = true
            noiseSuppressor = ns
          }
        }
      }
    }

    running = true
    val captureThread = Thread({
      Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO)
      val buffer = ShortArray(CHUNK_SAMPLES)
      var filled = 0
      try {
        audioRecord.startRecording()
        while (running) {
          val read = audioRecord.read(buffer, filled, CHUNK_SAMPLES - filled)
          if (read > 0) {
            filled += read
            if (filled >= CHUNK_SAMPLES) {
              val timestampNs = SystemClock.elapsedRealtimeNanos()
              onChunk(buffer.copyOf(), timestampNs)
              filled = 0
            }
          } else if (read < 0) {
            // Error reading audio; back off briefly.
            Thread.sleep(20)
          }
        }
      } catch (_: Throwable) {
        // Stop quietly; the module surfaces errors through status/events.
      } finally {
        runCatching { audioRecord.stop() }
      }
    }, "tasbih-audio-capture")
    captureThread.priority = Thread.MAX_PRIORITY
    thread = captureThread
    captureThread.start()
  }

  fun stop() {
    running = false
    val t = thread
    if (t != null && t !== Thread.currentThread()) {
      runCatching { t.join(1000) }
    }
    thread = null

    runCatching {
      noiseSuppressor?.enabled = false
      noiseSuppressor?.release()
    }
    noiseSuppressor = null

    val r = record
    record = null
    if (r != null) {
      runCatching { r.stop() }
      runCatching { r.release() }
    }
  }
}
