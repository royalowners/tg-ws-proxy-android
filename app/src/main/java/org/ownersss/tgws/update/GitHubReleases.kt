package org.ownersss.tgws.update

import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import org.json.JSONException
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume

internal class GitHubReleases(endpoint: String = LATEST_RELEASE_API) {
    private val request = Request.Builder()
        .url(endpoint)
        .header("Accept", "application/vnd.github+json")
        .header("User-Agent", "tg-ws-proxy-android")
        .build()

    suspend fun check(installed: String): UpdateState = suspendCancellableCoroutine { result ->
        val call = client.newCall(request)
        result.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                result.resume(UpdateState.Error)
            }

            override fun onResponse(call: Call, response: Response) {
                val state = try {
                    response.use { readRelease(it, installed) }
                } catch (_: IOException) {
                    UpdateState.Error
                } catch (_: JSONException) {
                    UpdateState.Invalid
                }
                result.resume(state)
            }
        })
    }

    private fun readRelease(response: Response, installed: String): UpdateState {
        when (response.code) {
            200 -> Unit
            404 -> return UpdateState.Unavailable
            429 -> return UpdateState.RateLimited
            403 -> return if (response.header("X-RateLimit-Remaining") == "0" ||
                response.header("Retry-After") != null
            ) UpdateState.RateLimited else UpdateState.Unavailable
            else -> return UpdateState.Error
        }

        val body = response.body ?: return UpdateState.Invalid
        // Bound the decoded response even for chunked or compressed release notes.
        if (body.source().request(1_048_577L)) return UpdateState.Invalid
        val release = JSONObject(body.string())
        if (release.getBoolean("draft") || release.getBoolean("prerelease")) return UpdateState.Invalid
        val tag = release.get("tag_name") as? String ?: return UpdateState.Invalid
        val latest = parseVersion(tag) ?: return UpdateState.Invalid
        val current = parseVersion(installed) ?: return UpdateState.Invalid
        val newer = compareValuesBy(latest, current, Version::major, Version::minor, Version::patch) > 0
        if (!newer) return UpdateState.Current(tag)
        val assets = release.optJSONArray("assets")
        for (i in 0 until (assets?.length() ?: 0)) {
            val asset = assets?.optJSONObject(i) ?: continue
            if (asset.optString("name") != "TGWS.apk") continue
            val digest = asset.optString("digest")
            if (digest.matches(Regex("sha256:[a-f0-9]{64}"))) {
                return UpdateState.Available(tag, digest.substringAfter(':'))
            }
        }
        return UpdateState.Available(tag)
    }

    private data class Version(val major: Int, val minor: Int, val patch: Int)

    private fun parseVersion(name: String): Version? {
        val parts = versionPattern.matchEntire(name)?.groupValues ?: return null
        return Version(
            parts[1].toIntOrNull() ?: return null,
            parts[2].toIntOrNull() ?: return null,
            parts[3].ifEmpty { "0" }.toIntOrNull() ?: return null
        )
    }

    private companion object {
        val versionPattern = Regex("""[vV]?([0-9]+)\.([0-9]+)(?:\.([0-9]+))?""")
        val client by lazy {
            OkHttpClient.Builder()
                .connectTimeout(6, TimeUnit.SECONDS)
                .readTimeout(8, TimeUnit.SECONDS)
                .callTimeout(12, TimeUnit.SECONDS)
                .followRedirects(false)
                .retryOnConnectionFailure(false)
                .build()
        }
    }
}
