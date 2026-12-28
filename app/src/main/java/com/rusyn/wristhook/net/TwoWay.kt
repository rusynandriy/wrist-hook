package com.rusyn.wristhook.net

import android.content.Context
import com.rusyn.wristhook.data.Inbox
import com.rusyn.wristhook.data.NoteName
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.Request
import okhttp3.RequestBody.Companion.asRequestBody
import org.json.JSONObject
import java.io.File
import java.io.IOException

/**
 * Talking to an endpoint that answers. An address ending in `/v1/notes` speaks this protocol: the note carries
 * its ids, and `GET /v1/inbox` next to it returns the answers. Any other address is a plain webhook, as before.
 */
object TwoWay {

    fun isTwoWay(url: String): Boolean = notesUrl(url) != null

    private fun notesUrl(url: String): HttpUrl? =
        url.toHttpUrlOrNull()?.takeIf { it.isHttps && it.encodedPath.endsWith("/v1/notes") }

    fun noteRequest(url: HttpUrl, authHeader: String, file: File): Request {
        val name = NoteName.of(file.name)
        val meta = JSONObject()
            .put("v", 1).put("note", name.note).put("conv", name.conv).put("source", "watch")
            .put("recorded_at", name.recordedAt)
        return Request.Builder()
            .url(url)
            .header("Authorization", authHeader)
            .post(
                MultipartBody.Builder().setType(MultipartBody.FORM)
                    .addFormDataPart("meta", meta.toString())
                    .addFormDataPart("audio", file.name, file.asRequestBody("audio/mp4".toMediaType()))
                    .build()
            )
            .build()
    }

    suspend fun inbox(context: Context, url: String, authHeader: String, since: Long): Result<Inbox> =
        withContext(Dispatchers.IO) {
            runCatching {
                val notes = notesUrl(url) ?: throw IOException("Not a two-way address")
                val request = Request.Builder()
                    .url(notes.resolve("inbox?since=$since")!!)
                    .header("Authorization", authHeader)
                    .build()
                Inbox.parse(Uploader.send(context, request, quick = true))
            }
        }
}
