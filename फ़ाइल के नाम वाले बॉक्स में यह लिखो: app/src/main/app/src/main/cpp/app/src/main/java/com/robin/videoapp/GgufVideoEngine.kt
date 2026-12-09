
package com.robin.videoapp

import android.content.Context
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxerimport android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.nio.ByteBuffer

class GgufVideoEngine(
    private val context: Context,
    private val modelFileName: String
) : VideoEngine {

    companion object {
        init {
            System.loadLibrary("native-lib")
        }
    }

    private var modelPtr: Long = 0L

    private external fun nativeInitModel(modelPath: String): Long
    private external fun nativeGenerateFrame(modelPtr: Long, prompt: String, width: Int, height: Int): ByteArray?
    private external fun nativeFreeModel(modelPtr: Long)

    private fun initModel() {
        if (modelPtr == 0L) {
            val modelFile = File(context.filesDir, modelFileName)
            if (!modelFile.exists()) {
                throw IllegalStateException("मॉडल फाइल नहीं मिली: ${modelFile.absolutePath}")

            }
            modelPtr = nativeInitModel(modelFile.absolutePath)
        }
    }

    override suspend fun textToVideo(
        prompt: String,
        onProgress: (Float) -> Unit
    ): String = withContext(Dispatchers.IO {
        initModel()
        
        onProgress(0.1f)
        
        val width = 384
        val height = 384
        val frames = 15
        val outputFile = File(context.cacheDir, "output_video.mp4")

        val encoder = InternalVideoEncoder(width, height)
        encoder.start(outputFile)

        for (i in 1..frames) {
            val frameData = nativeGenerateFrame(modelPtr, prompt, width, height)
            if (frameData != null) {
                val yuvData = rgbToNv21(frameData, width, height)
                encoder.encodeFrame(yuvData)
            }
            onProgress(0.1f + (i.toFloat() / frames.toFloat() * 0.8f))
        }

        encoder.stop()
        onProgress(1.0f)
        return@withContext outputFile.absolutePath
    }

    override suspend fun imageToVideo(
        prompt: String,
        image: Uri,
        onProgress: (Float) -> Unit
    ): String = withContext(Dispatchers.IO) {
        initModel()
        onProgress(1.0f)
        return@withContext "${context.cacheDir}/output_img_vid.mp4"
    }

    fun release() {
        if (modelPtr != 0L) {
            nativeFreeModel(modelPtr)
            modelPtr = 0L
        }
    }

    private fun rgbToNv21(rgb: ByteArray, width: Int, height: Int): ByteArray {
        val ySize = width * height
        val nv21 = ByteArray(ySize + (width * height / 2))
        
        var i = 0
        var yIndex = 0
        var uvIndex = ySize
        
        while (i < rgb.size) {
            val r = rgb[i].toInt() and 0xFF
            val g = rgb[i + 1].toInt() and 0xFF
            val b = rgb[i + 2].toInt() and 0xFF
            i += 3
            
            val y = ((66 * r + 129 * g + 25 * b + 128) shr 8) + 16
            nv21[yIndex++] = y.coerceIn(0, 255).toByte()
            
            val x = (yIndex - 1) % width
            val y_pos = (yIndex - 1) / width
            
            if (y_pos % 2 == 0 && x % 2 == 0 && uvIndex < nv21.size - 1) {
                val u = ((-38 * r - 74 * g + 112 * b + 128) shr 8) + 128
                val v = ((112 * r - 94 * g - 18 * b + 128) shr 8) + 128
                nv21[uvIndex++] = v.coerceIn(0, 255).toByte()
                nv21[uvIndex++] = u.coerceIn(0, 255).toByte()
            }
        }
        return nv21
    }

    private class InternalVideoEncoder(
        private val width: Int,
        private val height: Int,
        private val frameRate: Int = 15,
        private val bitRate: Int = 2000000
    ) {
        private var mediaCodec: MediaCodec? = null
        private var mediaMuxer: MediaMuxer? = null
        private var videoTrackIndex = -1
        private var muxerStarted = false
        private var frameIndex = 0

        fun start(outputFile: File) {
            frameIndex = 0
            muxerStarted = false

            val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, width, height).apply {
                setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420SemiPlanar)
                setInteger(MediaFormat.KEY_BIT_RATE, bitRate)
                setInteger(MediaFormat.KEY_FRAME_RATE, frameRate)
                setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
            }

            mediaCodec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC).apply {
                configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
                start()
            }

            mediaMuxer = MediaMuxer(outputFile.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            videoTrackIndex = -1
        }

        fun encodeFrame(nv21Data: ByteArray) {
            val codec = mediaCodec ?: return
            val muxer = mediaMuxer ?: return

            val inputIndex = codec.dequeueInputBuffer(10000L)
            if (inputIndex >= 0) {
                val buffer = codec.getInputBuffer(inputIndex)
                buffer?.clear()
                buffer?.put(nv21Data)
                val presentationTimeUs = (frameIndex * 1000000L) / frameRate
                codec.queueInputBuffer(inputIndex, 0, nv21Data.size, presentationTimeUs, 0)
                frameIndex++
            }

            val bufferInfo = MediaCodec.BufferInfo()
            var outputIndex = codec.dequeueOutputBuffer(bufferInfo, 0L)
            while (outputIndex >= 0) {
                val outputBuffer = codec.getOutputBuffer(outputIndex)

                if (outputBuffer != null && bufferInfo.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0 && bufferInfo.size != 0) {
                    if (!muxerStarted && videoTrackIndex != -1) {
                        tryAddTrack(codec.outputFormat)
                    }
                    if (muxerStarted) {
                        outputBuffer.position(bufferInfo.offset)
                        outputBuffer.limit(bufferInfo.offset + bufferInfo.size)
                        muxer.writeSampleData(videoTrackIndex, outputBuffer, bufferInfo)
                    }
                }

                codecaRelease(outputIndex)
                outputIndex = codec.dequeueOutputBuffer(bufferInfo, 0L)
            }
        }

        private fun tryAddTrack(format: MediaFormat) {
            videoTrackIndex = mediaMuxer?.addTrack(format) ?: -1
            mediaMuxer?.start()
            muxerStarted = true
        }

        private fun codecaRelease(index: Int) {
            mediaCodec?.releaseOutputBuffer(index, false)
        }

        fun stop() {
            val codec = mediaCodec ?: return
            val muxer = mediaMuxer ?: return

            val inputIndex = codec.dequeueInputBuffer(10000L)
            if (inputIndex >= 0) {
                codec.queueInputBuffer(inputIndex, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
            }

            val bufferInfo = MediaCodec.BufferInfo()
            var outputIndex = codec.dequeueOutputBuffer(bufferInfo, 10000L)
            while (outputIndex >= 0) {
                val outputBuffer = codec.getOutputBuffer(outputIndex)
                if (outputBuffer != null && bufferInfo.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0 && bufferInfo.size != 0) {
                    if (!muxerStarted && videoTrackIndex != -1) {
                        tryAddTrack(codec.outputFormat)
                    }
                    if (muxerStarted) {
                        outputBuffer.position(bufferInfo.offset)
                        outputBuffer.limit(bufferInfo.offset + bufferInfo.size)
                        muxer.writeSampleData(videoTrackIndex, outputBuffer, bufferInfo)
                    }
                }
                codecaRelease(outputIndex)
                if ((bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) break
                outputIndex = codec.dequeueOutputBuffer(bufferInfo, 10000L)
            }

            codec.stop()
            codec.release()

            if (muxerStarted) {
                muxer.stop()
            }
            muxer.release()
        }
    }
}
