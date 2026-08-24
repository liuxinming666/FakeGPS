package com.example.fakegps

import android.content.Context
import android.content.SharedPreferences
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken

data class Favorite(val name: String, val lat: Double, val lng: Double)

/**
 * 收藏夹：使用应用私有 SharedPreferences + Gson 持久化，无需任何权限。
 */
class FavoritesManager(context: Context) {

    private val prefs: SharedPreferences =
        context.getSharedPreferences("fakegps_favorites", Context.MODE_PRIVATE)
    private val gson = Gson()
    private val key = "list"

    fun getAll(): List<Favorite> {
        val json = prefs.getString(key, "[]") ?: "[]"
        val type = object : TypeToken<List<Favorite>>() {}.type
        return try {
            gson.fromJson(json, type) ?: emptyList()
        } catch (e: Exception) {
            emptyList()
        }
    }

    fun save(fav: Favorite) {
        val list = getAll().toMutableList()
        list.removeIf { it.name == fav.name }
        list.add(fav)
        prefs.edit().putString(key, gson.toJson(list)).apply()
    }

    fun remove(name: String) {
        val list = getAll().toMutableList()
        list.removeIf { it.name == name }
        prefs.edit().putString(key, gson.toJson(list)).apply()
    }
}
