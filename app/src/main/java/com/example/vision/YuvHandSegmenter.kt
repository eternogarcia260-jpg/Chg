package com.example.vision

import android.graphics.PointF
import androidx.camera.core.ImageProxy
import com.example.model.NormalizedPoint
import com.example.model.NormalizedRect
import java.util.ArrayDeque
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

data class YuvSegmentationResult(
  val meanLuma: Float,
  val contrast: Float,
  val isCovered: Boolean,
  val foregroundCentroid: NormalizedPoint?,
  val foregroundBounds: NormalizedRect?,
  val foregroundRatio: Float,
  val motionDx: Float,
  val motionDy: Float,
  val motionEnergy: Float,
  val rawCentroidMoved: Boolean,
)

/**
 * Pure-Kotlin YUV (Y + Cb + Cr) Chromatic Skin Mask + Adaptive Background Subtractor.
 * Separates hand foreground motion from ambient lighting flicker and background clutter
 * across CameraX YUV_420_888 planes without external native dependencies.
 */
class YuvHandSegmenter(
  private val cols: Int = 32,
  private val rows: Int = 24,
) {
  private val cellCount = cols * rows
  private var bgY: FloatArray? = null
  private var bgU: FloatArray? = null
  private var bgV: FloatArray? = null
  private var prevYArr = FloatArray(cellCount)
  private var hasPrevY = false
  private val scratchY = FloatArray(cellCount)
  private val scratchU = FloatArray(cellCount)
  private val scratchV = FloatArray(cellCount)

  private var emaLuma = -1f
  private var emaContrast = -1f
  private var opticalCoverStartMs = -1L
  private val centroidHistory = ArrayDeque<Pair<Long, PointF>>()

  fun reset() {
    bgY = null
    bgU = null
    bgV = null
    hasPrevY = false
    emaLuma = -1f
    emaContrast = -1f
    opticalCoverStartMs = -1L
    centroidHistory.clear()
  }

  fun analyzeImageProxy(
    imageProxy: ImageProxy,
    rotationDegrees: Int,
    mirrorHorizontal: Boolean,
    sensitivity: Float,
    enableSkinMask: Boolean,
    hardwareProximityNear: Boolean,
    nowMs: Long,
  ): YuvSegmentationResult {
    val planes = imageProxy.planes
    if (planes.isEmpty() || imageProxy.width <= 0 || imageProxy.height <= 0) {
      return emptyResult()
    }

    val imgW = imageProxy.width
    val imgH = imageProxy.height
    val isSinglePlaneRgba = planes.size == 1 || imageProxy.format == android.graphics.PixelFormat.RGBA_8888

    val yGrid = scratchY
    val uGrid = scratchU
    val vGrid = scratchV

    if (isSinglePlaneRgba) {
      val rgbaPlane = planes[0]
      val buf = rgbaPlane.buffer
      val rowStride = rgbaPlane.rowStride
      val pixelStride = rgbaPlane.pixelStride.coerceAtLeast(4)
      val limit = buf.limit()

      for (gy in 0 until rows) {
        val vNorm = (gy + 0.5f) / rows
        for (gx in 0 until cols) {
          val uRaw = (gx + 0.5f) / cols
          val uNorm = if (mirrorHorizontal) 1f - uRaw else uRaw

          val nx: Float
          val ny: Float
          when (rotationDegrees) {
            90 -> {
              nx = vNorm
              ny = 1f - uNorm
            }
            180 -> {
              nx = 1f - uNorm
              ny = 1f - vNorm
            }
            270 -> {
              nx = 1f - vNorm
              ny = uNorm
            }
            else -> {
              nx = uNorm
              ny = vNorm
            }
          }

          val ix = (nx * (imgW - 1)).toInt().coerceIn(0, imgW - 1)
          val iy = (ny * (imgH - 1)).toInt().coerceIn(0, imgH - 1)
          val idx = gy * cols + gx

          val base = iy * rowStride + ix * pixelStride
          if (base >= 0 && base + 2 < limit) {
            val r = buf.get(base).toInt() and 0xFF
            val g = buf.get(base + 1).toInt() and 0xFF
            val b = buf.get(base + 2).toInt() and 0xFF
            yGrid[idx] = ((0.299f * r + 0.587f * g + 0.114f * b) / 255f).coerceIn(0f, 1f)
            uGrid[idx] = ((128f - 0.168736f * r - 0.331264f * g + 0.5f * b) / 255f).coerceIn(0f, 1f)
            vGrid[idx] = ((128f + 0.5f * r - 0.418688f * g - 0.081312f * b) / 255f).coerceIn(0f, 1f)
          } else {
            yGrid[idx] = 0.5f
            uGrid[idx] = 0.5f
            vGrid[idx] = 0.5f
          }
        }
      }
    } else {
      val yPlane = planes[0]
      val uPlane = planes.getOrNull(1)
      val vPlane = planes.getOrNull(2)

      val yBuf = yPlane.buffer
      val yRowStride = yPlane.rowStride
      val yPixelStride = yPlane.pixelStride

      val uBuf = uPlane?.buffer
      val uRowStride = uPlane?.rowStride ?: 0
      val uPixelStride = uPlane?.pixelStride ?: 0

      val vBuf = vPlane?.buffer
      val vRowStride = vPlane?.rowStride ?: 0
      val vPixelStride = vPlane?.pixelStride ?: 0

      for (gy in 0 until rows) {
        val vNorm = (gy + 0.5f) / rows
        for (gx in 0 until cols) {
          val uRaw = (gx + 0.5f) / cols
          val uNorm = if (mirrorHorizontal) 1f - uRaw else uRaw

          val (nx, ny) =
            when (rotationDegrees) {
              90 -> vNorm to (1f - uNorm)
              180 -> (1f - uNorm) to (1f - vNorm)
              270 -> (1f - vNorm) to uNorm
              else -> uNorm to vNorm
            }

          val ix = (nx * (imgW - 1)).toInt().coerceIn(0, imgW - 1)
          val iy = (ny * (imgH - 1)).toInt().coerceIn(0, imgH - 1)
          val idx = gy * cols + gx

          val yIndex = iy * yRowStride + ix * yPixelStride
          yGrid[idx] =
            if (yIndex in 0 until yBuf.limit()) (yBuf.get(yIndex).toInt() and 0xFF) / 255f else 0.5f

          val uvX = ix / 2
          val uvY = iy / 2
          if (uBuf != null && vBuf != null) {
            val uIndex = uvY * uRowStride + uvX * uPixelStride
            val vIndex = uvY * vRowStride + uvX * vPixelStride
            uGrid[idx] =
              if (uIndex in 0 until uBuf.limit()) (uBuf.get(uIndex).toInt() and 0xFF) / 255f
              else 0.5f
            vGrid[idx] =
              if (vIndex in 0 until vBuf.limit()) (vBuf.get(vIndex).toInt() and 0xFF) / 255f
              else 0.5f
          } else {
            uGrid[idx] = 0.5f
            vGrid[idx] = 0.5f
          }
        }
      }
    }

    return analyzeGrids(
      yGrid = yGrid,
      uGrid = uGrid,
      vGrid = vGrid,
      sensitivity = sensitivity,
      enableSkinMask = enableSkinMask,
      hardwareProximityNear = hardwareProximityNear,
      nowMs = nowMs,
    )
  }

  /**
   * Unit-testable grid-level segmentation combining adaptive background subtraction,
   * global luma flicker compensation, and YCbCr skin likelihood weighting.
   */
  fun analyzeGrids(
    yGrid: FloatArray,
    uGrid: FloatArray,
    vGrid: FloatArray,
    sensitivity: Float,
    enableSkinMask: Boolean,
    hardwareProximityNear: Boolean,
    nowMs: Long,
  ): YuvSegmentationResult {
    if (yGrid.size != cellCount || uGrid.size != cellCount || vGrid.size != cellCount) {
      return emptyResult()
    }

    var sumLuma = 0f
    var sumSq = 0f
    for (i in 0 until cellCount) {
      val y = yGrid[i]
      sumLuma += y
      sumSq += y * y
    }
    val n = cellCount.toFloat()
    val meanLuma = sumLuma / n
    val contrast = sqrt(max(0f, (sumSq / n) - (meanLuma * meanLuma)))

    if (emaLuma < 0f) {
      emaLuma = meanLuma
      emaContrast = contrast
    }

    val contrastRatio = if (emaContrast > 0.03f) contrast / emaContrast else 1f
    val lumaDrop = emaLuma - meanLuma
    val opticalCovered =
      (contrast < 0.045f && meanLuma < 0.22f && lumaDrop > 0.07f) ||
        (contrastRatio < 0.35f && meanLuma < 0.19f)
    val isCovered =
      if (hardwareProximityNear) {
        contrast < 0.08f || meanLuma < 0.30f || opticalCovered
      } else {
        opticalCovered
      }

    if (isCovered) {
      if (!hardwareProximityNear) {
        if (opticalCoverStartMs < 0L) opticalCoverStartMs = nowMs
        if (nowMs - opticalCoverStartMs > 2500L) {
          emaLuma = emaLuma * 0.80f + meanLuma * 0.20f
          emaContrast = emaContrast * 0.80f + contrast * 0.20f
        }
      } else {
        opticalCoverStartMs = -1L
      }
      yGrid.copyInto(prevYArr)
      hasPrevY = true
      centroidHistory.clear()
      return YuvSegmentationResult(
        meanLuma = meanLuma,
        contrast = contrast,
        isCovered = true,
        foregroundCentroid = null,
        foregroundBounds = null,
        foregroundRatio = 0f,
        motionDx = 0f,
        motionDy = 0f,
        motionEnergy = 0f,
        rawCentroidMoved = false,
      )
    }

    opticalCoverStartMs = -1L
    emaLuma = emaLuma * 0.96f + meanLuma * 0.04f
    emaContrast = emaContrast * 0.96f + contrast * 0.04f

    val bgYArr = bgY
    val bgUArr = bgU
    val bgVArr = bgV
    if (bgYArr == null || bgUArr == null || bgVArr == null) {
      bgY = yGrid.copyOf()
      bgU = uGrid.copyOf()
      bgV = vGrid.copyOf()
      yGrid.copyInto(prevYArr)
      hasPrevY = true
      return YuvSegmentationResult(
        meanLuma = meanLuma,
        contrast = contrast,
        isCovered = false,
        foregroundCentroid = null,
        foregroundBounds = null,
        foregroundRatio = 0f,
        motionDx = 0f,
        motionDy = 0f,
        motionEnergy = 0f,
        rawCentroidMoved = false,
      )
    }

    // Global room brightness flicker compensation (mean Y offset relative to background)
    var bgMeanY = 0f
    for (i in 0 until cellCount) bgMeanY += bgYArr[i]
    bgMeanY /= n
    val globalYShift = meanLuma - bgMeanY

    var fgWeightSum = 0f
    var fgCxSum = 0f
    var fgCySum = 0f
    var fgCount = 0
    var minX = 1f
    var minY = 1f
    var maxX = 0f
    var maxY = 0f

    var motionWeightSum = 0f
    var motionCxSum = 0f
    var motionCySum = 0f

    val fgThresh = 0.14f - sensitivity.coerceIn(0f, 1f) * 0.04f
    val temporalDiffThresh = 0.075f - sensitivity.coerceIn(0f, 1f) * 0.025f

    for (gy in 0 until rows) {
      val ny = (gy + 0.5f) / rows
      for (gx in 0 until cols) {
        val nx = (gx + 0.5f) / cols
        val i = gy * cols + gx

        val y = yGrid[i]
        val u = uGrid[i]
        val v = vGrid[i]

        // Normalized YCbCr difference with global flicker subtracted from Y
        val dyBg = abs((y - bgYArr[i]) - globalYShift * 0.7f)
        val duBg = abs(u - bgUArr[i])
        val dvBg = abs(v - bgVArr[i])
        val bgDelta = dyBg * 0.55f + (duBg + dvBg) * 1.15f

        // Skin tone likelihood in normalized YCbCr [0..1]:
        // Classic skin range: Cb (~U) in [77..132]/255 => [0.30..0.52], Cr (~V) in [133..178]/255 => [0.52..0.70]
        val skinScore = if (enableSkinMask) computeSkinLikelihood(y, u, v) else 0.6f

        // Temporal frame-to-frame motion gated by skin + background delta
        val frameDiff = if (hasPrevY) abs(y - prevYArr[i]) else 0f

        // Weighted foreground score rejects background objects/curtains when skin mask is enabled
        val fgScore =
          if (enableSkinMask) {
            (bgDelta * (0.45f + 0.85f * skinScore)) + (skinScore * 0.06f)
          } else {
            bgDelta
          }

        val isForeground = fgScore > fgThresh && (!enableSkinMask || skinScore > 0.22f || bgDelta > fgThresh * 1.45f)
        if (isForeground) {
          fgCount++
          val w = fgScore
          fgWeightSum += w
          fgCxSum += w * nx
          fgCySum += w * ny
          if (nx < minX) minX = nx
          if (ny < minY) minY = ny
          if (nx > maxX) maxX = nx
          if (ny > maxY) maxY = ny
          // Slow background update for foreground so a held palm stays segmented
          bgYArr[i] = bgYArr[i] * 0.995f + y * 0.005f
          bgUArr[i] = bgUArr[i] * 0.995f + u * 0.005f
          bgVArr[i] = bgVArr[i] * 0.995f + v * 0.005f
        } else {
          // Fast adaptation for stationary background + global lighting shifts
          bgYArr[i] = bgYArr[i] * 0.93f + y * 0.07f
          bgUArr[i] = bgUArr[i] * 0.93f + u * 0.07f
          bgVArr[i] = bgVArr[i] * 0.93f + v * 0.07f
        }

        val gatedFrameDiff =
          if (enableSkinMask) {
            frameDiff * (0.35f + 0.95f * skinScore) * (if (isForeground) 1.2f else 0.55f)
          } else {
            frameDiff
          }
        if (gatedFrameDiff > temporalDiffThresh) {
          motionWeightSum += gatedFrameDiff
          motionCxSum += gatedFrameDiff * nx
          motionCySum += gatedFrameDiff * ny
        }
      }
    }
    yGrid.copyInto(prevYArr)
    hasPrevY = true

    val fgRatio = fgCount / n
    val fgCentroid =
      if (fgCount >= 4 && fgWeightSum > 0.001f) {
        NormalizedPoint((fgCxSum / fgWeightSum).coerceIn(0f, 1f), (fgCySum / fgWeightSum).coerceIn(0f, 1f))
      } else {
        null
      }
    val fgBounds =
      if (fgCount >= 6 && maxX > minX && maxY > minY) {
        val padX = 1f / cols
        val padY = 1f / rows
        NormalizedRect(
          left = (minX - padX).coerceIn(0f, 1f),
          top = (minY - padY).coerceIn(0f, 1f),
          right = (maxX + padX).coerceIn(0f, 1f),
          bottom = (maxY + padY).coerceIn(0f, 1f),
        )
      } else {
        null
      }

    val motionEnergy = (motionWeightSum / (n * 0.13f)).coerceIn(0f, 1f)
    var motionDx = 0f
    var motionDy = 0f
    var centroidMoved = false

    if (motionEnergy >= 0.12f && motionWeightSum > 0.001f) {
      val mCx = motionCxSum / motionWeightSum
      val mCy = motionCySum / motionWeightSum
      centroidHistory.addLast(nowMs to PointF(mCx, mCy))
      while (centroidHistory.isNotEmpty() && nowMs - centroidHistory.first().first > 340L) {
        centroidHistory.removeFirst()
      }
      if (centroidHistory.size >= 3) {
        val first = centroidHistory.first()
        val last = centroidHistory.last()
        val dt = last.first - first.first
        if (dt in 85L..340L) {
          motionDx = last.second.x - first.second.x
          motionDy = last.second.y - first.second.y
          centroidMoved = true
        }
      }
    } else {
      while (centroidHistory.isNotEmpty() && nowMs - centroidHistory.first().first > 360L) {
        centroidHistory.removeFirst()
      }
    }

    return YuvSegmentationResult(
      meanLuma = meanLuma,
      contrast = contrast,
      isCovered = false,
      foregroundCentroid = fgCentroid,
      foregroundBounds = fgBounds,
      foregroundRatio = fgRatio,
      motionDx = motionDx,
      motionDy = motionDy,
      motionEnergy = motionEnergy,
      rawCentroidMoved = centroidMoved,
    )
  }

  fun clearMotionTrail() {
    centroidHistory.clear()
  }

  companion object {
    /**
     * Converts 8-bit RGB channels [0..255] into normalized ITU-R BT.601 YCbCr [0..1],
     * matching computeSkinLikelihood (Cb ~ U around 0.415, Cr ~ V around 0.605 for skin).
     */
    fun rgbaPixelToYCbCr(r: Int, g: Int, b: Int): Triple<Float, Float, Float> {
      val y = ((0.299f * r + 0.587f * g + 0.114f * b) / 255f).coerceIn(0f, 1f)
      val cb = ((128f - 0.168736f * r - 0.331264f * g + 0.5f * b) / 255f).coerceIn(0f, 1f)
      val cr = ((128f + 0.5f * r - 0.418688f * g - 0.081312f * b) / 255f).coerceIn(0f, 1f)
      return Triple(y, cb, cr)
    }

    /**
     * Soft normalized YCbCr skin gamut likelihood [0f..1f].
     * U (~Cb) centered around 0.41 ([77..132]/255), V (~Cr) centered around 0.60 ([133..178]/255).
     */
    fun computeSkinLikelihood(y: Float, u: Float, v: Float): Float {
      if (y < 0.08f) return 0f
      val uDist = abs(u - 0.415f) / 0.13f
      val vDist = abs(v - 0.605f) / 0.12f
      val chromaScore = max(0f, 1f - 0.5f * (uDist * uDist + vDist * vDist))
      val lumaBoost = if (y in 0.14f..0.92f) 1f else 0.65f
      return (chromaScore * lumaBoost).coerceIn(0f, 1f)
    }

    private fun emptyResult() =
      YuvSegmentationResult(
        meanLuma = 0.5f,
        contrast = 0.2f,
        isCovered = false,
        foregroundCentroid = null,
        foregroundBounds = null,
        foregroundRatio = 0f,
        motionDx = 0f,
        motionDy = 0f,
        motionEnergy = 0f,
        rawCentroidMoved = false,
      )
  }
}
