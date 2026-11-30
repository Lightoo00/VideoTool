@file:OptIn(UnstableApi::class)

package com.videotool

import android.content.Context
import android.opengl.GLES20
import androidx.media3.common.C
import androidx.media3.common.VideoFrameProcessingException
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.util.GlProgram
import androidx.media3.common.util.GlUtil
import androidx.media3.common.util.Size
import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.GlEffect
import androidx.media3.effect.GlShaderProgram
import androidx.media3.effect.SingleFrameGlShaderProgram
import java.nio.ByteBuffer
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.max

private const val VERTEX = """
attribute vec4 aFramePosition;
varying vec2 vTexCoord;
void main() {
  gl_Position = aFramePosition;
  vTexCoord = aFramePosition.xy * 0.5 + 0.5;
}
"""

// Edge-preserving denoise (3x3 bilateral) + unsharp sharpen + contrast + saturation, one pass.
private const val FRAGMENT = """
precision mediump float;
uniform sampler2D uTexSampler;
uniform vec2 uTexel;
uniform float uDenoise;
uniform float uSharpen;
uniform float uContrast;
uniform float uSaturation;
varying vec2 vTexCoord;
void main() {
  vec3 c = texture2D(uTexSampler, vTexCoord).rgb;
  vec3 sum = c;
  float wsum = 1.0;
  vec3 blur = c;
  float bw = 1.0;
  for (int i = -1; i <= 1; i++) {
    for (int j = -1; j <= 1; j++) {
      if (i == 0 && j == 0) continue;
      vec3 n = texture2D(uTexSampler, vTexCoord + vec2(float(i), float(j)) * uTexel).rgb;
      vec3 d = n - c;
      float w = exp(-dot(d, d) * 60.0);
      sum += n * w;
      wsum += w;
      blur += n;
      bw += 1.0;
    }
  }
  vec3 dn = mix(c, sum / wsum, uDenoise);
  vec3 b = blur / bw;
  vec3 o = dn + (c - b) * uSharpen;
  o = (o - 0.5) * uContrast + 0.5;
  float l = dot(o, vec3(0.299, 0.587, 0.114));
  o = mix(vec3(l), o, uSaturation);
  gl_FragColor = vec4(clamp(o, 0.0, 1.0), 1.0);
}
"""

/** level: 1 = light, 2 = strong */
class EnhanceEffect(private val level: Int) : GlEffect {
    override fun toGlShaderProgram(context: Context, useHdr: Boolean): GlShaderProgram =
        EnhanceProgram(level, useHdr)
}

private class EnhanceProgram(level: Int, useHdr: Boolean) : SingleFrameGlShaderProgram(useHdr) {
    private val program: GlProgram = try {
        GlProgram(VERTEX, FRAGMENT)
    } catch (e: Exception) {
        throw VideoFrameProcessingException.from(e)
    }

    // denoise, sharpen, contrast, saturation
    private val p: FloatArray =
        if (level >= 2) floatArrayOf(0.85f, 1.2f, 1.10f, 1.15f) else floatArrayOf(0.5f, 0.7f, 1.05f, 1.08f)
    private var texel = floatArrayOf(0f, 0f)

    init {
        try {
            program.setBufferAttribute("aFramePosition", GlUtil.getNormalizedCoordinateBounds(), 4)
        } catch (e: Exception) {
            throw VideoFrameProcessingException.from(e)
        }
    }

    override fun configure(inputWidth: Int, inputHeight: Int): Size {
        texel = floatArrayOf(1f / inputWidth, 1f / inputHeight)
        return Size(inputWidth, inputHeight)
    }

    override fun drawFrame(inputTexId: Int, presentationTimeUs: Long) {
        try {
            program.use()
            program.setSamplerTexIdUniform("uTexSampler", inputTexId, 0)
            program.setFloatsUniform("uTexel", texel)
            program.setFloatUniform("uDenoise", p[0])
            program.setFloatUniform("uSharpen", p[1])
            program.setFloatUniform("uContrast", p[2])
            program.setFloatUniform("uSaturation", p[3])
            program.bindAttributesAndUniforms()
            GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
        } catch (e: Exception) {
            throw VideoFrameProcessingException.from(e)
        }
    }

    override fun release() {
        super.release()
        try {
            program.delete()
        } catch (e: Exception) {
            throw VideoFrameProcessingException.from(e)
        }
    }
}

/** Audio cleanup: 80 Hz high-pass (removes rumble) + soft noise gate (expander). */
class AudioCleanProcessor : BaseAudioProcessor() {
    private var channels = 2
    private var hpA = 0.99f
    private var atk = 0.01f
    private var rel = 0.001f
    private var smooth = 0.002f
    private var env = 0f
    private var gain = 1f
    private var prevIn = FloatArray(8)
    private var prevOut = FloatArray(8)
    private val threshold = 0.006f

    override fun onConfigure(inputAudioFormat: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat {
        if (inputAudioFormat.encoding != C.ENCODING_PCM_16BIT || inputAudioFormat.channelCount > 8) {
            throw AudioProcessor.UnhandledAudioFormatException(inputAudioFormat)
        }
        channels = inputAudioFormat.channelCount
        val rate = inputAudioFormat.sampleRate.toFloat()
        val rc = 1f / (2f * PI.toFloat() * 80f)
        val dt = 1f / rate
        hpA = rc / (rc + dt)
        atk = 1f - exp(-1f / (0.005f * rate))
        rel = 1f - exp(-1f / (0.150f * rate))
        smooth = 1f - exp(-1f / (0.020f * rate))
        return inputAudioFormat
    }

    override fun onFlush() {
        env = 0f
        gain = 1f
        prevIn = FloatArray(8)
        prevOut = FloatArray(8)
    }

    override fun queueInput(inputBuffer: ByteBuffer) {
        val remaining = inputBuffer.remaining()
        if (remaining == 0) return
        val out = replaceOutputBuffer(remaining)
        val frameBytes = 2 * channels
        val tmp = FloatArray(channels)
        while (inputBuffer.remaining() >= frameBytes) {
            var peak = 0f
            for (c in 0 until channels) {
                val x = inputBuffer.short / 32768f
                val y = hpA * (prevOut[c] + x - prevIn[c])
                prevIn[c] = x
                prevOut[c] = y
                tmp[c] = y
                peak = max(peak, abs(y))
            }
            env += (peak - env) * (if (peak > env) atk else rel)
            val target = if (env >= threshold) 1f else {
                val r = env / threshold
                r * r
            }
            gain += (target - gain) * smooth
            for (c in 0 until channels) {
                val v = (tmp[c] * gain * 32767f).toInt().coerceIn(-32768, 32767)
                out.putShort(v.toShort())
            }
        }
        inputBuffer.position(inputBuffer.limit())
        out.flip()
    }
}
