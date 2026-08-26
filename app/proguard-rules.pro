# 保留模拟位置相关（本项目未开启混淆，这里仅占位）
-keep class com.example.fakegps.** { *; }

# 百度地图 SDK 不被混淆（开启混淆时必须保留，否则运行时网络异常）
-keep class com.baidu.** { *; }
-keep class vi.com.** { *; }
-keep class com.baidu.vi.** { *; }
-dontwarn com.baidu.**
