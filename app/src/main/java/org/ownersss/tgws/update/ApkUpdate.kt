package org.ownersss.tgws.update

import android.content.Context
import android.content.pm.PackageManager
import androidx.core.content.pm.PackageInfoCompat
import okhttp3.OkHttpClient
import okhttp3.Request
import org.ownersss.tgws.BuildConfig
import java.io.File
import java.io.InputStream
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

private val downloads by lazy {
    OkHttpClient.Builder().followSslRedirects(false).callTimeout(3, TimeUnit.MINUTES).build()
}

internal fun copyVerified(input: InputStream, file: File, digest: String, limit: Long = 64L shl 20) {
    val hash = MessageDigest.getInstance("SHA-256")
    file.outputStream().use { output ->
        val buffer = ByteArray(32768)
        var size = 0L
        while (true) {
            val n = input.read(buffer)
            if (n < 0) break
            size += n
            require(size <= limit)
            hash.update(buffer, 0, n)
            output.write(buffer, 0, n)
        }
    }
    require(hash.digest().joinToString("") { "%02x".format(it) } == digest)
}

@Suppress("DEPRECATION")
internal fun prepareUpdate(context: Context, release: UpdateState.Available): File {
    val digest = requireNotNull(release.digest)
    val dir = File(context.cacheDir, "updates").apply { mkdirs() }
    val temp = File.createTempFile("update", ".apk", dir)
    try {
        val url = "$REPOSITORY_URL/releases/download/${release.tag}/TGWS.apk"
        downloads.newCall(Request.Builder().url(url).build()).execute().use {
            require(it.code == 200)
            copyVerified(requireNotNull(it.body).byteStream(), temp, digest)
        }
        val pm = context.packageManager
        val flags = PackageManager.GET_SIGNATURES
        val installed = pm.getPackageInfo(context.packageName, flags)
        val apk = requireNotNull(pm.getPackageArchiveInfo(temp.path, flags))
        require(apk.packageName == installed.packageName)
        require(apk.versionName == release.tag.trimStart('v', 'V'))
        require(PackageInfoCompat.getLongVersionCode(apk) > BuildConfig.VERSION_CODE)
        require(!installed.signatures.isNullOrEmpty() && installed.signatures.contentEquals(apk.signatures))
        val ready = File(dir, "TGWS.apk")
        check(temp.renameTo(ready))
        return ready
    } finally {
        temp.delete()
    }
}
