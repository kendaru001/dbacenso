package org.dbacenso.field.data.remote.api

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.dbacenso.field.BuildConfig
import org.dbacenso.field.data.prefs.DeviceCredentialsStore
import org.dbacenso.field.domain.model.ServerUrlValidator
import org.dbacenso.field.data.remote.dto.ApiErrorDto
import org.dbacenso.field.data.remote.dto.BulkSurveySyncRequestDto
import org.dbacenso.field.data.remote.dto.BulkSurveySyncResponseDto
import org.dbacenso.field.data.remote.dto.DeviceRegisterRequestDto
import org.dbacenso.field.data.remote.dto.DeviceRegisterResponseDto
import org.dbacenso.field.data.remote.dto.PackagesDownloadResponseDto
import java.io.File
import java.io.IOException
import java.security.MessageDigest

class ApiHttpException(
    val statusCode: Int,
    val code: String,
    override val message: String,
) : IOException(message)

class DbaCensoApiClient(
    private val client: OkHttpClient,
    private val credentialsStore: DeviceCredentialsStore,
) {
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }
    private val jsonMediaType = "application/json; charset=utf-8".toMediaType()

    suspend fun registerDevice(
        baseUrl: String,
        payload: DeviceRegisterRequestDto,
    ): DeviceRegisterResponseDto = withContext(Dispatchers.IO) {
        val url = "${baseUrl.trimEnd('/')}/api/v1/auth/register"
        val body = json.encodeToString(payload).toRequestBody(jsonMediaType)
        val req = Request.Builder().url(url).post(body).build()
        executeJson(req) { raw -> json.decodeFromString(raw) }
    }

    suspend fun downloadPackages(
        knownPackageIds: List<String>,
    ): PackagesDownloadResponseDto = withContext(Dispatchers.IO) {
        val base = credentialsStore.getBaseUrl().trimEnd('/')
        val urlBuilder = "$base/api/v1/packages".toHttpUrl().newBuilder()
        if (knownPackageIds.isNotEmpty()) {
            urlBuilder.addQueryParameter("known_package_ids", knownPackageIds.joinToString(","))
        }
        val req = Request.Builder().url(urlBuilder.build()).get().build()
        executeJson(req) { raw -> json.decodeFromString(raw) }
    }

    suspend fun syncSurveys(
        payload: BulkSurveySyncRequestDto,
    ): BulkSurveySyncResponseDto = withContext(Dispatchers.IO) {
        val base = credentialsStore.getBaseUrl().trimEnd('/')
        val url = "$base/api/v1/surveys/sync"
        val body = json.encodeToString(payload).toRequestBody(jsonMediaType)
        val req = Request.Builder().url(url).post(body).build()
        executeJson(req) { raw -> json.decodeFromString(raw) }
    }

    suspend fun downloadMapBundleIfNeeded(
        fileUrl: String,
        expectedSha256: String,
        targetFile: File,
    ): File = withContext(Dispatchers.IO) {
        val urlErr = ServerUrlValidator.validate(fileUrl, BuildConfig.DEBUG)
        if (urlErr != null) {
            throw ApiHttpException(400, "INSECURE_MAP_URL", urlErr)
        }
        if (targetFile.exists() && sha256Hex(targetFile).equals(expectedSha256, ignoreCase = true)) {
            return@withContext targetFile
        }
        targetFile.parentFile?.mkdirs()
        val tempFile = File(targetFile.parentFile, "${targetFile.name}.tmp")
        val req = Request.Builder().url(fileUrl).get().build()
        client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) {
                throw ApiHttpException(resp.code, "MAP_DOWNLOAD_ERROR", "HTTP ${resp.code} downloading map bundle")
            }
            val body = resp.body ?: throw ApiHttpException(resp.code, "EMPTY_MAP_BODY", "Empty map response")
            tempFile.outputStream().use { out ->
                body.byteStream().copyTo(out)
            }
        }
        val actualSha = sha256Hex(tempFile)
        if (!actualSha.equals(expectedSha256, ignoreCase = true)) {
            tempFile.delete()
            throw ApiHttpException(422, "MAP_CHECKSUM_MISMATCH", "Expected SHA-256 $expectedSha256, got $actualSha")
        }
        if (targetFile.exists()) targetFile.delete()
        if (!tempFile.renameTo(targetFile)) {
            tempFile.copyTo(targetFile, overwrite = true)
            tempFile.delete()
        }
        targetFile
    }

    private fun <T> executeJson(request: Request, decoder: (String) -> T): T {
        client.newCall(request).execute().use { response ->
            val raw = response.body?.string().orEmpty()
            if (!response.isSuccessful) {
                val parsed = runCatching { json.decodeFromString<ApiErrorDto>(raw) }.getOrNull()
                throw ApiHttpException(
                    statusCode = response.code,
                    code = parsed?.code ?: "HTTP_${response.code}",
                    message = parsed?.message ?: raw.ifBlank { "HTTP ${response.code}" },
                )
            }
            return decoder(raw)
        }
    }

    private fun sha256Hex(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buf = ByteArray(8192)
            while (true) {
                val read = input.read(buf)
                if (read <= 0) break
                digest.update(buf, 0, read)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }
}
