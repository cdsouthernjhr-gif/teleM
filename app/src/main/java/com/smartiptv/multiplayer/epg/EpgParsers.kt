package com.smartiptv.multiplayer.epg

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import org.xmlpull.v1.XmlPullParser
import java.io.Reader

data class EpgChannel(val id: String, val names: List<String>, val icon: String = "")
data class EpgProgramme(val channelId: String, val start: Long, val stop: Long, val title: String,
                        val description: String = "", val category: String = "")

/** Receives EPG data as it is parsed (streaming: XMLTV files can be 500 MB+). */
interface EpgSink {
    fun channel(c: EpgChannel)
    fun programme(p: EpgProgramme)
}

object EpgNames {
    /** "TV1 HD", "tv1.my", "TV 1" -> "tv1" for fuzzy channel matching. */
    fun normalize(s: String): String = s.lowercase()
        .replace(Regex("\\.(my|id|sg|bn|[a-z]{2})$"), "")
        .replace(Regex("\\b(hd|fhd|uhd|4k|sd|tv hd)\\b"), "")
        .replace(Regex("[^a-z0-9]"), "")
}

/** Streaming XMLTV parser built on XmlPullParser (no DOM). */
class XmltvParser(private val newParser: () -> XmlPullParser) {
    fun parse(reader: Reader, window: LongRange, sink: EpgSink): Pair<Int, Int> {
        val xp = newParser()
        xp.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, false)
        xp.setInput(reader)
        var channels = 0
        var programmes = 0
        var event = xp.eventType
        while (event != XmlPullParser.END_DOCUMENT) {
            if (event == XmlPullParser.START_TAG) {
                when (xp.name) {
                    "channel" -> {
                        val id = xp.getAttributeValue(null, "id").orEmpty()
                        val names = ArrayList<String>()
                        var icon = ""
                        while (!(xp.next() == XmlPullParser.END_TAG && xp.name == "channel")) {
                            if (xp.eventType == XmlPullParser.START_TAG) when (xp.name) {
                                "display-name" -> names += xp.nextText().trim()
                                "icon" -> icon = xp.getAttributeValue(null, "src").orEmpty()
                            }
                            if (xp.eventType == XmlPullParser.END_DOCUMENT) break
                        }
                        if (id.isNotEmpty()) { sink.channel(EpgChannel(id, names, icon)); channels++ }
                    }
                    "programme" -> {
                        val ch = xp.getAttributeValue(null, "channel").orEmpty()
                        val start = EpgTime.parseXmltv(xp.getAttributeValue(null, "start").orEmpty())
                        val stop = EpgTime.parseXmltv(xp.getAttributeValue(null, "stop").orEmpty())
                        var title = ""; var desc = ""; var cat = ""
                        while (!(xp.next() == XmlPullParser.END_TAG && xp.name == "programme")) {
                            if (xp.eventType == XmlPullParser.START_TAG) when (xp.name) {
                                "title" -> if (title.isEmpty()) title = xp.nextText().trim()
                                "desc" -> if (desc.isEmpty()) desc = xp.nextText().trim()
                                "category" -> if (cat.isEmpty()) cat = xp.nextText().trim()
                            }
                            if (xp.eventType == XmlPullParser.END_DOCUMENT) break
                        }
                        if (ch.isNotEmpty() && start != null && title.isNotEmpty()) {
                            val end = stop ?: (start + 30 * 60_000L)
                            if (end > start && end >= window.first && start <= window.last) {
                                sink.programme(EpgProgramme(ch, start, end, title, desc, cat)); programmes++
                            }
                        }
                    }
                }
            }
            event = xp.next()
        }
        return channels to programmes
    }
}

/**
 * JSON EPG. Accepts
 *  `{"channels":[{id,name,icon}], "programmes"|"programs":[{channel,start,stop|end,title,desc,category}]}`
 *  or the MY ASEAN TV layout `{"programs":{"<channel id>":[{start,end,title,description}]}}`.
 */
object JsonEpgParser {
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    fun parse(text: String, window: LongRange, sink: EpgSink): Pair<Int, Int> {
        val root = json.parseToJsonElement(text) as? JsonObject ?: return 0 to 0
        var ch = 0; var pr = 0
        (root["channels"] as? JsonArray)?.forEach { e ->
            val o = e as? JsonObject ?: return@forEach
            val id = o.s("id") ?: return@forEach
            sink.channel(EpgChannel(id, listOfNotNull(o.s("name"), o.s("display_name")), o.s("icon").orEmpty())); ch++
        }
        fun prog(o: JsonObject, channelId: String) {
            val start = o.s("start")?.let(EpgTime::parseFlexible) ?: return
            val stop = (o.s("stop") ?: o.s("end"))?.let(EpgTime::parseFlexible) ?: (start + 30 * 60_000L)
            val title = o.s("title") ?: return
            if (stop > start && stop >= window.first && start <= window.last) {
                sink.programme(EpgProgramme(channelId, start, stop, title, o.s("desc") ?: o.s("description").orEmpty(), o.s("category").orEmpty())); pr++
            }
        }
        when (val progs = root["programmes"] ?: root["programs"]) {
            is JsonArray -> progs.forEach { e -> (e as? JsonObject)?.let { o -> o.s("channel")?.let { prog(o, it) } } }
            is JsonObject -> progs.forEach { (cid, list) -> (list as? JsonArray)?.forEach { (it as? JsonObject)?.let { o -> prog(o, cid) } } }
            else -> Unit
        }
        return ch to pr
    }

    private fun JsonObject.s(k: String) = (this[k] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
}
