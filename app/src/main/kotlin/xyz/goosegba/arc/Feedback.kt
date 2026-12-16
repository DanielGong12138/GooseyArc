// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc

import android.util.AtomicFile
import java.io.File
import java.io.IOException
import java.net.URL
import java.util.Base64
import javax.net.ssl.HttpsURLConnection
import org.json.JSONArray
import org.json.JSONObject

internal data class FeedbackDraft(
    val category: String, val platform: String, val version: String, val code: Int,
    val channel: String, val system: String, val locale: String,
    val description: String = "", val contact: String = "", val diagnostics: String = "",
    val media: List<File> = emptyList(), val key: String = FeedbackPolicy.newToken(),
    val awaitingReceipt: Boolean = false,
) {
    fun clean() = copy(description = FeedbackPolicy.scrub(description), contact = contact.trim())
    fun json(send: Boolean): JSONObject {
        val files = JSONArray()
        require(media.size <= 2)
        var bytes = 0
        for (f in media) {
            require(f.name.matches(mediaName))
            if (send) {
                require(f.isFile && f.length() in 1..(FeedbackPolicy.maxMedia - bytes).toLong())
                val data = f.readBytes()
                bytes += data.size
                require(bytes <= FeedbackPolicy.maxMedia)
                files.put(JSONObject().put("mime", if (f.extension == "jpg") "image/jpeg" else "video/mp4")
                    .put("data", Base64.getEncoder().encodeToString(data)))
            } else files.put(f.name)
        }
        val safe = clean()
        if (send) {
            require(safe.description.length in 1..2000 && FeedbackPolicy.contact(safe.contact))
            require(category in FeedbackPolicy.categories && platform in FeedbackPolicy.platforms)
        }
        val body=JSONObject().put("schema",1).put("category", category).put("platform", platform)
            .put("versionName",version).put("versionCode", code).put("channel", channel)
            .put("system",system).put("locale",locale).put("description",safe.description)
            .put("contact",safe.contact).put("diagnostics",diagnostics).put("attachments",files)
        if (!send) body.put("key",key).put("awaitingReceipt",awaitingReceipt)
        return body
    }
    companion object {
        val mediaName = Regex("""clip-[0-9a-f-]{36}\.(jpg|mp4)""")
        fun from(json:JSONObject, dir:File):FeedbackDraft {
            val files = json.getJSONArray("attachments")
            require(files.length() <= 2)
            return FeedbackDraft(json.getString("category"),json.getString("platform"),
                json.getString("versionName"),json.getInt("versionCode"),json.getString("channel"),
                json.getString("system"),json.getString("locale"),json.getString("description"),
                json.getString("contact"),json.getString("diagnostics"),List(files.length()) {
                    val name=files.getString(it)
                    require(name.matches(mediaName))
                    File(dir,name)
                },json.getString("key"),json.optBoolean("awaitingReceipt",false))
        }
    }
}

internal data class FeedbackTicket(val key:String,val id:String,val status:String,
    val time:Long,val reply:String,val fix:String) {
    fun json()=JSONObject().put("key",key).put("id",id).put("status",status)
        .put("updatedAt",time).put("reply",reply).put("fixVersion",fix).put("schema",1)
    companion object {
        fun parse(key:String,json:JSONObject,expected:String?=null):FeedbackTicket {
            val id=json.getString("id")
            val state=json.getString("status")
            require(json.getInt("schema")==1 && id.matches(FeedbackPolicy.identifier) &&
                key.matches(FeedbackPolicy.authorization) && (expected==null || expected==id) && state in FeedbackPolicy.statuses)
            return FeedbackTicket(key,id,state,json.getLong("updatedAt"),json.optString("reply"),json.optString("fixVersion"))
        }
    }
}

internal class FeedbackError(val status:Int):IOException()

/** Every case has a separate local secret. Never reuse the purchaser session or transport customer data in a URL. */
internal object FeedbackApi {
    fun post(action:String, key:String, body:JSONObject):FeedbackTicket {
        require(action in listOf("submit","status","supplement") && key.matches(FeedbackPolicy.authorization))
        // Android escapes slashes in base64. Strip only a JSON escape, never a literal backslash pair.
        val raw = body.toString()
        val payload = if (raw.length < 1024 * 1024 || "\\/" !in raw) raw.toByteArray(Charsets.UTF_8) else
            buildString(raw.length) {
                var p = 0
                while (p < raw.length) {
                    val ch = raw[p++]
                    if (ch == '\\' && p < raw.length) {
                        if (raw[p] != '/') append(ch)
                        append(raw[p++])
                    } else append(ch)
                }
            }.toByteArray(Charsets.UTF_8)
        require(payload.size<=9*1024*1024)
        // Local HTTPS only in this unreleased build. No fallback to the production site.
        val c=URL("https://localhost:8743/api/store/feedback/"+action).openConnection() as HttpsURLConnection
        try {
            c.useCaches=false
            c.instanceFollowRedirects=false
            c.connectTimeout=12000
            c.readTimeout=30000
            c.doOutput=true
            c.requestMethod="POST"
            c.setRequestProperty("Content-Type","application/json")
            c.setRequestProperty("Authorization","Bearer "+key)
            c.setRequestProperty("Cookie","")
            c.setFixedLengthStreamingMode(payload.size)
            c.outputStream.use { it.write(payload) }
            val status = c.responseCode
            if (status != 200) throw FeedbackError(status)
            require(c.contentType?.substringBefore(';')?.trim()=="application/json")
            val text=c.inputStream.bufferedReader(Charsets.UTF_8).use {
                val chars=CharArray(4096)
                val out=StringBuilder()
                while (true) {
                    val n=it.read(chars)
                    if(n<0) break
                    require(out.length+n<=32768)
                    out.append(chars,0,n)
                }
                out.toString()
            }
            return FeedbackTicket.parse(key,JSONObject(text),if(action=="submit") null else body.getString("id"))
        } finally { c.disconnect() }
    }
}

/** Located inside the app's noBackupFilesDir. No external paths or original attachments. */
internal class FeedbackFiles(val directory:File) {
    private val draft = AtomicFile(File(directory,"draft.json"))
    private val history = AtomicFile(File(directory,"cases.json"))
    private fun AtomicFile.save(data:String) {
        directory.mkdirs()
        val stream=startWrite()
        try { stream.write(data.toByteArray(Charsets.UTF_8));finishWrite(stream) }
        catch (error:Exception) { failWrite(stream);throw error }
    }
    fun restore(): FeedbackDraft? = if (!draft.baseFile.isFile) null
        else FeedbackDraft.from(JSONObject(String(draft.readFully(),Charsets.UTF_8)),directory)
    fun tickets(): List<FeedbackTicket> {
        if(!history.baseFile.isFile) return emptyList()
        val list=JSONArray(String(history.readFully(),Charsets.UTF_8))
        return List(list.length()) {
            val row=list.getJSONObject(it)
            FeedbackTicket.parse(row.getString("key"),row)
        }
    }
    fun store(value:FeedbackDraft) = draft.save(value.json(false).toString())
    fun remember(ticket:FeedbackTicket) {
        val all=JSONArray().put(ticket.json())
        for (old in tickets()) if(old.id!=ticket.id) all.put(old.json())
        history.save(all.toString())
    }
    fun discard() {
        draft.delete()
        directory.listFiles()?.filter { it.name.matches(FeedbackDraft.mediaName) }?.forEach { it.delete() }
    }
}
