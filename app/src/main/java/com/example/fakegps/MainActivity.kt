package com.example.fakegps

import android.Manifest
import android.app.AlertDialog
import android.app.AppOpsManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.widget.*
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.baidu.mapapi.map.*
import com.baidu.mapapi.model.LatLng

class MainActivity : AppCompatActivity() {

    // 不使用 viewBinding，改用 findViewById，避免 CI 环境下生成类不可见导致的编译失败
    private lateinit var mapView: MapView
    private lateinit var baiduMap: BaiduMap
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
    private var joyToastShown = false   // 防止一次拖拽过程中重复弹 Toast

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
                updateMarker(lat, lng)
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
        mapView = findViewById(R.id.map)
        // 百度 MapView 必须在 Activity.onCreate 中调用 onCreate，否则地图区域一直灰色/空白
        // 注意：Baidu SDK 8.2.0 的 onCreate 签名为 onCreate(Context, Bundle)，首参必须传 Context
        mapView.onCreate(this, savedInstanceState)
        baiduMap = mapView.map
        joystick = findViewById(R.id.joystick)
        statusText = findViewById(R.id.statusText)
        etLat = findViewById(R.id.etLat)
        etLng = findViewById(R.id.etLng)
        btnSetTarget = findViewById(R.id.btnSetTarget)
        btnToggle = findViewById(R.id.btnToggle)
        spinnerFav = findViewById(R.id.spinnerFav)
        btnSaveFav = findViewById(R.id.btnSaveFav)
        btnDelFav = findViewById(R.id.btnDelFav)

        // 初始标点：内部坐标统一为 WGS-84，显示前转为百度 BD-09
        val bd = wgs84ToBd09(targetLat, targetLng)
        marker = baiduMap.addOverlay(
            MarkerOptions()
                .position(LatLng(bd.first, bd.second))
                .icon(makeMarkerBitmap())
                .draggable(true)
        ) as Marker
        marker.title = "模拟位置"

        // 标点拖动结束 → 取 BD-09 转回 WGS-84
        baiduMap.setOnMarkerDragListener(object : BaiduMap.OnMarkerDragListener {
            override fun onMarkerDrag(p: Marker?) {}
            override fun onMarkerDragEnd(p: Marker?) {
                p?.position?.let { setTargetFromBd09(it.latitude, it.longitude) }
            }
            override fun onMarkerDragStart(p: Marker?) {}
        })

        // 单击地图任意位置设为模拟点
        baiduMap.setOnMapClickListener(object : BaiduMap.OnMapClickListener {
            override fun onMapClick(p: LatLng?) {
                p?.let { setTargetFromBd09(it.latitude, it.longitude) }
            }
            override fun onMapPoiClick(p: MapPoi?) { /* POI 点击不单独处理，统一交给 onMapClick */ }
        })

        baiduMap.setMapStatus(MapStatusUpdateFactory.newLatLngZoom(LatLng(bd.first, bd.second), 15f))

        etLat.setText("%.6f".format(targetLat))
        etLng.setText("%.6f".format(targetLng))

        btnSetTarget.setOnClickListener {
            val lat = etLat.text.toString().toDoubleOrNull()
            val lng = etLng.text.toString().toDoubleOrNull()
            if (lat != null && lng != null) {
                setTarget(lat, lng)
                // 显式反馈，避免“点了没反应”的错觉（红点移动可能不明显）
                Toast.makeText(this, "已设为目标点 (%.5f, %.5f)".format(lat, lng), Toast.LENGTH_SHORT).show()
            } else Toast.makeText(this, "请输入有效的经纬度", Toast.LENGTH_SHORT).show()
        }

        btnToggle.setOnClickListener { onToggle() }

