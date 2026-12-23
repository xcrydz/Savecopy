package com.example.savecopy

import android.app.Activity
import android.content.ContentValues
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import android.view.Gravity
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors

class MainActivity : Activity() {
    private val worker = Executors.newSingleThreadExecutor()
    private lateinit var status: TextView
    private lateinit var progress: ProgressBar
    private var busy = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        buildScreen()
        handleShare(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleShare(intent)
    }

    private fun buildScreen() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(36, 36, 36, 36)
            setBackgroundColor(0xFFFFFFFF.toInt())
        }
        val title = TextView(this).apply {
            text = "Save Copy"
            textSize = 28f
            setTextColor(0xFF202124.toInt())
            gravity = Gravity.CENTER
        }
        status = TextView(this).apply {
            text = "Comparte fotos o vídeos desde tu administrador de archivos y elige Save Copy."
            textSize = 16f
            setTextColor(0xFF5F6368.toInt())
            gravity = Gravity.CENTER
            setPadding(0, 18, 0, 18)
        }
        progress = ProgressBar(this).apply { visibility = ProgressBar.GONE }
        root.addView(title, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        root.addView(status, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        root.addView(progress)
        setContentView(root)
    }

    private fun handleShare(intent: Intent?) {
        if (intent == null || busy) return
        val action = intent.action
        if (action != Intent.ACTION_SEND && action != Intent.ACTION_SEND_MULTIPLE) return

        val uris = linkedSetOf<Uri>()

        if (Build.VERSION.SDK_INT >= 33) {
            intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)?.let { uris.add(it) }
            intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM, Uri::class.java)?.forEach { uris.add(it) }
        } else {
            @Suppress("DEPRECATION")
            intent.getParcelableExtra<Uri>(Intent.EXTRA_STREAM)?.let { uris.add(it) }
            @Suppress("DEPRECATION")
            intent.getParcelableArrayListExtra<Uri>(Intent.EXTRA_STREAM)?.forEach { uris.add(it) }
        }

        intent.clipData?.let { clip ->
            for (i in 0 until clip.itemCount) clip.getItemAt(i).uri?.let { uris.add(it) }
        }

        if (uris.isEmpty()) {
            status.text = "No se recibió ningún archivo. Intenta compartirlo de nuevo."
            return
        }

        val folder = sourceFolder()
        busy = true
        progress.visibility = ProgressBar.VISIBLE
        status.text = "Copiando ${uris.size} archivo(s)… No cierres la aplicación."

        worker.execute {
            val results = uris.map { uri -> copyOne(uri, folder) }
            runOnUiThread {
                val ok = results.count { it.success }
                val failures = results.filterNot { it.success }
                status.text = buildString {
                    append("Copiados correctamente: $ok de ${results.size}.\n\n")
                    append("Carpeta: Descargas/$folder/")
                    if (failures.isNotEmpty()) {
                        append("\n\nNo se pudieron copiar:\n")
                        failures.forEach { append("• ${it.name}: ${it.error}\n") }
                    }
                }
                progress.visibility = ProgressBar.GONE
                busy = false
            }
        }
    }

    private fun sourceFolder(): String {
        val intentRef = runCatching {
            @Suppress("DEPRECATION")
            intent.getParcelableExtra<Uri>(Intent.EXTRA_REFERRER)?.host
        }.getOrNull()
            ?: runCatching {
                intent.getStringExtra(Intent.EXTRA_REFERRER_NAME)
                    ?.substringAfter("//")?.substringBefore('/')
            }.getOrNull()

        val ref = intentRef
            ?: runCatching { referrer?.host }.getOrNull()
            ?: runCatching { callingPackage }.getOrNull()
            ?: "Compartido"

        val label = when {
            ref.contains("cx", true) -> "CX Explorer"
            ref.contains("nbu.files", true) || ref.contains("google", true) -> "Google Files"
            ref.contains("whatsapp", true) -> "WhatsApp"
            ref.contains("telegram", true) -> "Telegram"
            else -> "Compartido"
        }
        return label.replace(Regex("[^A-Za-z0-9 _-]"), "").ifBlank { "Compartido" }
    }

    private data class CopyResult(val success: Boolean, val name: String, val error: String = "")

    private fun copyOne(source: Uri, folder: String): CopyResult {
        var target: Uri? = null
        var displayName = "archivo"
        return try {
            val resolver = contentResolver

            var originalName = source.lastPathSegment ?: "archivo"
            var originalSize = -1L

            resolver.query(source, arrayOf("_display_name", "_size"), null, null, null)?.use { c ->
                if (c.moveToFirst()) {
                    val nameIdx = c.getColumnIndex("_display_name")
                    if (nameIdx >= 0 && !c.isNull(nameIdx)) {
                        originalName = c.getString(nameIdx) ?: originalName
                    }
                    val sizeIdx = c.getColumnIndex("_size")
                    if (sizeIdx >= 0 && !c.isNull(sizeIdx)) {
                        originalSize = c.getLong(sizeIdx)
                    }
                }
            }

            displayName = sanitizeName(originalName)
            val mime = resolver.getType(source) ?: "application/octet-stream"

            val collection = when {
                mime.startsWith("image/") -> MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
                mime.startsWith("video/") -> MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
                else -> MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
            }

            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, displayName)
                put(MediaStore.MediaColumns.MIME_TYPE, mime)
                put(MediaStore.MediaColumns.RELATIVE_PATH, "Download/$folder")
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }

            target = resolver.insert(collection, values)
                ?: error("Android no permitió crear el archivo de destino")

            val sourceDigest = MessageDigest.getInstance("SHA-256")
            var copied = 0L

            resolver.openInputStream(source)?.use { input ->
                resolver.openOutputStream(target, "w")?.use { output ->
                    val inBuf = BufferedInputStream(input)
                    val outBuf = BufferedOutputStream(output)
                    val buffer = ByteArray(DEFAULT_BUFFER_SIZE * 8)
                    while (true) {
                        val n = inBuf.read(buffer)
                        if (n < 0) break
                        outBuf.write(buffer, 0, n)
                        sourceDigest.update(buffer, 0, n)
                        copied += n
                    }
                    outBuf.flush()
                } ?: error("No se pudo abrir el destino")
            } ?: error("La aplicación de origen no permitió leer el archivo")

            if (originalSize >= 0 && copied != originalSize) {
                error("Tamaño incompleto: $copied de $originalSize bytes")
            }

            val expectedHash = sourceDigest.digest()
            val outputDigest = MessageDigest.getInstance("SHA-256")
            resolver.openInputStream(target)?.use { input ->
                val buffer = ByteArray(DEFAULT_BUFFER_SIZE * 8)
                while (true) {
                    val n = input.read(buffer)
                    if (n < 0) break
                    outputDigest.update(buffer, 0, n)
                }
            } ?: error("No se pudo verificar la copia")

            if (!MessageDigest.isEqual(expectedHash, outputDigest.digest())) {
                error("La verificación SHA-256 no coincide")
            }

            val done = ContentValues().apply {
                put(MediaStore.MediaColumns.IS_PENDING, 0)
            }
            if (resolver.update(target, done, null, null) != 1) {
                error("No se pudo finalizar la copia")
            }

            CopyResult(true, displayName)
        } catch (t: Throwable) {
            target?.let { runCatching { contentResolver.delete(it, null, null) } }
            CopyResult(false, displayName, t.message ?: "Error desconocido")
        }
    }

    private fun sanitizeName(input: String): String {
        val cleaned = input.substringAfterLast('/')
            .replace(Regex("[\\u0000-\\u001F\\\\/:*?\"<>|]"), "_")
            .trim()
        return cleaned.take(180).ifBlank {
            "archivo_${SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())}"
        }
    }

    override fun onDestroy() {
        worker.shutdown()
        super.onDestroy()
    }
}
