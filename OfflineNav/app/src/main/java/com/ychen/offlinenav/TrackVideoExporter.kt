package com.ychen.offlinenav

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.media.Image
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import java.io.File
import java.nio.ByteBuffer
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * 轨迹视频导出（全离线、无需录屏权限）：
 *   1. 用 Canvas 逐帧离屏渲染：天空 + 透视倾斜的底图（来自 MBTiles）+ 轨迹 + 数据 HUD（路程/用时/速度/高程/高程剖面）；
 *   2. 把 ARGB 帧转成 YUV420 喂给 MediaCodec(H.264)，再用 MediaMuxer 封装成 MP4。
 * 画面比例固定竖屏 720×1280，帧率 24fps，约 12 秒（长轨迹按比例压缩时间）。
 */
object TrackVideoExporter {

    const val W = 720
    const val H = 1280
    const val FPS = 24
    const val TARGET_MS = 12_000.0

    private val HORIZON_Y = H * 0.36f
    private val MAP_CY = H * 0.45f

    /**
     * 导出轨迹视频到 outFile。阻塞调用，请在后台线程执行。
     * @param onProgress 0~100 的进度回调（在调用线程上触发）
     */
    fun export(ctx: Context, track: Track, outFile: File, onProgress: (Int) -> Unit): Boolean {
        if (track.points.size < 2) return false
        val reader = TileReader(ctx, allowNetworkFallback = true)
        var codec: MediaCodec? = null
        var muxer: MediaMuxer? = null
        try {
            outFile.parentFile?.mkdirs()
            if (outFile.exists()) outFile.delete()

            // 选缩放级别：根据轨迹跨度估一个合适的视野，再从离线包里找有瓦片的最高层级
            var zoom = desiredZoom(track)
            val start = track.sample(0) ?: return false
            val probeStart = floor(zoom).toInt()
            var probe = probeStart
            var found = false
            while (probe >= 9) {
                val n = 1 shl probe
                val tx = floor((start.lon + 180.0) / 360.0 * n).toInt()
                val latRad = Math.toRadians(start.lat)
                val ty = floor(
                    (1.0 - Math.log(Math.tan(latRad) + 1.0 / Math.cos(latRad)) / Math.PI) / 2.0 * n
                ).toInt()
                if (reader.get(probe, tx, ty) != null) {
                    found = true
                    break
                }
                probe--
            }
            if (found && probe < probeStart) zoom = probe.toDouble()

            val renderer = Renderer(track, reader, zoom)
            val totalFrames = renderer.totalFrames

            codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
            val fmt = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, W, H)
            fmt.setInteger(
                MediaFormat.KEY_COLOR_FORMAT,
                MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible
            )
            fmt.setInteger(MediaFormat.KEY_BIT_RATE, 3_500_000)
            fmt.setInteger(MediaFormat.KEY_FRAME_RATE, FPS)
            fmt.setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
            codec.configure(fmt, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            codec.start()

            muxer = MediaMuxer(outFile.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            var muxerStarted = false
            var videoTrack = -1
            val info = MediaCodec.BufferInfo()
            val pixels = IntArray(W * H)
            var frame = 0
            var eosSent = false
            var done = false
            var lastProgress = -1

            while (!done) {
                if (!eosSent) {
                    val inIdx = codec.dequeueInputBuffer(10_000)
                    if (inIdx >= 0) {
                        if (frame < totalFrames) {
                            renderer.renderFrame(frame)
                            renderer.frameBmp.getPixels(pixels, 0, W, 0, 0, W, H)
                            val ptsUs = frame * 1_000_000L / FPS
                            val image = codec.getInputImage(inIdx)
                            if (image != null) {
                                fillImage(image, pixels)
                            } else {
                                val buf = codec.getInputBuffer(inIdx)
                                if (buf != null) fillI420Buffer(buf, pixels)
                            }
                            codec.queueInputBuffer(inIdx, 0, W * H * 3 / 2, ptsUs, 0)
                            frame++
                            val p = (frame * 100L / totalFrames).toInt().coerceIn(0, 100)
                            if (p != lastProgress) {
                                lastProgress = p
                                onProgress(p)
                            }
                        } else {
                            val ptsUs = frame * 1_000_000L / FPS
                            codec.queueInputBuffer(
                                inIdx, 0, 0, ptsUs, MediaCodec.BUFFER_FLAG_END_OF_STREAM
                            )
                            eosSent = true
                        }
                    }
                }
                // 把编码器已产出的数据全部搬进封装器
                while (true) {
                    val outIdx = codec.dequeueOutputBuffer(info, 0)
                    if (outIdx == MediaCodec.INFO_TRY_AGAIN_LATER) break
                    if (outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                        if (!muxerStarted) {
                            videoTrack = muxer.addTrack(codec.outputFormat)
                            muxer.start()
                            muxerStarted = true
                        }
                        continue
                    }
                    if (outIdx == MediaCodec.INFO_OUTPUT_BUFFERS_CHANGED) continue
                    if (outIdx >= 0) {
                        val outBuf = codec.getOutputBuffer(outIdx)
                        if (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0) info.size = 0
                        if (info.size > 0 && outBuf != null && muxerStarted) {
                            outBuf.position(info.offset)
                            outBuf.limit(info.offset + info.size)
                            muxer.writeSampleData(videoTrack, outBuf, info)
                        }
                        codec.releaseOutputBuffer(outIdx, false)
                        if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) done = true
                    }
                }
            }
            if (muxerStarted) {
                try {
                    muxer.stop()
                } catch (_: Exception) {
                }
            }
            // 顺便把正中间一帧存成封面图，方便分享/预览（也便于排查画面问题）
            try {
                renderer.renderFrame(totalFrames / 2)
                val cover = File(outFile.parentFile, outFile.nameWithoutExtension + "_cover.jpg")
                cover.outputStream().use {
                    renderer.frameBmp.compress(Bitmap.CompressFormat.JPEG, 90, it)
                }
            } catch (_: Exception) {
            }
            onProgress(100)
            return outFile.exists() && outFile.length() > 1024
        } catch (_: Exception) {
            return false
        } finally {
            try {
                codec?.stop()
            } catch (_: Exception) {
            }
            try {
                codec?.release()
            } catch (_: Exception) {
            }
            try {
                muxer?.release()
            } catch (_: Exception) {
            }
            reader.close()
        }
    }

