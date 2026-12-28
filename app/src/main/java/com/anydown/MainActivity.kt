package com.anydown

import android.app.Activity
import android.content.*
import android.os.*
import android.provider.MediaStore
import android.view.WindowManager
import android.webkit.MimeTypeMap
import android.webkit.URLUtil
import android.widget.*
import com.yausername.ffmpeg.FFmpeg
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLRequest
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors

class MainActivity : Activity() {
    private val types = listOf("Video (MP4)", "Audio (MP3)", "Image / Thumbnail", "GIF", "Original file")
    private val worker = Executors.newSingleThreadExecutor()
    private lateinit var input: EditText
    private lateinit var spinner: Spinner
    private lateinit var status: TextView
    private lateinit var bar: ProgressBar
    private val buttons = mutableListOf<Button>()

    // ojana link er jonno: analyze theke pawa tottho
    private var checkedUrl = ""
    private var directKind: Int? = null   // direct file hole tar type
    private var thumb: String? = null

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(48, 48, 48, 48) }
        input = EditText(this).apply { hint = "Ekhane link paste korun"; maxLines = 3 }
        spinner = Spinner(this).apply {
            adapter = ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_dropdown_item, types)
        }
        status = TextView(this).apply { textSize = 16f; setPadding(0, 24, 0, 24) }
        bar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal)
        fun button(label: String, action: () -> Unit) = Button(this).apply {
            text = label; setOnClickListener { action() }; buttons += this
        }
        box.addView(input)
        box.addView(button("Paste & Check") {
            val clip = getSystemService(ClipboardManager::class.java).primaryClip
            input.setText(clip?.getItemAt(0)?.coerceToText(this)?.toString() ?: "")
            analyze()
        })
        box.addView(button("Check link") { analyze() })
        box.addView(spinner)
        box.addView(button("Download") { download() })
        box.addView(bar)
        box.addView(status)
        setContentView(box)

        run("Engine chalu hocche...") {
            YoutubeDL.getInstance().init(applicationContext)
            FFmpeg.getInstance().init(applicationContext)
            // social site bodlay, tai engine update dorkar
            runCatching { YoutubeDL.getInstance().updateYoutubeDL(applicationContext, YoutubeDL.UpdateChannel.STABLE) }
            say("Ready")
        }
        handleShare(intent)
    }

    override fun onNewIntent(i: Intent) { super.onNewIntent(i); handleShare(i) }

    private fun handleShare(i: Intent) {
        val text = i.getStringExtra(Intent.EXTRA_TEXT) ?: return
        input.setText(text)
        analyze()
    }

    private fun link() = Regex("https?://\\S+").find(input.text.toString())?.value

    private fun say(s: String) = runOnUiThread { status.text = s }

    private fun run(msg: String, job: () -> Unit) {
        buttons.forEach { it.isEnabled = false }
        status.text = msg
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        worker.execute {
            try { job() } catch (e: Exception) { say("Error: ${e.message}") }
            runOnUiThread {
                buttons.forEach { it.isEnabled = true }
                bar.isIndeterminate = false
                window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            }
        }
    }

    private fun open(url: String) = (URL(url).openConnection() as HttpURLConnection).apply {
        setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 13)")
        connectTimeout = 20000; readTimeout = 30000
    }

    private fun analyze() {
        val url = link() ?: run { status.text = "Sothik link din"; return }
        bar.isIndeterminate = true
        run("Link check hocche...") { inspect(url) }
    }

    private fun inspect(url: String) {
        directKind = null; thumb = null
        val c = open(url)
        val mime = c.contentType?.substringBefore(';')?.trim() ?: ""
        c.disconnect()
        val kind: Int
        if (mime.isNotEmpty() && mime != "text/html" && c.responseCode < 400) {
            kind = when {
                mime == "image/gif" -> 3
                mime.startsWith("image/") -> 2
                mime.startsWith("video/") -> 0
                mime.startsWith("audio/") -> 1
                else -> 4
            }
            directKind = kind
        } else {
            kind = try {
                val info = YoutubeDL.getInstance().getInfo(url)
                thumb = info.thumbnail
                                val noVideo = info.formats?.let { list -> list.isNotEmpty() && list.all { it.vcodec == "none" } } == true
                if (noVideo || info.ext in listOf("mp3", "m4a", "opus")) 1 else 0
            } catch (e: Exception) {
                thumb = pageImage(url) ?: throw e
                2
            }
        }
        checkedUrl = url
        runOnUiThread { spinner.setSelection(kind) }
        say("Paoa geche: ${types[kind]}. Chaile type bodle Download chapun.")
    }

    private fun pageImage(url: String): String? {
        val html = open(url).inputStream.bufferedReader().use { it.readText() }
        val tag = Regex("<meta[^>]+og:image[\"'][^>]*>").find(html)?.value ?: return null
        return Regex("content=[\"']([^\"']+)").find(tag)?.groupValues?.get(1)?.replace("&amp;", "&")
    }

    private fun download() {
        val url = link() ?: run { status.text = "Sothik link din"; return }
        val chosen = spinner.selectedItemPosition
        bar.progress = 0
        run("Download hocche...") {
            var type = chosen
            if (url != checkedUrl) {
                inspect(url)
                type = spinner.selectedItemPosition.let { directKind ?: if (thumb != null && chosen == 2) 2 else chosen }
            }
            val dir = File(cacheDir, "job").apply { deleteRecursively(); mkdirs() }
            when {
                type == 4 || type == directKind -> fetch(url, dir)
                type == 2 && directKind == null -> fetch(thumb ?: pageImage(url) ?: error("Image paoa jayni"), dir)
                type == 2 -> error("Ei file theke image banano jabe na")
                else -> ytdlp(url, type, dir)
            }
            val files = dir.listFiles()?.filter { !it.name.endsWith(".part") }.orEmpty()
            if (files.isEmpty()) error("Kono file paoa jayni")
            files.forEach { save(it) }
            say("Shesh! Download/AnyDown folder e ${files.size} ta file ache.")
        }
    }

    private fun fetch(url: String, dir: File) {
        val c = open(url)
        if (c.responseCode >= 400) error("Server error ${c.responseCode}")
        val name = URLUtil.guessFileName(c.url.toString(), c.getHeaderField("Content-Disposition"), c.contentType?.substringBefore(';'))
        val total = c.contentLengthLong
        var done = 0L
        c.inputStream.use { src ->
            File(dir, name).outputStream().use { out ->
                val buf = ByteArray(65536)
                while (true) {
                    val n = src.read(buf)
                    if (n < 0) break
                    out.write(buf, 0, n)
                    done += n
                    if (total > 0) runOnUiThread { bar.progress = (done * 100 / total).toInt() }
                }
            }
        }
    }

    private fun ytdlp(url: String, type: Int, dir: File) {
        val r = YoutubeDLRequest(url)
        r.addOption("-o", "${dir.absolutePath}/%(title).60B.%(ext)s")
        r.addOption("--no-playlist")
        r.addOption("--no-mtime")
        when (type) {
            0 -> {
                r.addOption("-f", "bv*[height<=1080]+ba/b")
                r.addOption("-S", "vcodec:h264,acodec:m4a")
                r.addOption("--merge-output-format", "mp4")
                r.addOption("--remux-video", "mp4")
            }
            1 -> { r.addOption("-x"); r.addOption("--audio-format", "mp3") }
            3 -> {
                r.addOption("-f", "bv*[height<=480]/b[height<=480]/b")
                r.addOption("--recode-video", "gif")
            }
        }
        YoutubeDL.getInstance().execute(r) { p, _, _ -> runOnUiThread { bar.progress = p.toInt() } }
    }

    private fun save(f: File) {
        val values = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, f.name)
            put(MediaStore.Downloads.MIME_TYPE, MimeTypeMap.getSingleton()
                .getMimeTypeFromExtension(f.extension.lowercase()) ?: "application/octet-stream")
            put(MediaStore.Downloads.RELATIVE_PATH, "Download/AnyDown")
        }
        val uri = contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: error("Save kora gelo na")
        contentResolver.openOutputStream(uri)!!.use { out -> f.inputStream().use { it.copyTo(out) } }
        f.delete()
    }
}
