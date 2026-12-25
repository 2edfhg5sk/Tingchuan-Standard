// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.auraplayer.playback

internal enum class CastEncoding(val label: String) {
    AUTO("自动兼容"), ORIGINAL("原格式直投"), WAVE("兼容 WAV")
}

// Many receivers can play ordinary WAV but reject high-rate or multichannel WAV.
internal fun compatibleRate(hz:Int):Int = if (hz % 11025 == 0) 44100 else 48000

internal fun needsCompatibleRetry(mime:String,bits:Int,hz:Int,channels:Int):Boolean =
    mime!="audio/wav" || bits!=16 || hz!=compatibleRate(hz) || channels !in 1..2

/** A file's container determines the HTTP type. Only the selected audio stream identifies ALAC. */
internal data class CastFormat(val sample: String, val mime: String, val needsWave: Boolean = false) {
    val appleLossless get() = sample == "audio/alac"
    fun sendWave(mode: CastEncoding, sink: CastCapabilities): Boolean {
        if (mode == CastEncoding.ORIGINAL) return false
        if (mode == CastEncoding.WAVE) return true
        if (needsWave) return true
        // A generic MP4 entry frequently covers only AAC. Require an explicit ALAC declaration.
        if (appleLossless) return !sink.alac
        if (sink.supports(mime)) return false
        return mime !in setOf("audio/wav", "audio/mpeg", "audio/mp4", "audio/flac", "audio/ogg") ||
            sink.supports("audio/wav") && sink.known
    }
    companion object {
        fun identify(type: String?, container: String?, name: String?): CastFormat? {
            val audio = type?.lowercase()?.substringBefore(';')?.trim()?.takeIf { it.startsWith("audio/") } ?: return null
            val declared = container?.lowercase()?.substringBefore(';')?.trim()
            val ext = name?.substringAfterLast('.', "")?.lowercase()
            val mp4 = declared in setOf("audio/mp4","audio/x-m4a","audio/m4a","application/mp4")
            val unusual = declared in setOf("audio/x-caf","audio/caf","audio/x-matroska","audio/webm","video/webm","video/mp4","video/mp2t","video/x-matroska","audio/3gpp","audio/ogg","application/ogg") ||
                ext in setOf("caf","mka","webm","mkv","ts","3gp")
            val ogg = declared == "audio/ogg" || declared=="application/ogg" || (declared.isNullOrBlank() && ext in setOf("ogg","oga","opus"))
            val wave = isWaveContainer(declared,name)
            val direct = when {
                mp4 || declared=="video/mp4" -> "audio/mp4"
                ogg -> "audio/ogg"
                wave -> "audio/wav"
                declared in setOf("audio/aiff", "audio/x-aiff") || ext in setOf("aiff", "aif", "aifc") -> "audio/aiff"
                declared in setOf("audio/caf", "audio/x-caf") || ext=="caf" -> "audio/x-caf"
                declared in setOf("audio/webm", "video/webm") || ext=="webm" -> "audio/webm"
                declared in setOf("audio/x-matroska", "video/x-matroska") || ext in setOf("mka","mkv") -> "audio/x-matroska"
                ext=="dsf" -> "audio/x-dsf"
                audio=="audio/raw" -> "audio/raw"
                audio=="audio/alac" -> "audio/mp4"
                audio in setOf("audio/mp4a-latm","audio/aac","audio/aacp") ->
                    if(ext in setOf("m4a","mp4","m4b")) "audio/mp4"
                    else if(declared in setOf("audio/aac","audio/aacp","audio/adts","audio/mp4a-latm") || ext in setOf("aac","adts")) "audio/aac" else "audio/mp4"
                audio in setOf("audio/opus","audio/vorbis") -> "audio/ogg"
                else -> localCastMime(audio,name) ?: audio
            }
            val normalize = when {
                direct=="audio/mp4" -> audio !in setOf("audio/alac","audio/mp4a-latm","audio/aac","audio/mp4")
                direct=="audio/wav" -> audio !in setOf("audio/raw","audio/wav","audio/x-wav")
                direct=="audio/ogg" -> audio !in setOf("audio/vorbis","audio/opus","audio/ogg")
                else -> unusual || direct=="audio/raw"
            }
            return CastFormat(audio,direct,normalize)
        }
    }
}

internal data class CastCapabilities(val audio: Set<String> = emptySet(), val alac: Boolean = false) {
    val known get() = audio.isNotEmpty()
    fun supports(mime:String) = mime in audio
    companion object {
        fun parse(sink: String): CastCapabilities {
            val formats = mutableSetOf<String>()
            var apple=false
            for (entry in sink.take(65536).split(',')) {
                val parts = entry.trim().lowercase().split(':',limit=4)
                if (parts.size!=4 || parts.first()!="http-get") continue
                val mime = parts[2].substringBefore(';').trim()
                if (!mime.startsWith("audio/") || mime.endsWith("*")) continue
                if (mime in setOf("audio/alac","audio/x-alac") || "alac" in parts[2] || "dlna.org_pn=alac" in parts[3]) apple=true
                formats += localCastMime(mime,null) ?: mime
            }
            return CastCapabilities(formats,apple)
        }
    }
}

internal fun relayExtension(mime:String) = when (mime) {
    "video/mp4" -> ".mp4"
    "audio/mp4", "audio/mp4a-latm" -> ".m4a"
    "audio/aac" -> ".aac"
    "audio/flac" -> ".flac"
    "audio/ogg" -> ".ogg"
    "audio/wav" -> ".wav"
    "audio/mpeg" -> ".mp3"
    "audio/mpeg-l1" -> ".mp1"
    "audio/mpeg-l2" -> ".mp2"
    "audio/aiff" -> ".aiff"
    "audio/x-ms-wma" -> ".wma"
    "audio/x-ape" -> ".ape"
    "audio/x-caf" -> ".caf"
    "audio/x-dsf" -> ".dsf"
    "audio/x-dff" -> ".dff"
    "audio/x-wavpack" -> ".wv"
    "audio/ac3" -> ".ac3"
    "audio/eac3", "audio/eac3-joc" -> ".eac3"
    "audio/vnd.dts", "audio/vnd.dts.hd" -> ".dts"
    "audio/webm" -> ".webm"
    "audio/x-matroska" -> ".mka"
    "audio/3gpp", "audio/amr-wb" -> ".amr"
    else -> ".bin"
}
