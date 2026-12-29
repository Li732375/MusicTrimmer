package app.musictrimmer.audio

import java.util.concurrent.CancellationException

/** 可取消的背景工作。工作內容要定期呼叫 [check]。 */
class Job {
    @Volatile
    var cancelled = false
        private set

    fun cancel() {
        cancelled = true
    }

    fun check() {
        if (cancelled) throw CancellationException()
    }
}
