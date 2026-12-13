package mt.marvin.receipts

import android.util.Base64
import java.io.BufferedOutputStream
import java.io.BufferedReader
import java.io.File
import java.io.IOException
import java.io.InputStreamReader
import java.net.InetSocketAddress
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory

/** A tiny Gmail sender (SMTP over TLS with an app password). No extra libraries needed. */
object Mailer {
    class AuthError(msg: String) : IOException(msg)

    private const val HOST = "smtp.gmail.com"

    fun send(user: String, pass: String, to: String, subject: String, body: String, files: List<File>) {
        val sock = SSLSocketFactory.getDefault().createSocket() as SSLSocket
        try {
            sock.connect(InetSocketAddress(HOST, 465), 15000)
            sock.soTimeout = 60000
            sock.startHandshake()
            if (!HttpsURLConnection.getDefaultHostnameVerifier().verify(HOST, sock.session)) {
                throw IOException("Gmail's certificate didn't match")
            }
            val input = BufferedReader(InputStreamReader(sock.inputStream, Charsets.US_ASCII))
            val out = BufferedOutputStream(sock.outputStream, 64 * 1024)

            fun reply(): Pair<Int, String> {
                var line: String
                do {
                    line = input.readLine() ?: throw IOException("Gmail closed the connection")
                } while (line.length > 3 && line[3] == '-')
                return (line.take(3).toIntOrNull() ?: 0) to line
            }
            fun cmd(text: String, expect: Int): Pair<Int, String> {
                out.write((text + "\r\n").toByteArray(Charsets.UTF_8)); out.flush()
                val r = reply()
                if (r.first != expect) throw IOException(r.second)
                return r
            }

            if (reply().first != 220) throw IOException("Gmail didn't answer")
            cmd("EHLO receipts.local", 250)
            val token = Base64.encodeToString("\u0000$user\u0000$pass".toByteArray(Charsets.UTF_8), Base64.NO_WRAP)
            out.write("AUTH PLAIN $token\r\n".toByteArray()); out.flush()
            val auth = reply()
            if (auth.first == 534 || auth.first == 535) throw AuthError("Gmail refused the address or app password")
            if (auth.first != 235) throw IOException(auth.second)
            cmd("MAIL FROM:<$user>", 250)
            cmd("RCPT TO:<$to>", 250)
            cmd("DATA", 354)
            writeMessage(out, user, to, subject, body, files)
            cmd(".", 250)
            try { cmd("QUIT", 221) } catch (_: Exception) {}
        } finally {
            try { sock.close() } catch (_: Exception) {}
        }
    }

    private fun header(text: String): String =
        if (text.all { it.code in 32..126 }) text
        else "=?UTF-8?B?" + Base64.encodeToString(text.toByteArray(Charsets.UTF_8), Base64.NO_WRAP) + "?="

    private fun writeMessage(out: BufferedOutputStream, from: String, to: String, subject: String, body: String, files: List<File>) {
        val b = "----=_receipts_" + UUID.randomUUID().toString().replace("-", "")
        val date = SimpleDateFormat("EEE, dd MMM yyyy HH:mm:ss Z", Locale.US).format(Date())
        fun w(s: String) = out.write(s.toByteArray(Charsets.UTF_8))
        w("From: Receipts app <$from>\r\n")
        w("To: <$to>\r\n")
        w("Subject: ${header(subject)}\r\n")
        w("Date: $date\r\n")
        w("Message-ID: <${UUID.randomUUID()}@receipts.local>\r\n")
        w("MIME-Version: 1.0\r\n")
        w("Content-Type: multipart/mixed; boundary=\"$b\"\r\n\r\n")
        w("--$b\r\nContent-Type: text/plain; charset=UTF-8\r\nContent-Transfer-Encoding: base64\r\n\r\n")
        w(Base64.encodeToString(body.toByteArray(Charsets.UTF_8), Base64.CRLF))
        w("\r\n")
        for (f in files) {
            val type = if (f.name.endsWith(".pdf")) "application/pdf" else "image/jpeg"
            w("--$b\r\nContent-Type: $type; name=\"${f.name}\"\r\nContent-Transfer-Encoding: base64\r\n")
            w("Content-Disposition: attachment; filename=\"${f.name}\"\r\n\r\n")
            out.write(Base64.encode(f.readBytes(), Base64.CRLF))
            w("\r\n")
        }
        w("--$b--\r\n")
    }
}
