package mt.marvin.receipts

import android.app.job.JobInfo
import android.app.job.JobScheduler
import android.content.ComponentName
import android.content.Context
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.Properties
import java.util.concurrent.atomic.AtomicBoolean

/**
 * The offline queue. Each Send makes a folder of photos plus a small info file.
 * A one-off job uploads it to Drive as soon as there's internet; each photo is deleted only after Drive confirms it.
 */
object Outbox {
    const val PREFS = "receipts"
    private val sending = AtomicBoolean(false)

    class Batch(val dir: File, val info: Properties) {
        val tag get() = info.getProperty("tag", "Business")
        val count get() = photos().size
        val created get() = info.getProperty("created", "0").toLong()
        val error: String? get() = info.getProperty("error")
        fun photos() = dir.listFiles { f -> f.name != "info.txt" }?.sortedBy { it.name } ?: emptyList()
        fun save() = File(dir, "info.txt").outputStream().use { info.store(it, null) }
    }

    fun prefs(c: Context) = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private fun root(c: Context) = File(c.filesDir, "outbox").apply { mkdirs() }

    fun pending(c: Context): List<Batch> = (root(c).listFiles() ?: emptyArray())
        .filter { it.isDirectory && File(it, "info.txt").exists() }
        .map { d -> Batch(d, Properties().apply { File(d, "info.txt").inputStream().use { load(it) } }) }
        .sortedBy { it.created }

