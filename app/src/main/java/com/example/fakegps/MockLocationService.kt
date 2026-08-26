package com.example.fakegps

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.location.Criteria
import android.location.Location
import android.location.LocationManager
import android.location.LocationProvider
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import androidx.core.app.NotificationCompat

/**
 * 模拟位置前台服务：
 *  - 通过 LocationManager.addTestProvider 注册 GPS / NETWORK 测试 Provider
 *  - 周期（1s）调用 setTestProviderLocation 注入位置，保证被其它 App 读取时为“新鲜”数据
 *  - 摇杆激活时按方向连续移动当前点
 *  - 以带通知的前台服务保活，MIUI 后台不易被杀
 */
class MockLocationService : Service() {

    companion object {
        const val ACTION_START = "com.example.fakegps.ACTION_START"
        const val ACTION_STOP = "com.example.fakegps.ACTION_STOP"
        const val ACTION_SET = "com.example.fakegps.ACTION_SET"
        const val ACTION_JOYSTICK = "com.example.fakegps.ACTION_JOYSTICK"
        const val EXTRA_LAT = "lat"
        const val EXTRA_LNG = "lng"
        const val EXTRA_NX = "nx"
        const val EXTRA_NY = "ny"
        const val EXTRA_ACTIVE = "active"
        const val STATUS_ACTION = "com.example.fakegps.STATUS"

        private const val NOTIF_ID = 1001
        private const val CHANNEL_ID = "mock_location_channel"
        private const val MOVE_STEP_METERS = 30.0   // 摇杆每 tick 移动距离（米，满推速度≈30m/s，可据需调整）
        private const val TICK_MS = 1000L
    }

    // 需要被 mock 的全部 provider：GPS + NETWORK
    // 注：PASSIVE_PROVIDER 是系统保留 provider，不可用 addTestProvider 覆盖（会抛
    // IllegalArgumentException 导致整个 startMock 失败）——它只转发 GPS/网络 provider
    // 的位置，mock 好下面两个后自然会被它转发，无需也不能单独 mock。
    private val mockProviders = arrayOf(
        LocationManager.GPS_PROVIDER,
        LocationManager.NETWORK_PROVIDER
    )

    private lateinit var locationManager: LocationManager
    private var running = false
    private var joyActive = false
    private var joyNx = 0f
    private var joyNy = 0f
    private var curLat = 39.9087
    private var curLng = 116.3975
    private val handler = Handler(Looper.getMainLooper())
    private val ticker = object : Runnable {
        override fun run() {
            if (!running) return
            if (joyActive) moveByJoystick()
            publishLocation()
            handler.postDelayed(this, TICK_MS)
        }
    }

