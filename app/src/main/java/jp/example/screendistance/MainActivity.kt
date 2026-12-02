package jp.example.screendistance

import android.Manifest
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import kotlin.math.roundToInt

class MainActivity : ComponentActivity() {
    private val prefs by lazy { getSharedPreferences("distance_settings", MODE_PRIVATE) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { ScreenDistanceSettings() }
    }

    @Composable
    private fun ScreenDistanceSettings() {
        var enabled by remember { mutableStateOf(false) }
        var distance by remember { mutableStateOf<Float?>(null) }
        var threshold by remember { mutableFloatStateOf(prefs.getFloat("threshold", 30f)) }
        var seconds by remember { mutableFloatStateOf(prefs.getFloat("seconds", 10f).coerceIn(1f, 300f)) }
        var permissionMessage by remember { mutableStateOf("") }

        val cameraPermission = rememberLauncherForActivityResult(
            ActivityResultContracts.RequestPermission()
        ) { granted ->
            if (granted) permissionMessage = "カメラ権限を許可しました。「監視」をONにしてください。"
            else permissionMessage = "カメラ権限が必要です。"
        }

        val notificationPermission = rememberLauncherForActivityResult(
            ActivityResultContracts.RequestPermission()
        ) { }

        DisposableEffect(Unit) {
            val receiver = object : BroadcastReceiver() {
                override fun onReceive(context: Context?, intent: Intent?) {
                    if (intent?.action == DistanceMonitorService.ACTION_DISTANCE) {
                        distance = intent.getFloatExtra(DistanceMonitorService.EXTRA_DISTANCE, -1f)
                            .takeIf { it > 0f }
                    }
                }
            }
            ContextCompat.registerReceiver(
                this@MainActivity, receiver,
                IntentFilter(DistanceMonitorService.ACTION_DISTANCE),
                ContextCompat.RECEIVER_NOT_EXPORTED
            )
            onDispose { unregisterReceiver(receiver) }
        }

        fun startMonitoring() {
            if (Build.VERSION.SDK_INT >= 23 && !Settings.canDrawOverlays(this@MainActivity)) {
                permissionMessage = "次の画面で「他のアプリの上に重ねて表示」を許可してください。"
                startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    Uri.parse("package:$packageName")))
                return
            }
            if (checkSelfPermission(Manifest.permission.CAMERA) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
                cameraPermission.launch(Manifest.permission.CAMERA)
                return
            }
            if (Build.VERSION.SDK_INT >= 33 &&
                checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
                notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
            prefs.edit().putFloat("threshold", threshold).putFloat("seconds", seconds).apply()
            ContextCompat.startForegroundService(
                this@MainActivity,
                Intent(this@MainActivity, DistanceMonitorService::class.java)
            )
            enabled = true
            permissionMessage = "監視を開始しました。"
        }

        fun stopMonitoring() {
            stopService(Intent(this@MainActivity, DistanceMonitorService::class.java))
            enabled = false
            distance = null
            permissionMessage = "監視を停止しました。"
        }

        val pulseTransition = rememberInfiniteTransition(label = "headerPulse")
        val pulse by pulseTransition.animateFloat(
            initialValue = 0.96f,
            targetValue = 1.04f,
            animationSpec = infiniteRepeatable(
                animation = tween(1300),
                repeatMode = RepeatMode.Reverse
            ),
            label = "headerPulseScale"
        )
        val animatedDistance by animateFloatAsState(
            targetValue = distance ?: 0f,
            animationSpec = tween(350),
            label = "distanceNumber"
        )

