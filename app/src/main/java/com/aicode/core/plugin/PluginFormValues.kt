package com.aicode.core.plugin

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** 卡片表单值转 JSON 对象：表单控件只产生字符串、布尔、数字与字符串列表，其余类型按文本处理。 */
fun Map<String, Any>.toFormValuesJson(): JsonObject = buildJsonObject {
    forEach { (key, value) -> put(key, value.toFormValueElement()) }
}

private fun Any.toFormValueElement(): JsonElement = when (this) {
    is JsonElement -> this
    is String -> JsonPrimitive(this)
    is Boolean -> JsonPrimitive(this)
    is Int -> JsonPrimitive(this)
    is Long -> JsonPrimitive(this)
    is Float -> JsonPrimitive(this)
    is Double -> JsonPrimitive(this)
    is List<*> -> JsonArray(map { it?.toFormValueElement() ?: JsonNull })
    else -> JsonPrimitive(toString())
}
