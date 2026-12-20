package com.visionaid.assist.phone.personal

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.os.SystemClock
import com.visionaid.decision.PersonalPoseEvaluator
import com.visionaid.decision.PersonalPoseHint
import kotlin.math.asin
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

internal class AndroidPersonalPose(context: Context) : SensorEventListener {
    private val manager = context.getSystemService(SensorManager::class.java)
    private val evaluator = PersonalPoseEvaluator(PersonalSearchConfig.MAX_ROTATION_RATE, PersonalSearchConfig.MAX_PITCH_DEGREES)
    private val gravity = manager?.getDefaultSensor(Sensor.TYPE_GRAVITY)
    private var rotationAt = 0L
    private var pitchAt = 0L
    private var rate = 0f
    private var pitch = 0f
    private val fallback = FloatArray(3)

    fun start() {
        stop()
        val sensors = manager ?: return
        sensors.getDefaultSensor(Sensor.TYPE_GYROSCOPE)?.let { sensors.registerListener(this, it, SensorManager.SENSOR_DELAY_UI) }
        (gravity ?: sensors.getDefaultSensor(Sensor.TYPE_ACCELEROMETER))?.let {
            sensors.registerListener(this, it, SensorManager.SENSOR_DELAY_UI)
        }
    }

    fun stop() {
        manager?.unregisterListener(this)
        rotationAt = 0L
        pitchAt = 0L
        fallback.fill(0f)
    }

    fun hint(): PersonalPoseHint? {
        val now = SystemClock.elapsedRealtime()
        return evaluator.hint(rate.takeIf { rotationAt > 0 && now - rotationAt in 0..PersonalSearchConfig.POSE_MAX_AGE_MS },
            pitch.takeIf { pitchAt > 0 && now - pitchAt in 0..PersonalSearchConfig.POSE_MAX_AGE_MS })
    }

    override fun onSensorChanged(event: SensorEvent) {
        val at = event.timestamp / 1_000_000L
        var vector = event.values
        if (event.sensor.type == Sensor.TYPE_ACCELEROMETER) {
            for (i in 0..2) fallback[i] = if (pitchAt == 0L) vector[i] else .9f * fallback[i] + .1f * vector[i]
            vector = fallback
        }
        val norm = sqrt(vector[0] * vector[0] + vector[1] * vector[1] + vector[2] * vector[2])
        if (event.sensor.type == Sensor.TYPE_GYROSCOPE) {
            rate = norm
            rotationAt = at
        } else if (norm in 7f..12f) {
            pitch = Math.toDegrees(asin((vector[2] / norm).coerceIn(-1f, 1f)).toDouble()).toFloat()
            pitchAt = at
        }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
}

internal class AndroidSonarSink : AutoCloseable {
    private var stream: AudioTrack? = null
    private val pulseSamples = SAMPLE_RATE * 75 / 1000
    private var samples = ShortArray(0)

    fun play(hz: Float, volume: Float) {
        runCatching {
            val audio = stream ?: newTrack().also { stream = it }
            val length = minOf(pulseSamples, samples.size)
            for (i in 0 until length) {
                val envelope = minOf(i / 100f, (length - 1 - i) / 100f, 1f)
                samples[i] = (sin(2.0 * Math.PI * hz * i / SAMPLE_RATE) * envelope * 15000 * volume).roundToInt().toShort()
            }
            // Prime the whole stream buffer with a short pulse and trailing silence.
            // A pulse shorter than the platform start threshold can otherwise stay queued.
            audio.pause()
            audio.flush()
            audio.write(samples, 0, samples.size, AudioTrack.WRITE_NON_BLOCKING)
            audio.play()
        }
    }

    private fun newTrack(): AudioTrack {
        val minimum = AudioTrack.getMinBufferSize(SAMPLE_RATE, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT)
        check(minimum > 0)
        val audio = AudioTrack.Builder()
            .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ASSISTANCE_ACCESSIBILITY)
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build())
            .setAudioFormat(AudioFormat.Builder().setSampleRate(SAMPLE_RATE).setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT).build())
            .setBufferSizeInBytes(maxOf(pulseSamples * Short.SIZE_BYTES, minimum))
            .setTransferMode(AudioTrack.MODE_STREAM).build()
        if (audio.state != AudioTrack.STATE_INITIALIZED) {
            audio.release()
            error("AudioTrack initialization failed")
        }
        samples = ShortArray(audio.bufferSizeInFrames)
        return audio
    }

    override fun close() {
        stream?.let { audio ->
            runCatching { audio.pause(); audio.flush() }
            audio.release()
        }
        stream = null
        samples = ShortArray(0)
    }

    private companion object { const val SAMPLE_RATE = 22050 }
}