        MaterialTheme(
            colorScheme = lightColorScheme(
                primary = Color(0xFF087BFF),
                background = Color(0xFFF4F4F6),
                surface = Color.White
            )
        ) {
            Box(
                Modifier.fillMaxSize().background(
                    Brush.verticalGradient(listOf(Color(0xFFF8F8FA), Color(0xFFEDEEF1)))
                )
            ) {
                Column(
                    Modifier.fillMaxWidth().align(Alignment.TopCenter).padding(horizontal = 24.dp)
                        .padding(top = 54.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Text(
                        "↔",
                        color = Color(0xFF087BFF),
                        fontSize = 62.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.graphicsLayer(scaleX = pulse, scaleY = pulse)
                    )
                    Text("画面との距離", fontSize = 29.sp, fontWeight = FontWeight.Bold, color = Color.Black)
                    Spacer(Modifier.height(8.dp))
                    Text(
                        "スマートフォンを顔から適切な距離に保ち、目を休めましょう。",
                        fontSize = 14.sp, color = Color.DarkGray
                    )
                    Spacer(Modifier.height(28.dp))

                    Card(
                        modifier = Modifier.fillMaxWidth().animateContentSize(),
                        shape = RoundedCornerShape(24.dp),
                        colors = CardDefaults.cardColors(containerColor = Color.White.copy(alpha = .90f))
                    ) {
                        Column(Modifier.padding(22.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Column(Modifier.weight(1f)) {
                                    Text("距離の監視", fontSize = 19.sp, fontWeight = FontWeight.SemiBold)
                                    Text(if (enabled) "監視中" else "停止中", color = Color.Gray, fontSize = 13.sp)
                                }
                                Switch(
                                    checked = enabled,
                                    onCheckedChange = { if (it) startMonitoring() else stopMonitoring() }
                                )
                            }
                            Spacer(Modifier.height(18.dp))
                            Text("現在の推定距離", color = Color.Gray, fontSize = 14.sp)
                            Row(verticalAlignment = Alignment.Bottom) {
                                Text(
                                    if (distance == null) "--" else "%.1f".format(animatedDistance),
                                    fontSize = 48.sp,
                                    fontWeight = FontWeight.Light
                                )
                                Spacer(Modifier.width(6.dp))
                                Text("cm", fontSize = 18.sp, color = Color.Gray,
                                    modifier = Modifier.padding(bottom = 8.dp))
                            }
                            Text(
                                if (distance == null) "顔を正面に向けると測定しやすくなります。"
                                else "カメラで顔との距離を測定しています。",
                                color = Color.Gray, fontSize = 12.sp
                            )
                        }
                    }

                    Spacer(Modifier.height(18.dp))
                    Card(
                        modifier = Modifier.fillMaxWidth().animateContentSize(),
                        shape = RoundedCornerShape(24.dp),
                        colors = CardDefaults.cardColors(containerColor = Color.White.copy(alpha = .90f))
                    ) {
                        Column(Modifier.padding(22.dp)) {
                            Text("警告の設定", fontSize = 19.sp, fontWeight = FontWeight.SemiBold)
                            Spacer(Modifier.height(20.dp))
                            Row {
                                Text("距離のしきい値", Modifier.weight(1f))
                                Text("${threshold.roundToInt()} cm", color = Color(0xFF087BFF), fontWeight = FontWeight.Bold)
                            }
                            Slider(
                                value = threshold,
                                onValueChange = {
                                    threshold = it
                                    prefs.edit().putFloat("threshold", it).apply()
                                },
                                valueRange = 20f..50f,
                                steps = 29
                            )
                            Spacer(Modifier.height(8.dp))
                            Row {
                                Text("警告までの継続時間", Modifier.weight(1f))
                                Text("${seconds.roundToInt()} 秒", color = Color(0xFF087BFF), fontWeight = FontWeight.Bold)
                            }
                            Slider(
                                value = seconds,
                                onValueChange = {
                                    seconds = it
                                    prefs.edit().putFloat("seconds", it).apply()
                                },
                                valueRange = 1f..300f,
                                steps = 298
                            )
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                Text("1秒", color = Color.Gray, fontSize = 11.sp)
                                Text("300秒", color = Color.Gray, fontSize = 11.sp)
                            }
                        }
                    }
                    if (permissionMessage.isNotBlank()) {
                        Spacer(Modifier.height(14.dp))
                        Text(permissionMessage, color = Color(0xFF555555), fontSize = 12.sp)
                    }
                    Spacer(Modifier.height(20.dp))
                    Text(
                        "距離はカメラ画像からの推定値です。測定結果には個人差や端末差があります。",
                        color = Color.Gray, fontSize = 11.sp
                    )
                }
            }
        }
    }
}