    private fun desiredZoom(track: Track): Double {
        val d = track.diagonalMeters()
        return when {
            d < 250 -> 17.0
            d < 600 -> 16.4
            d < 1500 -> 15.6
            d < 3500 -> 14.8
            d < 9000 -> 13.8
            else -> 12.5
        }
    }

    // ------------------------------------------------------------ 帧转 YUV420

    /** 按 Image 的 planes（不同芯片可能 planar 也可能 semi-planar）写入 YUV420，通用且不用关心步长。 */
    private fun fillImage(image: Image, pixels: IntArray) {
        val w = image.width
        val h = image.height
        val yPlane = image.planes[0]
        val uPlane = image.planes[1]
        val vPlane = image.planes[2]
        val yBuf = yPlane.buffer
        val uBuf = uPlane.buffer
        val vBuf = vPlane.buffer
        val yRow = yPlane.rowStride
        val yPix = yPlane.pixelStride
        val uRow = uPlane.rowStride
        val uPix = uPlane.pixelStride
        val vRow = vPlane.rowStride
        val vPix = vPlane.pixelStride

        for (row in 0 until h) {
            val base = row * w
            val yOff = row * yRow
            for (col in 0 until w) {
                val c = pixels[base + col]
                val r = (c shr 16) and 0xFF
                val g = (c shr 8) and 0xFF
                val b = c and 0xFF
                val y = (((66 * r + 129 * g + 25 * b + 128) shr 8) + 16).coerceIn(0, 255)
                yBuf.put(yOff + col * yPix, y.toByte())
            }
        }
        val hw = w / 2
        val hh = h / 2
        for (row in 0 until hh) {
            val r0 = (row * 2) * w
            val r1 = r0 + w
            val uOff = row * uRow
            val vOff = row * vRow
            for (col in 0 until hw) {
                var rs = 0
                var gs = 0
                var bs = 0
                var c = pixels[r0 + col * 2]
                rs += (c shr 16) and 0xFF; gs += (c shr 8) and 0xFF; bs += c and 0xFF
                c = pixels[r0 + col * 2 + 1]
                rs += (c shr 16) and 0xFF; gs += (c shr 8) and 0xFF; bs += c and 0xFF
                c = pixels[r1 + col * 2]
                rs += (c shr 16) and 0xFF; gs += (c shr 8) and 0xFF; bs += c and 0xFF
                c = pixels[r1 + col * 2 + 1]
                rs += (c shr 16) and 0xFF; gs += (c shr 8) and 0xFF; bs += c and 0xFF
                val r = rs shr 2
                val g = gs shr 2
                val b = bs shr 2
                val u = (((-38 * r - 74 * g + 112 * b + 128) shr 8) + 128).coerceIn(0, 255)
                val v = (((112 * r - 94 * g - 18 * b + 128) shr 8) + 128).coerceIn(0, 255)
                uBuf.put(uOff + col * uPix, u.toByte())
                vBuf.put(vOff + col * vPix, v.toByte())
            }
        }
    }