        joystick.onMove = { nx, ny, active ->
            when {
                // 松手：重置提示标记，下次拖拽可再提示
                !active -> joyToastShown = false
                // 未在模拟中：摇杆无效，给出明确提示而非静默无反应
                !isRunning -> {
                    if (!joyToastShown) {
                        Toast.makeText(this, "摇杆仅在模拟运行中生效，请先点「开始模拟」", Toast.LENGTH_SHORT).show()
                        joyToastShown = true
                    }
                }
                // 运行中：提示一次后，把方向指令发给服务实时移动坐标
                else -> {
                    if (!joyToastShown) {
                        Toast.makeText(this, "摇杆已激活：拖动可移动模拟位置（上=北，右=东）", Toast.LENGTH_SHORT).show()
                        joyToastShown = true
                    }
                    val i = Intent(this, MockLocationService::class.java).apply {
                        action = MockLocationService.ACTION_JOYSTICK
                        putExtra(MockLocationService.EXTRA_NX, nx)
                        putExtra(MockLocationService.EXTRA_NY, ny)
                        putExtra(MockLocationService.EXTRA_ACTIVE, active)
                    }
                    startService(i)
                }
            }
        }

        setupFavorites()
        refreshUI()
    }

    /** 程序化生成红色圆点作为标点图标，避免依赖特定 drawable 资源（自适应图标无法被 fromResource 解码） */
    private fun makeMarkerBitmap(): BitmapDescriptor {
        val size = 48
        val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        val p = Paint().apply { color = Color.RED; isAntiAlias = true }
        c.drawCircle(size / 2f, size / 2f, size / 2f - 3, p)
        return BitmapDescriptorFactory.fromBitmap(bmp)
    }

    /** 用 WGS-84 坐标更新标点与地图中心（显示前转 BD-09） */
    private fun updateMarker(lat: Double, lng: Double) {
        val bd = wgs84ToBd09(lat, lng)
        marker.position = LatLng(bd.first, bd.second)
        baiduMap.setMapStatus(MapStatusUpdateFactory.newLatLng(LatLng(bd.first, bd.second)))
    }

    /** 设置目标点（参数为 WGS-84，与模拟注入保持一致，手填经纬度即真实 GPS 坐标） */
    private fun setTarget(lat: Double, lng: Double) {
        targetLat = lat
        targetLng = lng
        etLat.setText("%.6f".format(lat))
        etLng.setText("%.6f".format(lng))
        updateMarker(lat, lng)
        if (isRunning) {
            val i = Intent(this, MockLocationService::class.java).apply {
                action = MockLocationService.ACTION_SET
                putExtra(MockLocationService.EXTRA_LAT, lat)
                putExtra(MockLocationService.EXTRA_LNG, lng)
            }
            startService(i)
        }
    }

    /** 从地图点击/拖动得到的 BD-09 坐标，先转回 WGS-84 再设置 */
    private fun setTargetFromBd09(bdLat: Double, bdLng: Double) {
        val wgs = bd09ToWgs84(bdLat, bdLng)
        setTarget(wgs.first, wgs.second)
    }

    private fun onToggle() {
        if (isRunning) {
            // 即时反馈：点“停止”立刻给提示，后续由服务广播更新状态
            Toast.makeText(this, "正在停止模拟…", Toast.LENGTH_SHORT).show()
            val i = Intent(this, MockLocationService::class.java).apply {
                action = MockLocationService.ACTION_STOP
            }
            startService(i)
        } else {
            // 即时反馈：点“开始”立刻给提示，随后弹权限/模拟位置设置框或真正启动
            Toast.makeText(this, "正在启动模拟…", Toast.LENGTH_SHORT).show()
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
        // 乐观更新：点击「开始」即把状态置为运行中并刷新按钮/文案，不依赖状态广播的时序
        // （若服务随后真的失败，ERROR 广播会把状态改回并弹提示）
        isRunning = true
        refreshUI()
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
        mapView.onResume()
        val filter = IntentFilter(MockLocationService.STATUS_ACTION)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(statusReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            registerReceiver(statusReceiver, filter)
        }
    }

    override fun onPause() {
        super.onPause()
        mapView.onPause()
        try { unregisterReceiver(statusReceiver) } catch (_: Exception) {}
    }

    override fun onDestroy() {
        super.onDestroy()
        mapView.onDestroy()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        mapView.onSaveInstanceState(outState)
    }
}
