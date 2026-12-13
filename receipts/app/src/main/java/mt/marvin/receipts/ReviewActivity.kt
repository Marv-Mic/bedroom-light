package mt.marvin.receipts

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.net.Uri
import android.os.Bundle
import android.provider.MediaStore
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.CheckBox
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.google.mlkit.vision.documentscanner.GmsDocumentScannerOptions
import com.google.mlkit.vision.documentscanner.GmsDocumentScanning
import com.google.mlkit.vision.documentscanner.GmsDocumentScanningResult
import java.io.File
import kotlin.concurrent.thread
import kotlin.math.max

/** Opens the receipt scanner, then lets you tag the batch and send it. Also receives screenshots shared from other apps. */
class ReviewActivity : Activity() {
    companion object {
        const val ACTION_SCAN = "mt.marvin.receipts.SCAN"
        private const val REQ_SCAN = 1
        private const val REQ_PICK = 2
        private const val MAX_EDGE = 2000
        val BUSINESS = listOf("Timber", "Hardware", "Tools", "Finishes", "Consumables", "Fuel", "Other")
        val PERSONAL = listOf("Groceries", "Fuel", "Eating out", "Home", "Electronics", "Health", "Other")
    }

    private val items = mutableListOf<File>()
    private lateinit var staging: File
    private lateinit var thumbs: LinearLayout
    private lateinit var title: TextView
    private lateinit var sendBtn: TextView
    private lateinit var chips: LinearLayout
    private lateinit var oneBox: CheckBox
    private lateinit var warrantyBox: CheckBox
    private lateinit var note: EditText
    private lateinit var bizChip: TextView
    private lateinit var personalChip: TextView
    private var tag = "Business"
    private var category: String? = null
    private var busy = 0

    private fun dp(v: Number) = Ui.dp(this, v)

    override fun onCreate(saved: Bundle?) {
        super.onCreate(saved)
        staging = File(cacheDir, "staging")
        if (saved == null) staging.deleteRecursively()
        staging.mkdirs()
        staging.listFiles()?.sortedBy { it.name }?.let { items.addAll(it) }
        tag = Outbox.prefs(this).getString("lastTag", "Business")!!
        setContentView(build())
        render()
        handle(intent)
    }

    override fun onNewIntent(i: Intent) {
        super.onNewIntent(i)
        handle(i)
    }

    private fun handle(i: Intent?) {
        when (i?.action) {
            ACTION_SCAN -> if (items.isEmpty()) scan()
            Intent.ACTION_SEND -> {
                @Suppress("DEPRECATION")
                (i.getParcelableExtra<Uri>(Intent.EXTRA_STREAM))?.let { importUris(listOf(it)) }
            }
            Intent.ACTION_SEND_MULTIPLE -> {
                @Suppress("DEPRECATION")
                i.getParcelableArrayListExtra<Uri>(Intent.EXTRA_STREAM)?.let { importUris(it) }
            }
        }
        i?.action = null // don't run again on rotation/return
    }

    // ---------- Screen ----------

