
package jp.example.screendistance

import android.content.Context
import android.hardware.camera2.CameraCharacteristics
import android.util.SizeF
import androidx.camera.camera2.interop.Camera2CameraInfo
import androidx.camera.core.CameraInfo
import androidx.camera.core.ExperimentalGetImage
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.face.Face
import com.google.mlkit.vision.face.FaceDetection
import com.google.mlkit.vision.face.FaceDetectorOptions
import com.google.mlkit.vision.face.FaceLandmark
import java.util.ArrayDeque
import kotlin.math.hypot

class FaceDistanceAnalyzer(
    private val context: Context,
    private val onDistance: (Float?) -> Unit
) : ImageAnalysis.Analyzer {

    companion object {
        private const val IPD_MM = 63f
        private const val FACE_WIDTH_MM = 140f
        private const val MAX_DISTANCE_MM = 2500f
    }

    private val detector by lazy {
        FaceDetection.getClient(
            FaceDetectorOptions.Builder()
                .setPerformanceMode(
                    FaceDetectorOptions.PERFORMANCE_MODE_FAST
                )
                .setLandmarkMode(
                    FaceDetectorOptions.LANDMARK_MODE_ALL
                )
                .setMinFaceSize(0.12f)
                .enableTracking()
                .build()
        )
    }

    // 参考プロジェクトと同じ初期値
    private var focalMm = 3.5f
    private var sensorW = 4.0f
    private var sensorH = 3.0f

    private var smoothedMm = -1f

    private val samples = ArrayDeque<Float>()
    private val maxSamples = 5

    @OptIn(ExperimentalGetImage::class)
    override fun analyze(imageProxy: ImageProxy) {

        val media = imageProxy.image

        if (media == null) {
            imageProxy.close()
            return
        }

        val w = imageProxy.width
        val h = imageProxy.height
        val rotation = imageProxy.imageInfo.rotationDegrees

        val input = InputImage.fromMediaImage(
            media,
            rotation
        )

        detector.process(input)
            .addOnSuccessListener { faces ->

                val face = faces.maxByOrNull {
                    it.boundingBox.width().toLong() *
                            it.boundingBox.height()
                }

                if (face == null) {
                    resetMeasurement()
                    return@addOnSuccessListener
                }

                val left = face.getLandmark(
                    FaceLandmark.LEFT_EYE
                )

                val right = face.getLandmark(
                    FaceLandmark.RIGHT_EYE
                )

                var distanceMm = -1f

                // ① 左右の目を使った計算
                if (left != null && right != null) {

                    val eyeDistance = hypot(
                        (left.position.x - right.position.x).toDouble(),
                        (left.position.y - right.position.y).toDouble()
                    ).toFloat()

                    if (eyeDistance > 4f) {
                        distanceMm = calculateDistance(
                            eyeDistance, w, h,
                            rotation, IPD_MM
                        )
                    }
                }

                // ② 目が検出できない場合は顔幅を使用
                if (distanceMm <= 0f) {

                    distanceMm = calculateDistance(
                        face.boundingBox.width().toFloat(),
                        w, h,
                        rotation,
                        FACE_WIDTH_MM
                    )
                }

                if (
                    distanceMm <= 0f ||
                    distanceMm > MAX_DISTANCE_MM
                ) {
                    resetMeasurement()
                    return@addOnSuccessListener
                }

                // 校正係数
                val calibration = context
                    .getSharedPreferences(
                        "distance_settings",
                        Context.MODE_PRIVATE
                    )
                    .getFloat("calibration", 1.0f)

                distanceMm *= calibration

                // EMAによる安定化
                smoothedMm =
                    if (smoothedMm < 0f) {
                        distanceMm
                    } else {
                        smoothedMm * 0.7f +
                                distanceMm * 0.3f
                    }

                synchronized(samples) {
                    samples.addLast(smoothedMm)

                    while (samples.size > maxSamples) {
                        samples.removeFirst()
                    }

                    val average = samples.average().toFloat()

                    onDistance(average / 10f)
                }
            }
            .addOnFailureListener {
                resetMeasurement()
            }
            .addOnCompleteListener {
                imageProxy.close()
            }
    }

    private fun calculateDistance(
        sizePx: Float,
        frameW: Int,
        frameH: Int,
        rotation: Int,
        realSizeMm: Float
    ): Float {

        if (sizePx <= 1f) return -1f

        val focalPx =
            if (rotation == 90 || rotation == 270) {
                focalMm * frameH / sensorH
            } else {
                focalMm * frameW / sensorW
            }

        return focalPx * realSizeMm / sizePx
    }

    fun setCameraInfo(
        cameraInfo: CameraInfo,
        imageWidth: Int,
        imageHeight: Int
    ) {
        try {
            val info = Camera2CameraInfo.from(cameraInfo)

            val focal = info.getCameraCharacteristic(
                CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS
            )?.firstOrNull()

            val sensor: SizeF? =
                info.getCameraCharacteristic(
                    CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE
                )

            if (focal != null && focal > 0f) {
                focalMm = focal
            }

            if (
                sensor != null &&
                sensor.width > 0f &&
                sensor.height > 0f
            ) {
                sensorW = sensor.width
                sensorH = sensor.height
            }

            android.util.Log.d(
                "FaceDistance",
                "focal=$focalMm sensor=${sensorW}x$sensorH image=${imageWidth}x$imageHeight"
            )

        } catch (e: Exception) {

            android.util.Log.e(
                "FaceDistance",
                "Camera parameters unavailable; using defaults",
                e
            )
        }
    }

    private fun resetMeasurement() {
        synchronized(samples) {
            samples.clear()
        }
        smoothedMm = -1f
        onDistance(null)
    }

    fun close() {
        detector.close()
    }
}