    /** 极少数芯片 getInputImage 返回 null 时的兜底：按 I420 连续平面写入 */
    private fun fillI420Buffer(buf: ByteBuffer, pixels: IntArray) {
        val w = W
        val h = H
        val ySize = w * h
        buf.clear()
        var idx = 0
        for (row in 0 until h) {
            val base = row * w
            for (col in 0 until w) {
                val c = pixels[base + col]
                val r = (c shr 16) and 0xFF
                val g = (c shr 8) and 0xFF
                val b = c and 0xFF
                val y = (((66 * r + 129 * g + 25 * b + 128) shr 8) + 16).coerceIn(0, 255)
                buf.put(idx++, y.toByte())
            }
        }
        for (row in 0 until h / 2) {
            val r0 = (row * 2) * w
            val r1 = r0 + w
            for (col in 0 until w / 2) {
                var rs = 0
                var gs = 0
                var bs = 0
                for (k in 0 until 4) {
                    val c = pixels[(if (k < 2) r0 else r1) + col * 2 + (k and 1)]
                    rs += (c shr 16) and 0xFF; gs += (c shr 8) and 0xFF; bs += c and 0xFF
                }
                val r = rs shr 2
                val g = gs shr 2
                val b = bs shr 2
                val u = (((-38 * r - 74 * g + 112 * b + 128) shr 8) + 128).coerceIn(0, 255)
                buf.put(idx++, u.toByte())
            }
        }
        for (row in 0 until h / 2) {
            val r0 = (row * 2) * w
            val r1 = r0 + w
            for (col in 0 until w / 2) {
                var rs = 0
                var gs = 0
                var bs = 0
                for (k in 0 until 4) {
                    val c = pixels[(if (k < 2) r0 else r1) + col * 2 + (k and 1)]
                    rs += (c shr 16) and 0xFF; gs += (c shr 8) and 0xFF; bs += c and 0xFF
                }
                val r = rs shr 2
                val g = gs shr 2
                val b = bs shr 2
                val v = (((112 * r - 94 * g - 18 * b + 128) shr 8) + 128).coerceIn(0, 255)
                buf.put(idx++, v.toByte())
            }
        }
        if (idx < ySize + ySize / 2) {
            while (idx < ySize + ySize / 2) buf.put(idx++, 128.toByte())
        }
    }

