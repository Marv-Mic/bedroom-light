package mt.marvin.receipts

import android.app.job.JobInfo
import android.app.job.JobScheduler
import android.content.ComponentName
import android.content.Context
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
 * A one-off job sends it as soon as there's internet; the folder is deleted only after Gmail accepts it.
 */
object Outbox {
    const val PREFS = "receipts"
    private const val MAX_PART_BYTES = 15L * 1024 * 1024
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

    /** Sends everything in the queue. Runs on a background thread. */
    fun sendAll(c: Context): Result {
        if (!sending.compareAndSet(false, true)) return Result.DONE
        try {
            val p = prefs(c)
            val user = p.getString("email", "")!!.trim()
            val pass = p.getString("password", "")!!.replace(" ", "")
            var sent = 0
            while (true) {
                val batch = pending(c).firstOrNull { it.error != "setup" } ?: break
                if (user.isEmpty() || pass.isEmpty()) { markAll(c, "setup"); return Result.NEEDS_SETUP }
                try {
                    sendBatch(user, pass, batch)
                } catch (e: Mailer.AuthError) {
                    markAll(c, "setup")
                    Ui.toast(c, "Receipts not sent: Gmail refused the app password. Open Receipts to fix it.")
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
            if (sent > 0) Ui.toast(c, if (sent == 1) "Receipts sent" else "$sent batches of receipts sent")
            return Result.DONE
        } finally {
            sending.set(false)
        }
    }

    private fun markAll(c: Context, err: String) {
        pending(c).forEach { it.info.setProperty("error", err); it.save() }
        ReceiptWidget.refresh(c)
    }

    /** After the Gmail details are fixed, let held batches go again. */
    fun clearErrors(c: Context) {
        pending(c).forEach { it.info.remove("error"); it.save() }
    }

    fun plusAddress(email: String): String {
        val at = email.indexOf('@')
        if (at <= 0) return email
        val local = email.substring(0, at).substringBefore('+')
        return local + "+receipts" + email.substring(at)
    }

    private fun sendBatch(user: String, pass: String, b: Batch) {
        val photos = b.photos()
        // Gmail takes up to 25 MB per email; split big batches.
        val parts = mutableListOf<MutableList<File>>()
        var size = 0L
        for (f in photos) {
            if (parts.isEmpty() || size + f.length() > MAX_PART_BYTES) { parts.add(mutableListOf()); size = 0 }
            parts.last().add(f); size += f.length()
        }
        if (parts.isEmpty()) return
        val done = b.info.getProperty("partsSent", "0").toInt()
        for (i in done until parts.size) {
            val partLabel = if (parts.size > 1) " (part ${i + 1} of ${parts.size})" else ""
            Mailer.send(user, pass, plusAddress(user), subject(b) + partLabel, body(b, photos.size, i, parts.size), parts[i])
            b.info.setProperty("partsSent", (i + 1).toString()); b.save()
        }
    }

    fun subject(b: Batch): String {
        val i = b.info
        val bits = listOfNotNull(i.getProperty("category"), i.getProperty("note")?.take(60))
        val n = b.count
        val what = if (n == 1 || i.getProperty("oneReceipt") == "true") "1 receipt" else "$n receipts"
        return "[Receipt-${b.tag}] " + (if (bits.isEmpty()) "" else bits.joinToString(" · ") + " · ") + what
    }

    private fun body(b: Batch, total: Int, part: Int, parts: Int): String {
        val i = b.info
        val taken = SimpleDateFormat("EEE d MMM yyyy, HH:mm", Locale.UK).format(Date(b.created))
        val one = i.getProperty("oneReceipt") == "true"
        return buildString {
            append("Sent from the Receipts app on Marvin's phone. Please log these in the ledger.\n\n")
            append("Type: ${b.tag}\n")
            append("Category: ${i.getProperty("category") ?: "(not set, please decide)"}\n")
            append("Note: ${i.getProperty("note") ?: "(none)"}\n")
            append("Warranty: ${if (i.getProperty("warranty") == "true") "YES, keep this receipt" else "not flagged"}\n")
            append("Photos: $total, ${if (one && total > 1) "all one long receipt" else "each photo is a separate receipt"}\n")
            if (parts > 1) append("Email: part ${part + 1} of $parts\n")
            append("Taken: $taken\n")
            append("Batch: ${i.getProperty("id")}\n")
        }
    }

    private fun log(c: Context, b: Batch) {
        val p = prefs(c)
        val arr = try { JSONArray(p.getString("log", "[]")) } catch (_: Exception) { JSONArray() }
        val o = JSONObject()
            .put("time", System.currentTimeMillis())
            .put("tag", b.tag)
            .put("count", b.count)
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
