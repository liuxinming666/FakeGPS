package com.example.fakegps

import android.app.Application
import com.baidu.mapapi.CoordType
import com.baidu.mapapi.SDKInitializer

class FakeGpsApp : Application() {
    override fun onCreate() {
        super.onCreate()
        // 百度地图 SDK 必须先同意隐私协议，再初始化；否则会抛异常
        SDKInitializer.setAgreePrivacy(this, true)
        // 传入 Application Context 完成初始化（必须在 MapView 使用前调用）
        SDKInitializer.initialize(this)
        // 坐标类型使用百度 BD-09（默认即 BD09LL），与地图显示一致
        SDKInitializer.setCoordType(CoordType.BD09LL)
    }
}
