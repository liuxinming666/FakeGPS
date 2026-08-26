package com.example.fakegps

import android.Manifest
import android.app.AlertDialog
import android.app.AppOpsManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.widget.*
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import org.osmdroid.config.Configuration
import org.osmdroid.events.MapEventsReceiver
import org.osmdroid.tileprovider.tilesource.TileSourceFactory
import org.osmdroid.util.GeoPoint
import org.osmdroid.views.MapView
import org.osmdroid.views.overlay.MapEventsOverlay
import org.osmdroid.views.overlay.Marker
import java.io.File

class MainActivity : AppCompatActivity() {

    // 不使用 viewBinding，改用 findViewById，避免 CI 环境下生成类不可见导致的编译失败
    private lateinit var map: MapView
    private lateinit var marker: Marker
    private lateinit var joystick: JoystickView
    private lateinit var statusText: TextView
    private lateinit var etLat: EditText
    private lateinit var etLng: EditText
    private lateinit var btnSetTarget: Button
    private lateinit var btnToggle: Button
    private lateinit var spinnerFav: Spinner
    private lateinit var btnSaveFav: Button
    private lateinit var btnDelFav: Button

    private var targetLat = 39.9087
    private var targetLng = 116.3975
    private var isRunning = false

    private val favManager by lazy { FavoritesManager(this) }
    private var pendingStart = false
    private var programmaticSelection = false

