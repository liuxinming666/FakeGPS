package com.example.fakegps

import kotlin.math.*

/**
 * 坐标转换工具：本 App 内部统一使用 WGS-84（GPS 原始坐标，也是 Android Location 的坐标系），
 * 而百度地图底图使用 BD-09。两者在国内有约百米级偏移，因此需要互转以保证
 * “看图选点/标点显示”与“实际注入的模拟坐标”严丝合缝对齐。
 *
 * 算法为标准公开的 WGS-84 ↔ GCJ-02 ↔ BD-09 变换（GCJ-02 为中国国测局火星坐标）。
 * 仅对中国大陆范围内做偏移，海外坐标原样返回。
 */

private const val A = 6378245.0               // 长半轴
private const val EE = 0.00669342162296594323 // 偏心率平方

/** WGS-84 → BD-09，返回 (纬度, 经度) */
fun wgs84ToBd09(lat: Double, lng: Double): Pair<Double, Double> {
    val gcj = wgs84ToGcj02(lat, lng)
    return gcj02ToBd09(gcj.first, gcj.second)
}

/** BD-09 → WGS-84，返回 (纬度, 经度) */
fun bd09ToWgs84(lat: Double, lng: Double): Pair<Double, Double> {
    val gcj = bd09ToGcj02(lat, lng)
    return gcj02ToWgs84(gcj.first, gcj.second)
}

private fun wgs84ToGcj02(lat: Double, lng: Double): Pair<Double, Double> {
    if (outOfChina(lat, lng)) return Pair(lat, lng)
    var dLat = transformLat(lng - 105.0, lat - 35.0)
    var dLng = transformLng(lng - 105.0, lat - 35.0)
    val radLat = lat / 180.0 * PI
    var magic = sin(radLat)
    magic = 1 - EE * magic * magic
    val sqrtMagic = sqrt(magic)
    dLat = (dLat * 180.0) / ((A * (1 - EE)) / (magic * sqrtMagic) * PI)
    dLng = (dLng * 180.0) / (A / sqrtMagic * cos(radLat) * PI)
    return Pair(lat + dLat, lng + dLng)
}

private fun gcj02ToWgs84(lat: Double, lng: Double): Pair<Double, Double> {
    if (outOfChina(lat, lng)) return Pair(lat, lng)
    var dLat = transformLat(lng - 105.0, lat - 35.0)
    var dLng = transformLng(lng - 105.0, lat - 35.0)
    val radLat = lat / 180.0 * PI
    var magic = sin(radLat)
    magic = 1 - EE * magic * magic
    val sqrtMagic = sqrt(magic)
    dLat = (dLat * 180.0) / ((A * (1 - EE)) / (magic * sqrtMagic) * PI)
    dLng = (dLng * 180.0) / (A / sqrtMagic * cos(radLat) * PI)
    return Pair(lat - dLat, lng - dLng)
}

private fun gcj02ToBd09(lat: Double, lng: Double): Pair<Double, Double> {
    val x = lng
    val y = lat
    val z = sqrt(x * x + y * y) + 0.00002 * sin(y * PI * 3000.0 / 180.0)
    val theta = atan2(y, x) + 0.000003 * cos(x * PI * 3000.0 / 180.0)
    val bdLng = z * cos(theta) + 0.0065
    val bdLat = z * sin(theta) + 0.006
    return Pair(bdLat, bdLng)
}

private fun bd09ToGcj02(lat: Double, lng: Double): Pair<Double, Double> {
    val x = lng - 0.0065
    val y = lat - 0.006
    val z = sqrt(x * x + y * y) - 0.00002 * sin(y * PI * 3000.0 / 180.0)
    val theta = atan2(y, x) - 0.000003 * cos(x * PI * 3000.0 / 180.0)
    val gcjLng = z * cos(theta)
    val gcjLat = z * sin(theta)
    return Pair(gcjLat, gcjLng)
}

private fun transformLat(x: Double, y: Double): Double {
    var ret = -100.0 + 2.0 * x + 3.0 * y + 0.2 * y * y + 0.1 * x * y + 0.2 * sqrt(abs(x))
    ret += (20.0 * sin(6.0 * x * PI) + 20.0 * sin(2.0 * x * PI)) * 2.0 / 3.0
    ret += (20.0 * sin(y * PI) + 40.0 * sin(y / 3.0 * PI)) * 2.0 / 3.0
    ret += (160.0 * sin(y / 12.0 * PI) + 320.0 * sin(y * PI / 30.0)) * 2.0 / 3.0
    return ret
}

private fun transformLng(x: Double, y: Double): Double {
    var ret = 300.0 + x + 2.0 * y + 0.1 * x * x + 0.1 * x * y + 0.1 * sqrt(abs(x))
    ret += (20.0 * sin(6.0 * x * PI) + 20.0 * sin(2.0 * x * PI)) * 2.0 / 3.0
    ret += (20.0 * sin(x * PI) + 40.0 * sin(x / 3.0 * PI)) * 2.0 / 3.0
    ret += (150.0 * sin(x / 12.0 * PI) + 300.0 * sin(x / 30.0 * PI)) * 2.0 / 3.0
    return ret
}

private fun outOfChina(lat: Double, lng: Double): Boolean {
    return !(lng > 73.66 && lng < 135.05 && lat > 3.86 && lat < 53.55)
}
