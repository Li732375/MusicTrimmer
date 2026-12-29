package app.musictrimmer.audio

import android.media.MediaCodec
import android.media.MediaFormat
import android.os.Handler
import android.os.HandlerThread
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** 解碼和編碼時要做的事。都在同一條背景執行緒上依序呼叫。 */
interface CodecWork {
    /** 填一塊資料並交給 [codec]，回傳是不是最後一塊。 */
    fun onInput(codec: MediaCodec, index: Int): Boolean
    /** 處理一塊結果；用完由 [runToEnd] 歸還。 */
    fun onOutput(codec: MediaCodec, index: Int, info: MediaCodec.BufferInfo)
    fun onFormat(format: MediaFormat)
}

/**
 * 設定、啟動並跑到結束才返回。由系統通知哪一塊好了，比輪流詢問快。
 * 失敗或取消時丟出例外；返回後保證不會再呼叫 [work]。
 */
fun MediaCodec.runToEnd(format: MediaFormat, flags: Int, job: Job, work: CodecWork) {
    val finished = CountDownLatch(1)
    var error: Throwable? = null
    val thread = HandlerThread("codec").apply { start() }
    try {
        setCallback(object : MediaCodec.Callback() {
            private var inputDone = false

            override fun onInputBufferAvailable(codec: MediaCodec, index: Int) = step {
                if (!inputDone) inputDone = work.onInput(codec, index)
            }

            override fun onOutputBufferAvailable(codec: MediaCodec, index: Int, info: MediaCodec.BufferInfo) = step {
                work.onOutput(codec, index, info)
                codec.releaseOutputBuffer(index, false)
                if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) finished.countDown()
            }

            override fun onOutputFormatChanged(codec: MediaCodec, format: MediaFormat) = step { work.onFormat(format) }

            override fun onError(codec: MediaCodec, e: MediaCodec.CodecException) = step { throw e }

            /** 結束、失敗或取消後，剩下的通知都不處理。 */
            private inline fun step(action: () -> Unit) {
                if (finished.count == 0L || job.cancelled) return
                try {
                    action()
                } catch (e: Throwable) {
                    error = e
                    finished.countDown()
                }
            }
        }, Handler(thread.looper))
        configure(format, null, null, flags)
        start()
        while (!finished.await(CHECK_MS, TimeUnit.MILLISECONDS)) job.check()
    } finally {
        thread.quit()
        thread.join()
    }
    error?.let { throw it }
    job.check()
}

private const val CHECK_MS = 20L