    private val statusReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            val status = intent?.getStringExtra("status") ?: return
            when {
                status == "RUNNING" -> { isRunning = true; refreshUI() }
                status == "STOPPED" -> { isRunning = false; refreshUI() }
                status.startsWith("ERROR") -> {
                    isRunning = false; refreshUI(); onServiceError(status)
                }
            }
            val lat = intent.getDoubleExtra("lat", Double.NaN)
            val lng = intent.getDoubleExtra("lng", Double.NaN)
            if (!lat.isNaN() && !lng.isNaN()) {
                targetLat = lat
                targetLng = lng
                etLat.setText("%.6f".format(lat))
                etLng.setText("%.6f".format(lng))
                marker.position = GeoPoint(lat, lng)
                map.invalidate()
            }
        }
    }

    private val permLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) {
        if (pendingStart) {
            pendingStart = false
            attemptStart()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        // 绑定视图
        map = findViewById(R.id.map)
        joystick = findViewById(R.id.joystick)
        statusText = findViewById(R.id.statusText)
        etLat = findViewById(R.id.etLat)
        etLng = findViewById(R.id.etLng)
        btnSetTarget = findViewById(R.id.btnSetTarget)
        btnToggle = findViewById(R.id.btnToggle)
        spinnerFav = findViewById(R.id.spinnerFav)
        btnSaveFav = findViewById(R.id.btnSaveFav)
        btnDelFav = findViewById(R.id.btnDelFav)

        // OSMDroid 配置：缓存放在应用私有目录，避免申请存储权限；无需谷歌服务
        Configuration.getInstance().load(this, getSharedPreferences("osmdroid", Context.MODE_PRIVATE))
        Configuration.getInstance().userAgentValue = packageName
        val cache = File(cacheDir, "osmdroid")
        cache.mkdirs()
        Configuration.getInstance().osmdroidBasePath = cache
        Configuration.getInstance().osmdroidTileCache = cache

        map.setTileSource(TileSourceFactory.MAPNIK)
        map.setMultiTouchControls(true)
        map.controller.setZoom(15)
        val start = GeoPoint(targetLat, targetLng)
        map.controller.setCenter(start)

        marker = Marker(map)
        marker.position = start
        marker.setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_BOTTOM)
        marker.title = "模拟位置"
        marker.isDraggable = true
        marker.setOnMarkerDragListener(object : Marker.OnMarkerDragListener {
            override fun onMarkerDrag(p0: Marker?) {}
            override fun onMarkerDragEnd(p0: Marker?) {
                p0?.position?.let { setTarget(it.latitude, it.longitude) }
            }
            override fun onMarkerDragStart(p0: Marker?) {}
        })
        map.overlays.add(marker)

        // 单击地图任意位置设为模拟点
        val events = MapEventsOverlay(object : MapEventsReceiver {
            override fun singleTapConfirmedHelper(p: GeoPoint): Boolean {
                setTarget(p.latitude, p.longitude)
                return true
            }
            override fun longPressHelper(p: GeoPoint): Boolean = false
        })
        map.overlays.add(events)

        etLat.setText("%.6f".format(targetLat))
        etLng.setText("%.6f".format(targetLng))

        btnSetTarget.setOnClickListener {
            val lat = etLat.text.toString().toDoubleOrNull()
            val lng = etLng.text.toString().toDoubleOrNull()
            if (lat != null && lng != null) setTarget(lat, lng)
            else Toast.makeText(this, "请输入有效的经纬度", Toast.LENGTH_SHORT).show()
        }

        btnToggle.setOnClickListener { onToggle() }

        joystick.onMove = { nx, ny, active ->
            val i = Intent(this, MockLocationService::class.java).apply {
                action = MockLocationService.ACTION_JOYSTICK
                putExtra(MockLocationService.EXTRA_NX, nx)
                putExtra(MockLocationService.EXTRA_NY, ny)
                putExtra(MockLocationService.EXTRA_ACTIVE, active)
            }
            startService(i)
        }

        setupFavorites()
        refreshUI()
    }

    private fun setTarget(lat: Double, lng: Double) {
        targetLat = lat
        targetLng = lng
        etLat.setText("%.6f".format(lat))
        etLng.setText("%.6f".format(lng))
        marker.position = GeoPoint(lat, lng)
        map.controller.animateTo(GeoPoint(lat, lng))
        map.invalidate()
        if (isRunning) {
            val i = Intent(this, MockLocationService::class.java).apply {
                action = MockLocationService.ACTION_SET
                putExtra(MockLocationService.EXTRA_LAT, lat)
                putExtra(MockLocationService.EXTRA_LNG, lng)
            }
            startService(i)
        }
    }

    private fun onToggle() {
        if (isRunning) {
            val i = Intent(this, MockLocationService::class.java).apply {
                action = MockLocationService.ACTION_STOP
            }
            startService(i)
        } else {
            ensurePermissionsThenStart()
        }
    }

    private fun ensurePermissionsThenStart() {
        val needed = mutableListOf<String>()
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION)
            != PackageManager.PERMISSION_GRANTED
        ) needed.add(Manifest.permission.ACCESS_FINE_LOCATION)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
            != PackageManager.PERMISSION_GRANTED
        ) needed.add(Manifest.permission.POST_NOTIFICATIONS)

        if (needed.isNotEmpty()) {
            pendingStart = true
            permLauncher.launch(needed.toTypedArray())
        } else {
            attemptStart()
        }
    }

    private fun attemptStart() {
        if (!isMockLocationApp()) {
            showMockHint()
            return
        }
        forceStart()
    }

    private fun forceStart() {
        val i = Intent(this, MockLocationService::class.java).apply {
            action = MockLocationService.ACTION_START
            putExtra(MockLocationService.EXTRA_LAT, targetLat)
            putExtra(MockLocationService.EXTRA_LNG, targetLng)
        }
        ContextCompat.startForegroundService(this, i)
    }

    /** 检测本应用是否已被选为“模拟位置信息应用”（MIUI 上可能返回不准，失败会在启动时报错兜底） */
    private fun isMockLocationApp(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            try {
                val appOps = getSystemService(Context.APP_OPS_SERVICE) as AppOpsManager
                val mode = appOps.unsafeCheckOpNoThrow(
                    AppOpsManager.OPSTR_MOCK_LOCATION,
                    android.os.Process.myUid(), packageName
                )
                mode == AppOpsManager.MODE_ALLOWED
            } catch (e: Exception) { false }
        } else {
            Settings.Secure.getString(contentResolver, Settings.Secure.ALLOW_MOCK_LOCATION) == "1"
        }
    }

    private fun showMockHint() {
        AlertDialog.Builder(this)
            .setTitle("未开启模拟位置权限")
            .setMessage(
                "请先在「开发者选项 → 选择模拟位置信息应用」中，把本应用设为模拟位置应用。\n\n" +
                "MIUI 额外注意：\n" +
                "1. 设置 → 更多设置 → 开发者选项 → 选择模拟位置信息应用 → 选「虚拟定位 FakeGPS」；\n" +
                "2. 部分 MIUI 版本需在开发者选项中关闭「MIUI 优化」后重启；\n" +
                "3. 应用设置 → 权限 → 定位设为「始终允许」；\n" +
                "4. 电量与性能 → 应用省电策略 → 设为「无限制」。"
            )
            .setPositiveButton("去开发者选项") { _, _ -> openDevSettings() }
            .setNegativeButton("仍然尝试启动") { _, _ -> forceStart() }
            .show()
    }

    private fun onServiceError(status: String) {
        if (status.contains("MOCK_PERMISSION")) {
            AlertDialog.Builder(this)
                .setTitle("模拟位置失败")
                .setMessage(
                    "系统拒绝注入模拟位置。请确认：\n" +
                    "1. 已在开发者选项把本应用设为「模拟位置信息应用」；\n" +
                    "2. 已授予定位权限；\n" +
                    "3. MIUI 已关闭 MIUI 优化并将应用设为无限制。\n\n可在开发者选项中重新设置。"
                )
                .setPositiveButton("去设置") { _, _ -> openDevSettings() }
                .setNegativeButton("知道了", null)
                .show()
        } else {
            Toast.makeText(this, status, Toast.LENGTH_LONG).show()
        }
    }

    private fun openDevSettings() {
        try {
            startActivity(Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS))
        } catch (e: Exception) {
            startActivity(Intent(Settings.ACTION_SETTINGS))
        }
    }

    private fun refreshUI() {
        btnToggle.text = if (isRunning) "停止模拟" else "开始模拟"
        statusText.text = if (isRunning) {
            "状态：模拟中 (${"%.5f".format(targetLat)}, ${"%.5f".format(targetLng)})"
        } else {
            "状态：未启动"
        }
    }

    private fun setupFavorites() {
        refreshFavSpinner()
        btnSaveFav.setOnClickListener {
            val defaultName = "点${favManager.getAll().size + 1}"
            val input = EditText(this)
            input.setText(defaultName)
            AlertDialog.Builder(this)
                .setTitle("收藏当前位置")
                .setView(input)
                .setPositiveButton("保存") { _, _ ->
                    val n = input.text.toString().ifBlank { defaultName }
                    favManager.save(Favorite(n, targetLat, targetLng))
                    refreshFavSpinner()
                    Toast.makeText(this, "已收藏 $n", Toast.LENGTH_SHORT).show()
                }
                .setNegativeButton("取消", null)
                .show()
        }
        btnDelFav.setOnClickListener {
            val pos = spinnerFav.selectedItemPosition
            val list = favManager.getAll()
            if (pos in list.indices) {
                favManager.remove(list[pos].name)
                refreshFavSpinner()
            }
        }
        spinnerFav.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(p: AdapterView<*>, v: android.view.View?, pos: Int, id: Long) {
                if (programmaticSelection) return
                val list = favManager.getAll()
                if (pos in list.indices) setTarget(list[pos].lat, list[pos].lng)
            }
            override fun onNothingSelected(p: AdapterView<*>) {}
        }
    }

    private fun refreshFavSpinner() {
        val list = favManager.getAll().map { it.name }
        val adapter = ArrayAdapter(this, android.R.layout.simple_spinner_item, list)
        adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
        programmaticSelection = true
        spinnerFav.adapter = adapter
        spinnerFav.post { programmaticSelection = false }
    }

    override fun onResume() {
        super.onResume()
        map.onResume()
        val filter = IntentFilter(MockLocationService.STATUS_ACTION)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(statusReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            registerReceiver(statusReceiver, filter)
        }
    }

    override fun onPause() {
        super.onPause()
        map.onPause()
        try { unregisterReceiver(statusReceiver) } catch (_: Exception) {}
    }

    override fun onDestroy() {
        super.onDestroy()
        map.onDetach()
    }
}
