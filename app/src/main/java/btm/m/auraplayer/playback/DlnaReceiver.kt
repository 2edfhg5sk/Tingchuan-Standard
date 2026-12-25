// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.auraplayer.playback

/** Only product-level fields from the device that owns the selected AVTransport service. */
internal data class DlnaProduct(
    val manufacturer:String?=null, val model:String?=null, val number:String?=null,
    val firmware:String?=null, val software:String?=null,
) {
    internal fun with(tag:String, raw:String):DlnaProduct {
        if(!accepts(tag))return this
        val version=productTag(tag).endsWith("version") || productTag(tag).endsWith("revision")
        val value=if(version && raw.trim().matches(Regex("""[vV]?\d{1,4}(?:\.\d{1,4}){1,5}"""))) raw.trim()
            else productField(raw) ?: return this
        return when(productTag(tag)) {
            "manufacturer" -> copy(manufacturer=manufacturer ?: value)
            "modelname" -> copy(model=model ?: value)
            "modelnumber" -> copy(number=number ?: value)
            "firmwareversion","firmwarerevision","fwversion" -> copy(firmware=firmware ?: value)
            "softwareversion","softwarerevision","swversion" -> copy(software=software ?: value)
            else -> this
        }
    }
    fun description():String {
        val name=listOfNotNull(model,number).distinct().joinToString(" · ").ifBlank { "型号未报告" }
        return buildString {
            manufacturer?.let { append(it).append(" · ") }
            append(name).append("\n").append(firmware?.let { "固件 $it" } ?: "固件版本未报告")
            software?.let { append(" · 软件 $it") }
        }
    }
    fun summary(service:String):String = listOf(
        "manufacturer" to manufacturer,"model" to model,"modelNumber" to number,
        "firmware" to firmware,"software" to software,
        "avTransport" to service.substringAfterLast(':').toIntOrNull()?.takeIf { it in 1..4 }?.toString()
    ).joinToString(" ") { (key,value)->key+"="+(value?.replace(' ','_') ?: "unreported") }

    companion object {
        private val fields=setOf("manufacturer","modelname","modelnumber","firmwareversion","firmwarerevision",
            "fwversion","softwareversion","softwarerevision","swversion")
        private fun productTag(tag:String)=tag.substringAfterLast(':').lowercase(java.util.Locale.ROOT)
            .removePrefix("x_").removePrefix("x-").replace("_","").replace("-","")
        fun accepts(tag:String) = productTag(tag) in fields
        private val identifiers=Regex("""(?i)(?:https?[:/]|www\.|@|[/\\]|=|[?&#]|\b(?:uuid|udn|serial(?:number)?|s/n|token|ssid|password)\b|(?:[a-f0-9]{2}[:-]){5}[a-f0-9]{2}|[a-f0-9]{12,}|[a-f0-9]{8}-[a-f0-9]{4}-|\b(?:\d{1,3}\.){3}\d{1,3}\b|\d{10,})""")
        private val productText=Regex("""[\p{L}\p{N} ._()+,\-®™]{1,52}""")
        private fun productField(raw:String):String? {
            if (raw.length>96 || raw.any {it.isISOControl()})return null
            val value=raw.trim().replace(Regex(" +")," ")
            if (!productText.matches(value) || identifiers.containsMatchIn(value))return null
            return value.takeUnless { it.lowercase(java.util.Locale.ROOT) in setOf("unknown","null","n/a","none","not_implemented") }
        }
    }
}

internal object DlnaCompatibility {
    fun trackUri(raw:String?):String = raw.orEmpty().trim().takeUnless {
        it.equals("NOT_IMPLEMENTED",true) || it.equals("UNKNOWN",true)
    }.orEmpty()
    fun stale(queryMs:Long)=queryMs>=4000L
    fun unavailableSeek(error:Throwable) = (error as? TransportRejected)?.fault in setOf(401,710,711)
    fun message(error:Exception):String=when {
        error.lanDenied() -> "系统限制了局域网访问，请检查附近设备和 WLAN 权限"
        error is java.net.SocketTimeoutException -> "接收端响应超时，请检查音箱网络后重试"
        error is java.net.ConnectException || error is java.net.NoRouteToHostException -> "接收端已离线或网络已切换，请重新搜索"
        error is TransportRejected -> when(error.fault) {
            401 -> "接收端不支持此操作，请检查投放模式或设备更新"
            701 -> "接收端当前状态不允许此操作，请稍后重试"
            710,711 -> "接收端未接受这次定位"
            714 -> "接收端不支持该音频格式，请换用兼容格式"
            715 -> "接收端正忙，请先停止其他播放"
            716 -> "接收端无法读取本曲，请检查网络与投放权限"
            else -> "接收端拒绝操作，请确认设备支持当前音频格式"
        }
        else -> "连接失败，请确认设备支持该音频格式且允许投放"
    }
}