    /** Moves the prepared photos into a new outbox folder and starts sending. */
    fun add(c: Context, photos: List<File>, tag: String, category: String?, note: String,
            oneReceipt: Boolean, warranty: Boolean) {
        val now = System.currentTimeMillis()
        val id = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date(now)) + "-" + (1000..9999).random()
        val dir = File(root(c), id).apply { mkdirs() }
        photos.forEachIndexed { i, f ->
            val ext = if (f.name.endsWith(".pdf")) "pdf" else "jpg"
            val dest = File(dir, "receipt-%02d.%s".format(i + 1, ext))
            if (!f.renameTo(dest)) { f.copyTo(dest, true); f.delete() }
        }
        val info = Properties()
        info.setProperty("id", id)
        info.setProperty("created", now.toString())
        info.setProperty("tag", tag)
        if (!category.isNullOrBlank()) info.setProperty("category", category)
        if (note.isNotBlank()) info.setProperty("note", note.trim())
        info.setProperty("oneReceipt", oneReceipt.toString())
        info.setProperty("total", photos.size.toString())
        info.setProperty("warranty", warranty.toString())
        Batch(dir, info).save()
        ReceiptWidget.refresh(c)
        kick(c)
    }

    /** Asks Android to run the sender as soon as there's a connection. Nothing runs when the queue is empty. */
    fun kick(c: Context) {
        if (sending.get()) return
        val js = c.getSystemService(JobScheduler::class.java)
        val cn = ComponentName(c, SendJob::class.java)
        fun build(expedited: Boolean) = JobInfo.Builder(1, cn)
            .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
            .setPersisted(true)
            .setBackoffCriteria(30_000, JobInfo.BACKOFF_POLICY_EXPONENTIAL)
            .apply { if (expedited) setExpedited(true) }
            .build()
        val ok = try { js.schedule(build(true)) == JobScheduler.RESULT_SUCCESS } catch (_: Exception) { false }
        if (!ok) try { js.schedule(build(false)) } catch (_: Exception) {}
    }

    enum class Result { DONE, RETRY, NEEDS_SETUP }

    /** Uploads everything in the queue. Runs on a background thread. */
    fun sendAll(c: Context): Result {
        if (!sending.compareAndSet(false, true)) return Result.DONE
        try {
            val url = prefs(c).getString("driveUrl", "")!!.trim()
            var sent = 0
            while (true) {
                val batch = pending(c).firstOrNull { it.error != "setup" } ?: break
                if (url.isEmpty()) { markAll(c, "setup"); return Result.NEEDS_SETUP }
                try {
                    uploadBatch(url, batch)
                } catch (e: Uploader.SetupError) {
                    markAll(c, "setup")
                    Ui.toast(c, "Receipts not uploaded: " + e.message)
                    return Result.NEEDS_SETUP
                } catch (e: Exception) {
                    batch.info.setProperty("lastTry", (e.message ?: e.javaClass.simpleName).take(120))
                    batch.save()
                    ReceiptWidget.refresh(c)
                    return Result.RETRY
                }
                log(c, batch)
                batch.dir.deleteRecursively()
                sent++
                ReceiptWidget.refresh(c)
            }
            if (sent > 0) Ui.toast(c, if (sent == 1) "Receipts uploaded to Drive" else "$sent batches of receipts uploaded to Drive")
            return Result.DONE
        } finally {
            sending.set(false)
        }
    }

    private fun markAll(c: Context, err: String) {
        pending(c).forEach { it.info.setProperty("error", err); it.save() }
        ReceiptWidget.refresh(c)
    }

    /** After the Drive link is fixed, let held batches go again. */
    fun clearErrors(c: Context) {
        pending(c).forEach { it.info.remove("error"); it.save() }
    }

    /** One request per photo. Each photo is deleted from the phone only after Drive confirms it saved it. */
    private fun uploadBatch(url: String, b: Batch) {
        val i = b.info
        val total = i.getProperty("total", b.count.toString()).toInt()
        val one = i.getProperty("oneReceipt") == "true"
        val stamp = SimpleDateFormat("yyyy-MM-dd HH.mm", Locale.UK).format(Date(b.created))
        val taken = SimpleDateFormat("EEE d MMM yyyy, HH:mm", Locale.UK).format(Date(b.created))
        val label = listOfNotNull(i.getProperty("category"), i.getProperty("note")?.take(40))
            .joinToString(" - ").replace(Regex("[\\\\/|\\[\\]]"), " ")
        for (f in b.photos()) {
            val n = f.name.substringAfter("receipt-").substringBefore(".").toIntOrNull() ?: 1
            val ext = f.name.substringAfterLast('.')
            val name = "${b.tag} $stamp" + (if (label.isBlank()) "" else " $label") +
                " [b${i.getProperty("id")} ${if (one && total > 1) "page " else ""}$n of $total].$ext"
            val req = JSONObject()
                .put("tag", b.tag)
                .put("category", i.getProperty("category") ?: "")
                .put("note", i.getProperty("note") ?: "")
                .put("warranty", i.getProperty("warranty") == "true")
                .put("oneReceipt", one)
                .put("batch", i.getProperty("id"))
                .put("taken", taken)
                .put("index", n)
                .put("total", total)
                .put("name", name.replace(Regex("\\s+"), " "))
                .put("data", Base64.encodeToString(f.readBytes(), Base64.NO_WRAP))
            Uploader.post(url, req)
            f.delete()
        }
    }

    private fun log(c: Context, b: Batch) {
        val p = prefs(c)
        val arr = try { JSONArray(p.getString("log", "[]")) } catch (_: Exception) { JSONArray() }
        val o = JSONObject()
            .put("time", System.currentTimeMillis())
            .put("tag", b.tag)
            .put("count", b.info.getProperty("total", "0").toInt())
            .put("category", b.info.getProperty("category") ?: "")
            .put("note", b.info.getProperty("note") ?: "")
        val out = JSONArray().put(o)
        for (k in 0 until minOf(arr.length(), 19)) out.put(arr.get(k))
        p.edit().putString("log", out.toString()).apply()
    }

    fun history(c: Context): List<JSONObject> {
        val arr = try { JSONArray(prefs(c).getString("log", "[]")) } catch (_: Exception) { JSONArray() }
        return (0 until arr.length()).map { arr.getJSONObject(it) }
    }
}