    private fun build(): View {
        val c = this
        val content = LinearLayout(c).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(20), dp(20), dp(20))
        }
        val top = Ui.row(c).apply { gravity = Gravity.CENTER_VERTICAL }
        title = Ui.text(c, "Receipts", 24f, bold = true)
        top.addView(title, Ui.lp(0, WRAP_CONTENT, 1f))
        top.addView(Ui.text(c, "Settings", 14f, R.color.accent, true).apply {
            setPadding(dp(12), dp(8), 0, dp(8))
            setOnClickListener { startActivity(Intent(c, SettingsActivity::class.java)) }
        })
        content.addView(top)

        thumbs = Ui.row(c)
        content.addView(HorizontalScrollView(c).apply {
            isHorizontalScrollBarEnabled = false
            addView(thumbs)
            setPadding(0, dp(16), 0, dp(4))
        })

        val adds = Ui.row(c)
        adds.addView(Ui.button(c, "Scan more") { scan() }, Ui.lp(0, WRAP_CONTENT, 1f, dp(10)))
        adds.addView(Ui.button(c, "From gallery") { pick() }, Ui.lp(0, WRAP_CONTENT, 1f))
        content.addView(adds, Ui.lp(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(12) })

        oneBox = CheckBox(c).apply {
            text = "These photos are one long receipt"
            setTextColor(Ui.color(c, R.color.fg))
            setOnCheckedChangeListener { _, _ -> render() }
        }
        content.addView(oneBox, Ui.lp(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(8) })

        content.addView(Ui.label(c, "WHO PAID"))
        val seg = Ui.row(c)
        bizChip = Ui.chip(c, "Business") { setTag("Business") }.apply { textSize = 16f; setPadding(0, dp(14), 0, dp(14)) }
        personalChip = Ui.chip(c, "Personal") { setTag("Personal") }.apply { textSize = 16f; setPadding(0, dp(14), 0, dp(14)) }
        seg.addView(bizChip, Ui.lp(0, WRAP_CONTENT, 1f, dp(10)))
        seg.addView(personalChip, Ui.lp(0, WRAP_CONTENT, 1f))
        content.addView(seg)

        content.addView(Ui.label(c, "CATEGORY (OPTIONAL)"))
        chips = Ui.row(c)
        content.addView(HorizontalScrollView(c).apply { isHorizontalScrollBarEnabled = false; addView(chips) })

        warrantyBox = CheckBox(c).apply {
            text = "Has a warranty, keep the receipt"
            setTextColor(Ui.color(c, R.color.fg))
        }
        content.addView(warrantyBox, Ui.lp(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(10) })

        content.addView(Ui.label(c, "NOTE (OPTIONAL)"))
        note = EditText(c).apply {
            hint = "e.g. ash boards for the chest commission"
            setHintTextColor(Ui.color(c, R.color.muted))
            setTextColor(Ui.color(c, R.color.fg))
            background = Ui.round(c, R.color.card, 16)
            setPadding(dp(16), dp(14), dp(16), dp(14))
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            maxLines = 3
        }
        content.addView(note, Ui.lp(MATCH_PARENT, WRAP_CONTENT))

        val root = LinearLayout(c).apply { orientation = LinearLayout.VERTICAL }
        root.addView(ScrollView(c).apply { addView(content) }, Ui.lp(MATCH_PARENT, 0, 1f))
        sendBtn = Ui.button(c, "Send", primary = true) { send() }.apply { textSize = 17f; setPadding(0, dp(17), 0, dp(17)) }
        root.addView(FrameLayout(c).apply {
            setPadding(dp(20), dp(8), dp(20), dp(20))
            addView(sendBtn, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        })
        setTag(tag)
        return root
    }

    private fun setTag(t: String) {
        tag = t
        Ui.setOn(bizChip, t == "Business")
        Ui.setOn(personalChip, t == "Personal")
        warrantyBox.visibility = if (t == "Personal") View.VISIBLE else View.GONE
        val list = if (t == "Business") BUSINESS else PERSONAL
        if (category !in list) category = null
        chips.removeAllViews()
        for (name in list) {
            val chip = Ui.chip(this, name) { v ->
                category = if (category == name) null else name
                for (k in 0 until chips.childCount) (chips.getChildAt(k) as TextView).let { Ui.setOn(it, it.text == category) }
            }
            Ui.setOn(chip, name == category)
            chips.addView(chip, Ui.lp(WRAP_CONTENT, WRAP_CONTENT, end = dp(8)))
        }
    }

    private fun render() {
        thumbs.removeAllViews()
        for (f in items.toList()) {
            val frame = FrameLayout(this)
            val img = ImageView(this).apply {
                scaleType = ImageView.ScaleType.CENTER_CROP
                clipToOutline = true
                background = Ui.round(this@ReviewActivity, R.color.card, 14)
                setImageBitmap(thumb(f))
            }
            frame.addView(img, FrameLayout.LayoutParams(dp(92), dp(124)))
            frame.addView(TextView(this).apply {
                text = "✕"
                gravity = Gravity.CENTER
                textSize = 13f
                setTextColor(Ui.color(this@ReviewActivity, R.color.on_accent))
                background = Ui.round(this@ReviewActivity, R.color.accent, 14)
                setOnClickListener { items.remove(f); f.delete(); render() }
            }, FrameLayout.LayoutParams(dp(28), dp(28), Gravity.TOP or Gravity.END).apply { setMargins(0, dp(4), dp(4), 0) })
            thumbs.addView(frame, Ui.lp(WRAP_CONTENT, WRAP_CONTENT, end = dp(10)))
        }
        if (items.isEmpty()) {
            thumbs.addView(Ui.text(this, if (busy > 0) "Preparing photos…" else "No photos yet. Tap Scan more.", 14f, R.color.muted)
                .apply { setPadding(dp(4), dp(20), 0, dp(20)) })
        }
        oneBox.visibility = if (items.size > 1) View.VISIBLE else View.GONE
        val n = items.size
        title.text = when (n) { 0 -> "Receipts"; 1 -> "1 photo"; else -> "$n photos" }
        sendBtn.text = when {
            busy > 0 -> "Preparing…"
            n == 0 -> "Send"
            n == 1 || oneBox.isChecked -> "Send 1 receipt"
            else -> "Send $n receipts"
        }
        sendBtn.alpha = if (n == 0 || busy > 0) 0.5f else 1f
    }

    private fun thumb(f: File): Bitmap? = try {
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(f.path, o)
        o.inSampleSize = max(1, max(o.outWidth, o.outHeight) / dp(240))
        o.inJustDecodeBounds = false
        BitmapFactory.decodeFile(f.path, o)
    } catch (_: Exception) { null }

    // ---------- Getting photos ----------

    private fun scan() {
        val opts = GmsDocumentScannerOptions.Builder()
            .setGalleryImportAllowed(true)
            .setPageLimit(30)
            .setResultFormats(GmsDocumentScannerOptions.RESULT_FORMAT_JPEG)
            .setScannerMode(GmsDocumentScannerOptions.SCANNER_MODE_FULL)
            .build()
        GmsDocumentScanning.getClient(opts).getStartScanIntent(this)
            .addOnSuccessListener { sender ->
                try { startIntentSenderForResult(sender, REQ_SCAN, null, 0, 0, 0) } catch (e: Exception) { scanFailed(e) }
            }
            .addOnFailureListener { scanFailed(it) }
    }

    private fun scanFailed(e: Exception) {
        Ui.toast(this, "Scanner not available (${e.message}). Opening the camera instead.")
        try {
            startActivityForResult(Intent(MediaStore.ACTION_IMAGE_CAPTURE).also { cameraIntent(it) }, REQ_PICK)
        } catch (_: Exception) { pick() }
    }

    private var cameraFile: File? = null
    private fun cameraIntent(i: Intent) {
        val f = File(staging, "cam-${System.nanoTime()}.jpg")
        cameraFile = f
        val uri = androidx.core.content.FileProvider.getUriForFile(this, "$packageName.files", f)
        i.putExtra(MediaStore.EXTRA_OUTPUT, uri)
        i.addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION or Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }

    private fun pick() {
        val i = Intent(MediaStore.ACTION_PICK_IMAGES)
            .putExtra(MediaStore.EXTRA_PICK_IMAGES_MAX, MediaStore.getPickImagesMaxLimit())
        try { startActivityForResult(i, REQ_PICK) } catch (_: Exception) {
            startActivityForResult(Intent(Intent.ACTION_GET_CONTENT).setType("image/*")
                .putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true), REQ_PICK)
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(req: Int, result: Int, data: Intent?) {
        super.onActivityResult(req, result, data)
        val uris = mutableListOf<Uri>()
        if (result == RESULT_OK) {
            if (req == REQ_SCAN) {
                GmsDocumentScanningResult.fromActivityResultIntent(data)?.pages?.forEach { uris.add(it.imageUri) }
            } else {
                val clip = data?.clipData
                if (clip != null) for (k in 0 until clip.itemCount) uris.add(clip.getItemAt(k).uri)
                else data?.data?.let { uris.add(it) }
                val cam = cameraFile
                if (uris.isEmpty() && cam != null && cam.length() > 0) uris.add(Uri.fromFile(cam))
            }
        }
        cameraFile?.let { if (!uris.contains(Uri.fromFile(it))) it.delete() }
        cameraFile = null
        if (uris.isNotEmpty()) importUris(uris)
        else if (items.isEmpty() && busy == 0) finish()
    }

    /** Shrinks each photo to a clear but small JPEG (about 300-600 KB) so Gmail storage lasts. */
    private fun importUris(uris: List<Uri>) {
        busy++
        render()
        thread {
            val added = mutableListOf<File>()
            var failed = 0
            for (u in uris) {
                val out = File(staging, "${System.currentTimeMillis()}-${added.size}.jpg")
                try {
                    val bmp = ImageDecoder.decodeBitmap(ImageDecoder.createSource(contentResolver, u)) { dec, info, _ ->
                        val w = info.size.width; val h = info.size.height
                        val m = max(w, h)
                        if (m > MAX_EDGE) dec.setTargetSize(w * MAX_EDGE / m, h * MAX_EDGE / m)
                        dec.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                    }
                    out.outputStream().use { bmp.compress(Bitmap.CompressFormat.JPEG, 82, it) }
                    bmp.recycle()
                    added.add(out)
                } catch (_: Exception) { failed++; out.delete() }
                if (u.scheme == "file") u.path?.let { p -> if (p.startsWith(staging.path)) File(p).delete() }
            }
            runOnUiThread {
                busy--
                items.addAll(added)
                if (failed > 0) Ui.toast(this, "$failed photo(s) couldn't be read")
                render()
                if (items.isEmpty() && busy == 0) finish()
            }
        }
    }

    // ---------- Sending ----------

    private fun send() {
        if (items.isEmpty() || busy > 0) return
        val files = items.toList()
        val p = Outbox.prefs(this)
        p.edit().putString("lastTag", tag).apply()
        val hasAccount = !p.getString("email", "").isNullOrBlank() && !p.getString("password", "").isNullOrBlank()
        val t = tag; val cat = category; val n = note.text.toString()
        val one = oneBox.isChecked && files.size > 1
        val warranty = t == "Personal" && warrantyBox.isChecked
        Outbox.add(applicationContext, files, t, cat, n, one, warranty)
        items.clear()
        Ui.toast(this, if (hasAccount) "Sending to your accountant…" else "Saved. Add your Gmail in Receipts settings to send it.")
        if (!hasAccount) startActivity(Intent(this, SettingsActivity::class.java))
        finish()
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (items.isEmpty()) { finish(); return }
        AlertDialog.Builder(this)
            .setMessage("Discard ${items.size} photo(s)?")
            .setPositiveButton("Discard") { _, _ -> items.forEach { it.delete() }; items.clear(); finish() }
            .setNegativeButton("Keep", null)
            .show()
    }
}