    // ------------------------------------------------------------ 逐帧渲染

    private class Renderer(val track: Track, val reader: TileReader, val zoom: Double) {

        val frameBmp: Bitmap = Bitmap.createBitmap(W, H, Bitmap.Config.ARGB_8888)
        private val mapBmp: Bitmap = Bitmap.createBitmap(W, H, Bitmap.Config.ARGB_8888)
        private val frameCanvas = Canvas(frameBmp)
        private val mapCanvas = Canvas(mapBmp)

        val durMs: Long = track.durationMs.coerceAtLeast(track.points.last().t).coerceAtLeast(1L)
        val timeScale: Double = max(1.0, durMs / TARGET_MS)
        private val videoMs: Double = durMs / timeScale
        val totalFrames: Int = max(FPS, ceil(videoMs / 1000.0 * FPS).toInt())

        private val worldSize = 256.0 * 2.0.pow(zoom)
        private val tileZoom = floor(zoom).toInt()
        private val tileSize = 256.0 * 2.0.pow(zoom - tileZoom)
        private val np = track.points.size
        private val px = DoubleArray(np) { lonToWx(track.points[it].lon, worldSize) }
        private val py = DoubleArray(np) { latToWy(track.points[it].lat, worldSize) }

        private val altProfile: DoubleArray = DoubleArray(96) { i ->
            val t = if (96 <= 1) 0L else (durMs * i / 95.0).toLong()
            track.sample(t)?.alt ?: Double.NaN
        }

        private var lastHeading: Float? = null

        // —— 画笔（复用，避免每帧分配）——
        private val bitmapPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        private val pathPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
        private val matrix = Matrix()
        private val srcRect = floatArrayOf(0f, 0f, 256f, 0f, 256f, 256f, 0f, 256f)
        private val dstQuad = FloatArray(8)
        private val fullRect = floatArrayOf(0f, 0f, W.toFloat(), 0f, W.toFloat(), H.toFloat(), 0f, H.toFloat())
        private val warpDst = FloatArray(8)
        private val warpMatrix = Matrix()
        private val path = Path()
        private val markerPath = Path()
        private val altLinePath = Path()
        private val altFillPath = Path()

        private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val bold: Typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        private val normal: Typeface = Typeface.DEFAULT
        private val rect = RectF()

