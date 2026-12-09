package org.dbacenso.field.data.map

import android.database.sqlite.SQLiteDatabase
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.Closeable
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Servidor HTTP loopback (127.0.0.1) para leer archivos locales `.mbtiles`
 * desde MapLibre Native sin depender de internet.
 */
class MbTilesHttpServer(mbtilesFile: File) : Closeable {
    private val db: SQLiteDatabase = SQLiteDatabase.openDatabase(
        mbtilesFile.absolutePath,
        null,
        SQLiteDatabase.OPEN_READONLY,
    )
    private val serverSocket = ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"))
    private val running = AtomicBoolean(true)
    private val executor: ExecutorService = Executors.newCachedThreadPool()

    val port: Int get() = serverSocket.localPort
    val baseUrl: String get() = "http://127.0.0.1:$port"

    val format: String by lazy { readMetadata("format") ?: "pbf" }

    init {
        executor.execute {
            while (running.get()) {
                val client = runCatching { serverSocket.accept() }.getOrNull() ?: break
                executor.execute { handleClient(client) }
            }
        }
    }

    private fun readMetadata(key: String): String? {
        return runCatching {
            db.rawQuery("SELECT value FROM metadata WHERE name = ? LIMIT 1", arrayOf(key)).use { c ->
                if (c.moveToFirst()) c.getString(0) else null
            }
        }.getOrNull()
    }

    private fun handleClient(socket: Socket) {
        socket.use { sock ->
            val input = BufferedInputStream(sock.getInputStream())
            val output = BufferedOutputStream(sock.getOutputStream())
            val requestLine = readLine(input) ?: return
            // Consume remaining headers
            while (true) {
                val line = readLine(input) ?: break
                if (line.isEmpty()) break
            }
            val parts = requestLine.split(" ")
            if (parts.size < 2) {
                writeResponse(output, 400, "text/plain", ByteArray(0), gzipped = false)
                return
            }
            val path = parts[1].substringBefore("?")
            val match = TILE_PATH_REGEX.matchEntire(path)
            if (match == null) {
                writeResponse(output, 404, "text/plain", ByteArray(0), gzipped = false)
                return
            }
            val z = match.groupValues[1].toInt()
            val x = match.groupValues[2].toInt()
            val xyzY = match.groupValues[3].toInt()
            // MBTiles usa esquema TMS (eje Y invertido respecto a XYZ)
            val tmsY = (1 shl z) - 1 - xyzY

            val tileBytes = queryTile(z, x, tmsY)
            if (tileBytes == null) {
                writeResponse(output, 204, "application/octet-stream", ByteArray(0), gzipped = false)
                return
            }
            val isGzip = tileBytes.size >= 2 &&
                tileBytes[0] == 0x1F.toByte() &&
                tileBytes[1] == 0x8B.toByte()
            val contentType = when (format.lowercase()) {
                "pbf", "mvt" -> "application/x-protobuf"
                "png" -> "image/png"
                "jpg", "jpeg" -> "image/jpeg"
                "webp" -> "image/webp"
                else -> "application/octet-stream"
            }
            writeResponse(output, 200, contentType, tileBytes, gzipped = isGzip)
        }
    }

    private fun queryTile(z: Int, x: Int, tmsY: Int): ByteArray? {
        return db.rawQuery(
            "SELECT tile_data FROM tiles WHERE zoom_level = ? AND tile_column = ? AND tile_row = ? LIMIT 1",
            arrayOf(z.toString(), x.toString(), tmsY.toString()),
        ).use { cursor ->
            if (cursor.moveToFirst()) cursor.getBlob(0) else null
        }
    }

    private fun writeResponse(
        out: BufferedOutputStream,
        status: Int,
        contentType: String,
        body: ByteArray,
        gzipped: Boolean,
    ) {
        val reason = when (status) {
            200 -> "OK"
            204 -> "No Content"
            404 -> "Not Found"
            else -> "Bad Request"
        }
        val headers = buildString {
            append("HTTP/1.1 $status $reason\r\n")
            append("Content-Type: $contentType\r\n")
            append("Content-Length: ${body.size}\r\n")
            if (gzipped) append("Content-Encoding: gzip\r\n")
            append("Connection: close\r\n\r\n")
        }
        out.write(headers.toByteArray(Charsets.US_ASCII))
        if (body.isNotEmpty()) {
            out.write(body)
        }
        out.flush()
    }

    private fun readLine(input: BufferedInputStream): String? {
        val sb = StringBuilder()
        while (true) {
            val b = input.read()
            if (b == -1) return if (sb.isEmpty()) null else sb.toString()
            if (b == '\n'.code) break
            if (b != '\r'.code) sb.append(b.toChar())
        }
        return sb.toString()
    }

    override fun close() {
        if (running.compareAndSet(true, false)) {
            runCatching { serverSocket.close() }
            runCatching { db.close() }
            executor.shutdownNow()
        }
    }

    companion object {
        private val TILE_PATH_REGEX = Regex("^/tiles/(\\d+)/(\\d+)/(\\d+)\\.[a-zA-Z0-9]+$")
    }
}
