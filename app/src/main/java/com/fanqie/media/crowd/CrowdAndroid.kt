package com.fanqie.media.crowd
import android.content.Context
import com.fanqie.media.consent.ConsentState
import java.io.File
import kotlinx.coroutines.CoroutineScope
object CrowdClient {
    const val QUEUE_FILE = "crowd_report_queue.jsonl"
    const val STATE_FILE = "crowd_report_state.json"
    fun create(context: Context, consent: ConsentState, scope: CoroutineScope): CrowdReporter {
        val app = context.applicationContext
        return CrowdReporter(
            consent = consent,
            queue = CrowdQueue(File(app.filesDir, QUEUE_FILE)),
            state = FileCrowdLastSuccessStore(File(app.filesDir, STATE_FILE)),
            transport = HttpCrowdTransport(),
            scope = scope,
            onRanking = { ranking -> CrowdRankingStore.install(app, ranking)
            },)
    }
}