        private val skyPaint = Paint().apply {
            shader = LinearGradient(
                0f, 0f, 0f, HORIZON_Y,
                intArrayOf(0xFF04101C.toInt(), 0xFF0A2238.toInt(), 0xFF1A435F.toInt(), 0xFF7DAFCB.toInt()),
                floatArrayOf(0f, 0.42f, 0.82f, 1f),
                Shader.TileMode.CLAMP
            )
        }
        private val glowPaint = Paint().apply {
            shader = LinearGradient(
                0f, HORIZON_Y - 90f, 0f, HORIZON_Y + 30f,
                intArrayOf(0x0088C3DD, 0x4488C3DD, 0x0088C3DD),
                floatArrayOf(0f, 0.78f, 1f),
                Shader.TileMode.CLAMP
            )
        }
        private val topScrimPaint = Paint().apply {
            shader = LinearGradient(
                0f, 0f, 0f, 300f,
                intArrayOf(0x99000810.toInt(), 0x33000810, 0x00000810),
                floatArrayOf(0f, 0.6f, 1f),
                Shader.TileMode.CLAMP
            )
        }
        private val bottomScrimPaint = Paint().apply {
            shader = LinearGradient(
                0f, H * 0.74f, 0f, H.toFloat(),
                intArrayOf(0x00000A12, 0xB3000A12.toInt(), 0xF0000A12.toInt()),
                floatArrayOf(0f, 0.5f, 1f),
                Shader.TileMode.CLAMP
            )
        }
        private val cardBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xB80E1F30.toInt() }
        private val cardStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 2f
            color = 0x5500E5FF
        }
        private val chipBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x99000000.toInt() }
        private val startFill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF00E5FF.toInt() }
        private val startStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE; strokeWidth = 4f; color = Color.WHITE
        }
        private val pulsePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE; strokeWidth = 5f; color = 0x6600E5FF
        }
        private val markerRing = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
        private val markerFill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF1E88E5.toInt() }
        private val markerEdge = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE; strokeWidth = 6f; color = Color.WHITE; strokeJoin = Paint.Join.ROUND
        }
        private val altFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x4000E5FF; style = Paint.Style.FILL }
        private val altLinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE; strokeWidth = 3f; color = 0xFF00E5FF.toInt(); strokeJoin = Paint.Join.ROUND
        }
        private val altCursorPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE; strokeWidth = 2f; color = 0x99FFFFFF.toInt()
        }
        private val altDotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
        private val barBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x33FFFFFF }
        private val barFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF00E5FF.toInt() }
        private val barKnobPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x6600E5FF }
        private val barKnobInner = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }

        fun renderFrame(idx: Int) {
            val frac = if (totalFrames <= 1) 1f else idx.toFloat() / (totalFrames - 1)
            val trackT = (idx * 1000.0 / FPS * timeScale).toLong().coerceAtMost(durMs)
            val sample = track.sample(trackT.toLong()) ?: return

            val target = sample.bearing
            val prev = lastHeading
            if (prev == null) {
                lastHeading = target
            } else {
                val d = ((target - prev + 540f) % 360f) - 180f
                lastHeading = (prev + d * 0.35f + 360f) % 360f
            }
            val hdg = lastHeading ?: target

            drawMapLayer(sample, hdg, trackT, idx)
            drawFrame(sample, hdg, trackT, frac)
        }

        private fun drawMapLayer(sample: TrackSample, hdg: Float, trackT: Long, idx: Int) {
            val hRad = Math.toRadians(hdg.toDouble())
            val cosH = cos(hRad)
            val sinH = sin(hRad)
            val mapCx = W / 2.0
            val mapCy = MAP_CY.toDouble()
            val wx0 = lonToWx(sample.lon, worldSize)
            val wy0 = latToWy(sample.lat, worldSize)

            mapCanvas.drawColor(0xFF0E2233.toInt())

            // 屏幕四角反算到世界像素，得到需要绘制的瓦片范围
            var wxMin = Double.MAX_VALUE
            var wxMax = -Double.MAX_VALUE
            var wyMin = Double.MAX_VALUE
            var wyMax = -Double.MAX_VALUE
            for (i in 0 until 4) {
                val sx = if (i == 0 || i == 3) -mapCx else W - mapCx
                val sy = if (i < 2) -mapCy else H - mapCy
                val dx = sx * cosH - sy * sinH
                val dy = sx * sinH + sy * cosH
                val wx = wx0 + dx
                val wy = wy0 + dy
                if (wx < wxMin) wxMin = wx
                if (wx > wxMax) wxMax = wx
                if (wy < wyMin) wyMin = wy
                if (wy > wyMax) wyMax = wy
            }
            val maxTile = (1 shl tileZoom) - 1
            val tx0 = max(0, floor(wxMin / tileSize).toInt() - 1)
            val tx1 = min(maxTile, floor(wxMax / tileSize).toInt() + 1)
            val ty0 = max(0, floor(wyMin / tileSize).toInt() - 1)
            val ty1 = min(maxTile, floor(wyMax / tileSize).toInt() + 1)

            for (tx in tx0..tx1) {
                for (ty in ty0..ty1) {
                    val bmp = reader.get(tileZoom, tx, ty) ?: continue
                    val x0 = tx * tileSize
                    val y0 = ty * tileSize
                    putCorner(dstQuad, 0, x0, y0, wx0, wy0, cosH, sinH, mapCx, mapCy)
                    putCorner(dstQuad, 1, x0 + tileSize, y0, wx0, wy0, cosH, sinH, mapCx, mapCy)
                    putCorner(dstQuad, 2, x0 + tileSize, y0 + tileSize, wx0, wy0, cosH, sinH, mapCx, mapCy)
                    putCorner(dstQuad, 3, x0, y0 + tileSize, wx0, wy0, cosH, sinH, mapCx, mapCy)
                    matrix.setPolyToPoly(srcRect, 0, dstQuad, 0, 4)
                    mapCanvas.drawBitmap(bmp, matrix, bitmapPaint)
                }
            }

            // 全程轨迹（半透明）
            path.reset()
            for (i in 0 until np) {
                val x = (mapCx + (px[i] - wx0) * cosH + (py[i] - wy0) * sinH).toFloat()
                val y = (mapCy - (px[i] - wx0) * sinH + (py[i] - wy0) * cosH).toFloat()
                if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
            }
            pathPaint.color = 0x6EFFFFFF
            pathPaint.strokeWidth = 8f
            mapCanvas.drawPath(path, pathPaint)

            // 已走部分
            path.reset()
            var started = false
            for (i in 0 until np) {
                if (track.points[i].t > trackT) break
                val x = (mapCx + (px[i] - wx0) * cosH + (py[i] - wy0) * sinH).toFloat()
                val y = (mapCy - (px[i] - wx0) * sinH + (py[i] - wy0) * cosH).toFloat()
                if (!started) {
                    path.moveTo(x, y)
                    started = true
                } else {
                    path.lineTo(x, y)
                }
            }
            if (!started) path.moveTo(mapCx.toFloat(), mapCy.toFloat()) else path.lineTo(mapCx.toFloat(), mapCy.toFloat())
            pathPaint.color = 0xFFFF3D5A.toInt()
            pathPaint.strokeWidth = 12f
            mapCanvas.drawPath(path, pathPaint)

            // 起点
            if (np > 0) {
                val sx0 = (mapCx + (px[0] - wx0) * cosH + (py[0] - wy0) * sinH).toFloat()
                val sy0 = (mapCy - (px[0] - wx0) * sinH + (py[0] - wy0) * cosH).toFloat()
                mapCanvas.drawCircle(sx0, sy0, 13f, startFill)
                mapCanvas.drawCircle(sx0, sy0, 13f, startStroke)
            }

            // 当前位置标记：地图已按航向旋转，箭头恒朝上；外加呼吸光圈
            val mx = mapCx.toFloat()
            val my = mapCy.toFloat()
            val pulse = (sin(idx * 0.34) * 0.5 + 0.5).toFloat()
            mapCanvas.drawCircle(mx, my, 40f + 16f * pulse, pulsePaint)
            mapCanvas.drawCircle(mx, my, 27f, markerRing)
            mapCanvas.drawCircle(mx, my, 22f, markerFill)
            markerPath.reset()
            markerPath.moveTo(mx, my - 60f)
            markerPath.lineTo(mx - 18f, my - 6f)
            markerPath.lineTo(mx + 18f, my - 6f)
            markerPath.close()
            mapCanvas.drawPath(markerPath, markerEdge)
            mapCanvas.drawPath(markerPath, markerFill)
            mapCanvas.drawCircle(mx, my, 7f, markerRing)
        }

        private fun putCorner(
            out: FloatArray, i: Int, wx: Double, wy: Double,
            wx0: Double, wy0: Double, cosH: Double, sinH: Double, cx: Double, cy: Double
        ) {
            val dx = wx - wx0
            val dy = wy - wy0
            out[i * 2] = (cx + dx * cosH + dy * sinH).toFloat()
            out[i * 2 + 1] = (cy - dx * sinH + dy * cosH).toFloat()
        }

        private fun drawFrame(sample: TrackSample, hdg: Float, trackT: Long, frac: Float) {
            val c = frameCanvas
            val wf = W.toFloat()

            // 天空 + 地平线光晕
            c.drawRect(0f, 0f, wf, HORIZON_Y + 2f, skyPaint)
            c.drawRect(0f, HORIZON_Y - 90f, wf, HORIZON_Y + 30f, glowPaint)

            // 透视倾斜：地图层 → 上窄下宽的梯形
            warpDst[0] = 0.13f * W
            warpDst[1] = HORIZON_Y
            warpDst[2] = 0.87f * W
            warpDst[3] = HORIZON_Y
            warpDst[4] = 1.22f * W
            warpDst[5] = H.toFloat()
            warpDst[6] = -0.22f * W
            warpDst[7] = H.toFloat()
            warpMatrix.setPolyToPoly(fullRect, 0, warpDst, 0, 4)
            c.drawBitmap(mapBmp, warpMatrix, bitmapPaint)

            // 顶部遮罩
            c.drawRect(0f, 0f, wf, 300f, topScrimPaint)

            // 标题与时钟
            textPaint.textAlign = Paint.Align.LEFT
            textPaint.typeface = bold
            textPaint.textSize = 34f
            textPaint.color = Color.WHITE
            c.drawText(track.name, 40f, 78f, textPaint)

            textPaint.typeface = normal
            textPaint.textSize = 21f
            textPaint.color = 0xFF8FB3C9.toInt()
            c.drawText("Yeluzi · 轨迹回放", 40f, 112f, textPaint)

            textPaint.typeface = bold
            textPaint.textSize = 32f
            textPaint.color = 0xFF00E5FF.toInt()
            textPaint.textAlign = Paint.Align.RIGHT
            c.drawText(Fmt.clock(track.startedAt + trackT), wf - 40f, 78f, textPaint)

            if (timeScale > 1.05) {
                val label = "×${timeScale.roundToInt()} 倍速"
                textPaint.textSize = 22f
                textPaint.color = 0xFFFFD54F.toInt()
                val tw = textPaint.measureText(label)
                val right = wf - 40f
                rect.set(right - tw - 30f, 92f, right, 126f)
                c.drawRoundRect(rect, 17f, 17f, chipBgPaint)
                textPaint.textAlign = Paint.Align.LEFT
                c.drawText(label, right - tw - 15f, 117f, textPaint)
            }

            // 数据卡片：路程 / 用时 / 速度 / 高程
            rect.set(28f, 142f, wf - 28f, 280f)
            c.drawRoundRect(rect, 26f, 26f, cardBgPaint)
            c.drawRoundRect(rect, 26f, 26f, cardStrokePaint)
            val labels = arrayOf("路程", "用时", "速度", "高程")
            val values = arrayOf(
                Fmt.distance(sample.distM),
                Fmt.duration(trackT),
                Fmt.speed(sample.speed),
                Fmt.altitude(sample.alt)
            )
            val colW = (W - 56f) / 4f
            for (i in 0 until 4) {
                val cx = 28f + colW * (i + 0.5f)
                textPaint.textAlign = Paint.Align.CENTER
                textPaint.typeface = normal
                textPaint.textSize = 21f
                textPaint.color = 0xFF93B2C7.toInt()
                c.drawText(labels[i], cx, 190f, textPaint)
                textPaint.typeface = bold
                textPaint.textSize = 29f
                textPaint.color = Color.WHITE
                c.drawText(values[i], cx, 244f, textPaint)
            }

            // 底部压暗
            c.drawRect(0f, H * 0.74f, wf, H.toFloat(), bottomScrimPaint)

            // 高程剖面
            val chartLeft = 40f
            val chartRight = wf - 40f
            val chartTop = 1068f
            val chartBottom = 1150f
            textPaint.textAlign = Paint.Align.LEFT
            textPaint.typeface = normal
            textPaint.textSize = 20f
            textPaint.color = 0xFF93B2C7.toInt()
            c.drawText("高程剖面 (m)", chartLeft, chartTop - 12f, textPaint)

            val hasAlt = altProfile.any { !it.isNaN() }
            if (hasAlt) {
                var minA = Double.MAX_VALUE
                var maxA = -Double.MAX_VALUE
                for (a in altProfile) {
                    if (!a.isNaN()) {
                        if (a < minA) minA = a
                        if (a > maxA) maxA = a
                    }
                }
                val span = max(1.0, maxA - minA)
                val usable = chartBottom - chartTop - 6f
                altLinePath.reset()
                altFillPath.reset()
                altFillPath.moveTo(chartLeft, chartBottom)
                for (i in altProfile.indices) {
                    val a = altProfile[i]
                    if (a.isNaN()) continue
                    val x = chartLeft + (chartRight - chartLeft) * i / (altProfile.size - 1).toFloat()
                    val y = chartBottom - ((a - minA) / span * usable + 3.0).toFloat()
                    if (i == 0) {
                        altLinePath.moveTo(x, y)
                    } else {
                        altLinePath.lineTo(x, y)
                    }
                    altFillPath.lineTo(x, y)
                }
                altFillPath.lineTo(chartRight, chartBottom)
                altFillPath.close()
                c.drawPath(altFillPath, altFillPaint)
                c.drawPath(altLinePath, altLinePaint)

                val nowX = chartLeft + (chartRight - chartLeft) * frac
                val altNow = sample.alt
                if (!altNow.isNaN()) {
                    val nowY = chartBottom - ((altNow - minA) / span * usable + 3.0).toFloat()
                    c.drawLine(nowX, chartTop, nowX, chartBottom, altCursorPaint)
                    c.drawCircle(nowX, nowY, 7f, altDotPaint)
                }

                textPaint.textAlign = Paint.Align.RIGHT
                textPaint.textSize = 18f
                textPaint.color = 0xFF8FB3C9.toInt()
                c.drawText("${minA.roundToInt()} ~ ${maxA.roundToInt()}", chartRight, chartTop - 12f, textPaint)
            } else {
                textPaint.textAlign = Paint.Align.CENTER
                textPaint.textSize = 20f
                textPaint.color = 0xFF6C8CA3.toInt()
                c.drawText("无高程数据", (chartLeft + chartRight) / 2f, (chartTop + chartBottom) / 2f, textPaint)
            }

            // 进度条
            val barY = 1182f
            val barH = 14f
            rect.set(chartLeft, barY, chartRight, barY + barH)
            c.drawRoundRect(rect, 7f, 7f, barBgPaint)
            val knobX = chartLeft + (chartRight - chartLeft) * frac
            rect.set(chartLeft, barY, max(knobX, chartLeft + 14f), barY + barH)
            c.drawRoundRect(rect, 7f, 7f, barFillPaint)
            c.drawCircle(knobX, barY + barH / 2f, 13f, barKnobPaint)
            c.drawCircle(knobX, barY + barH / 2f, 7f, barKnobInner)

            // 底部文字
            textPaint.textAlign = Paint.Align.LEFT
            textPaint.typeface = normal
            textPaint.textSize = 20f
            textPaint.color = 0xFFA9C4D6.toInt()
            c.drawText("Yeluzi · 轨迹回放", chartLeft, 1238f, textPaint)
            textPaint.textAlign = Paint.Align.RIGHT
            c.drawText(
                "已走 ${Fmt.distance(sample.distM)} / ${Fmt.distance(track.distanceM)}",
                chartRight, 1238f, textPaint
            )
        }
    }

    private fun lonToWx(lon: Double, size: Double): Double = (lon + 180.0) / 360.0 * size

    private fun latToWy(lat: Double, size: Double): Double {
        val r = Math.toRadians(lat)
        val y = 1.0 - Math.log(Math.tan(r) + 1.0 / Math.cos(r)) / Math.PI
        return y / 2.0 * size
    }
}