    override fun onCreate() {
        super.onCreate()
        locationManager = getSystemService(Context.LOCATION_SERVICE) as LocationManager
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> {
                curLat = intent.getDoubleExtra(EXTRA_LAT, curLat)
                curLng = intent.getDoubleExtra(EXTRA_LNG, curLng)
                startMock()
            }
            ACTION_STOP -> stopByUser()
            ACTION_SET -> {
                curLat = intent.getDoubleExtra(EXTRA_LAT, curLat)
                curLng = intent.getDoubleExtra(EXTRA_LNG, curLng)
                joyActive = false
                if (running) publishLocation()
            }
            ACTION_JOYSTICK -> {
                joyActive = intent.getBooleanExtra(EXTRA_ACTIVE, false)
                joyNx = intent.getFloatExtra(EXTRA_NX, 0f)
                joyNy = intent.getFloatExtra(EXTRA_NY, 0f)
                if (running && joyActive) publishLocation()
            }
        }
        return START_STICKY
    }

    private fun startMock() {
        if (running) return
        // 必须先进入前台，否则 startForegroundService 会因未调用 startForeground 而崩溃
        ensureForeground()
        try {
            for (p in mockProviders) setupProvider(p)
        } catch (e: SecurityException) {
            // 未被选为“模拟位置信息应用”
            sendStatus("ERROR_MOCK_PERMISSION")
            shutdown()
            return
        } catch (e: Exception) {
            sendStatus("ERROR: ${e.message}")
            shutdown()
            return
        }
        running = true
        handler.post(ticker)
        sendStatus("RUNNING")
    }

    private fun setupProvider(provider: String) {
        // NETWORK provider 用 COARSE 精度更贴近真实网络定位，避免被按精度过滤
        val accuracy = if (provider == LocationManager.NETWORK_PROVIDER)
            Criteria.ACCURACY_COARSE else Criteria.ACCURACY_FINE
        try { locationManager.removeTestProvider(provider) } catch (_: Exception) {}
        locationManager.addTestProvider(
            provider,
            false, false, false, false, true, true, true,
            Criteria.POWER_LOW, accuracy
        )
        locationManager.setTestProviderEnabled(provider, true)
        try {
            locationManager.setTestProviderStatus(
                provider, LocationProvider.AVAILABLE, null, System.currentTimeMillis()
            )
        } catch (_: Exception) {}
    }

    private fun publishLocation() {
        if (!running) return
        for (provider in mockProviders) {
            try {
                val loc = Location(provider).apply {
                    latitude = curLat
                    longitude = curLng
                    altitude = 0.0
                    speed = 0f
                    bearing = 0f
                    accuracy = 1.0f
                    time = System.currentTimeMillis()
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.JELLY_BEAN_MR1) {
                        elapsedRealtimeNanos = SystemClock.elapsedRealtimeNanos()
                    }
                }
                locationManager.setTestProviderLocation(provider, loc)
            } catch (e: SecurityException) {
                sendStatus("ERROR_MOCK_PERMISSION")
                shutdown()
                return
            } catch (_: Exception) {}
        }
        // 把当前（可能被摇杆移动的）坐标广播回 Activity，使界面红点与输入框实时跟随
        sendStatus("RUNNING")
    }

    private fun moveByJoystick() {
        val metersPerDegLat = 111320.0
        val latRad = Math.toRadians(curLat)
        val metersPerDegLng = 111320.0 * Math.cos(latRad)
        curLat += (joyNy * MOVE_STEP_METERS) / metersPerDegLat
        curLng += (joyNx * MOVE_STEP_METERS) / metersPerDegLng
    }

    private fun stopByUser() {
        sendStatus("STOPPED")
        shutdown()
    }

    private fun shutdown() {
        running = false
        joyActive = false
        handler.removeCallbacks(ticker)
        for (p in mockProviders) {
            try { locationManager.removeTestProvider(p) } catch (_: Exception) {}
        }
        try { stopForeground(true) } catch (_: Exception) {}
        stopSelf()
    }

    private fun ensureForeground() {
        createChannel()
        val notify = buildNotification("虚拟定位服务运行中")
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(NOTIF_ID, notify, ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION)
        } else {
            startForeground(NOTIF_ID, notify)
        }
    }

    private fun buildNotification(text: String): Notification {
        val intent = Intent(this, MainActivity::class.java)
        val pi = PendingIntent.getActivity(
            this, 0, intent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("虚拟定位 FakeGPS")
            .setContentText(text)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentIntent(pi)
            .setOngoing(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .build()
    }

    private fun createChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val chan = NotificationChannel(
                CHANNEL_ID, "模拟位置通知", NotificationManager.IMPORTANCE_LOW
            )
            getSystemService(NotificationManager::class.java).createNotificationChannel(chan)
        }
    }

    private fun sendStatus(msg: String) {
        // 小米/MIUI 会拦截「隐式广播」以省电，导致 Activity 收不到状态、按钮文案不切换。
        // 用 setPackage 把广播变成「显式发给本应用」，可稳定送达（同应用显式广播不被拦截）。
        val i = Intent(STATUS_ACTION).apply { setPackage(packageName) }
        i.putExtra("status", msg)
        i.putExtra("lat", curLat)
        i.putExtra("lng", curLng)
        sendBroadcast(i)
    }

    override fun onDestroy() {
        for (p in mockProviders) {
            try { locationManager.removeTestProvider(p) } catch (_: Exception) {}
        }
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
