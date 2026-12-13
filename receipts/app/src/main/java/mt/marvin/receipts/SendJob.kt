package mt.marvin.receipts

import android.app.job.JobParameters
import android.app.job.JobService
import kotlin.concurrent.thread

/** One-off job that empties the outbox when there's internet. It stops scheduling itself once the queue is empty. */
class SendJob : JobService() {
    override fun onStartJob(params: JobParameters): Boolean {
        thread {
            val r = Outbox.sendAll(applicationContext)
            jobFinished(params, r == Outbox.Result.RETRY)
        }
        return true
    }

    override fun onStopJob(params: JobParameters) = true
}
