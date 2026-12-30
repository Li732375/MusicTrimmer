package app.musictrimmer

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Rect
import android.media.AudioManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.DocumentsContract
import android.provider.Settings
import android.text.Editable
import android.text.InputType
import android.text.TextUtils
import android.text.TextWatcher
import android.view.Gravity
import android.view.Menu
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.WindowInsets
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.BaseAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.ScrollView
import android.widget.TextView
import app.musictrimmer.audio.ClipExporter
import app.musictrimmer.audio.Fade
import app.musictrimmer.audio.SaveFormat
import app.musictrimmer.audio.Selection
import app.musictrimmer.audio.formatTime
import app.musictrimmer.audio.spokenLength

class MainActivity : Activity() {

    private lateinit var trimmer: Trimmer
    private lateinit var ui: Ui
    private lateinit var root: FrameLayout
    private var shown: Screen? = null
    private var refresh: () -> Unit = {}
    private var dialog: AlertDialog? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        volumeControlStream = AudioManager.STREAM_MUSIC // 音量鍵永遠調音樂音量
        ui = Ui(this)
        root = FrameLayout(this)
        if (Build.VERSION.SDK_INT >= 30) root.setOnApplyWindowInsetsListener { view, insets ->
            val i = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
            view.setPadding(i.left, i.top, i.right, i.bottom)
            insets
        }
        setContentView(root)
        @Suppress("DEPRECATION")
        trimmer = lastNonConfigurationInstance as Trimmer? ?: Trimmer(applicationContext)
        trimmer.onChange = ::render
        render()
    }

    @Deprecated("零函式庫版本用它在旋轉螢幕時保留狀態")
    override fun onRetainNonConfigurationInstance(): Any = trimmer

    override fun onStop() {
        super.onStop()
        if (!isChangingConfigurations) trimmer.stop()
    }

    override fun onDestroy() {
        super.onDestroy()
        dialog?.dismiss()
        trimmer.onChange = null
        if (!isChangingConfigurations) trimmer.close()
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        when (trimmer.state.screen) {
            @Suppress("DEPRECATION")
            Screen.HOME -> super.onBackPressed()
            Screen.CHOOSE -> leaveChoose()
            Screen.LOADING -> trimmer.goHome()
            Screen.EDIT -> leaveEdit(trimmer::goHome)
            Screen.SAVING, Screen.DONE -> trimmer.backToEdit()
        }
    }

    /** 沒有選單。不說的話，Android 10 按選單鍵會打開一個看不見的空選單，之後按鍵都沒反應。 */
    override fun onCreateOptionsMenu(menu: Menu) = false

    /** 換頁時才重建畫面，其餘只更新內容。 */
    private fun render() {
        val state = trimmer.state
        if (shown != state.screen) {
            shown = state.screen
            root.removeAllViews()
            root.addView(
                when (state.screen) {
                    Screen.HOME -> home()
                    Screen.CHOOSE -> choose()
                    Screen.LOADING -> progress("正在打開音樂…", state.songName, trimmer::goHome)
                    Screen.EDIT -> edit()
                    Screen.SAVING -> progress("正在存檔…", "請稍等一下，不要關掉。", trimmer::backToEdit)
                    Screen.DONE -> done()
                }
            )
        }
        refresh()
        val error = state.error
        if (error != null && dialog?.isShowing != true) {
            showDialog("出了一點問題", ui.label(error), okButton())
            dialog?.setOnDismissListener { if (!isChangingConfigurations) trimmer.dismissError() }
        }
    }

    // ---- 選檔案 ----

    private val musicPermission =
        if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_AUDIO
        else Manifest.permission.READ_EXTERNAL_STORAGE

    private fun pick() {
        trimmer.stop()
        if (checkSelfPermission(musicPermission) == PackageManager.PERMISSION_GRANTED) trimmer.choose()
        else requestPermissions(arrayOf(musicPermission), 1)
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<String>, results: IntArray) {
        if (results.isEmpty()) return // 使用者還沒回答就被打斷
        if (results[0] == PackageManager.PERMISSION_GRANTED) trimmer.choose() else explainPermission()
    }

    /** 沒有權限就列不出歌。說明原因並帶去允許，不直接丟到系統的檔案畫面。 */
    private fun explainPermission() {
        val canAskAgain = shouldShowRequestPermissionRationale(musicPermission)
        val how =
            if (canAskAgain) "請按「再問一次」，然後按「允許」。"
            else "請按「打開設定」，點「權限」，把「${if (Build.VERSION.SDK_INT >= 33) "音樂和音訊" else "儲存空間」或「檔案和媒體"}」改成允許，再回到這裡。"
        showDialog(
            "需要您的允許", ui.label("要您允許，才能列出手機裡的歌。只會讀取音樂，不會傳出去。\n\n$how"),
            ui.button(if (canAskAgain) "再問一次" else "打開設定", primary = true) {
                dialog?.dismiss()
                if (canAskAgain) pick()
                else startActivity(
                    Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null))
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) // 否則再點 App 圖示會停在設定頁
                )
            },
            ui.button("先不要") { dialog?.dismiss() },
        )
    }

    /** 備用方式：清單裡找不到時，用系統的檔案挑選器，一樣只能選可以剪的格式。 */
    private fun pickFile() {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT)
            .addCategory(Intent.CATEGORY_OPENABLE)
            .setType("*/*")
            .putExtra(Intent.EXTRA_MIME_TYPES, Trimmer.FORMATS)
            // 直接開在「下載」，否則會先看到常常是空的「最近」
            .putExtra(
                DocumentsContract.EXTRA_INITIAL_URI,
                DocumentsContract.buildDocumentUri("com.android.externalstorage.documents", "primary:Download"),
            )
        try {
            @Suppress("DEPRECATION")
            startActivityForResult(intent, 1)
        } catch (_: ActivityNotFoundException) {
            showDialog("找不到檔案程式", ui.label("這支手機沒有可以選檔案的程式，請先安裝「檔案」App。"), okButton())
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        // 只收別的 App 正式分享的檔案，不收直接指向路徑的
        if (resultCode == RESULT_OK) data?.data?.takeIf { it.scheme == "content" }?.let { trimmer.open(it) }
    }

    // ---- 首頁 ----

    private fun home(): View {
        refresh = {}
        val steps = ui.column(
            10,
            ui.label("1. 選一首音樂", 22f, true),
            ui.label("2. 選要留下的段落，邊調邊聽", 22f, true),
            ui.label("3. 存起來", 22f, true),
        ).also { it.background = ui.box(ui.panel) }
        return page(
            ui.label("音樂裁剪", 34f, true),
            ui.label("把喜歡的一段音樂剪下來。只要三步："),
            ui.pad(steps, 20, 18),
            ui.label("原本的歌不會被改到，請放心試。"),
            ui.button("選擇音樂", "♪", primary = true, ::pick).apply { minHeight = ui.dp(88); textSize = 26f },
            ui.button("怎麼用？", onClick = ::help),
        )
    }

    // ---- 歌曲清單 ----

    private fun choose(): View {
        val message = ui.label("")
        val search = EditText(this).apply {
            hint = "輸入歌名裡的字"
            textSize = 22f
            isSingleLine = true
            imeOptions = EditorInfo.IME_ACTION_DONE // 按下去會收起鍵盤
        }
        val title = ui.label("選一首音樂", 26f, true)
        val back = ui.button("") { leaveChoose() }
        val tabs = SongView.values().map { view -> view to ui.button("") { trimmer.showSongs(view) } }
        val area = FrameLayout(this)
        var listed: List<Any?>? = null
        refresh = {
            val songs = trimmer.state.songs
            val view = trimmer.songView
            val folder = songs?.folders()?.find { it.key == trimmer.folder }
            val words = if (view == SongView.TITLE) search.text.toString() else ""
            val found = !songs.isNullOrEmpty()
            ui.caption(back, if (folder == null) "回首頁" else "看其他資料夾", "←")
            for ((v, button) in tabs) {
                button.visibility = if (found) View.VISIBLE else View.GONE
                button.isSelected = v == view
                ui.caption(button, v.label, if (v == view) "✓" else "")
                ui.paint(button, v == view)
            }
            if (view != SongView.TITLE) hideKeyboard(search)
            title.visibility = if (words.isEmpty()) View.VISIBLE else View.GONE // 打字時把位置讓給清單
            search.visibility = if (found && view == SongView.TITLE) View.VISIBLE else View.GONE

            val now = listOf(songs, view, folder?.key, words)
            if (now != listed) {
                listed = now
                area.removeAllViews()
                val rows = when {
                    songs == null -> null
                    folder != null -> folder.songs.map { songRow(it, it.detail) }
                    view == SongView.FOLDER ->
                        songs.folders().map { Row(it.name, it.detail) { trimmer.showSongs(view, it.key) } }
                    view == SongView.TITLE -> songs.matching(words).map { songRow(it, it.detail) }
                    else -> System.currentTimeMillis().let { t -> songs.byRecent().map { songRow(it, it.recentDetail(t)) } }
                }
                message.text = when {
                    rows == null -> "正在找手機裡的音樂…"
                    !found -> "沒有找到可以剪的音樂。"
                    folder != null -> "「${folder.name}」裡的歌，點一下要剪的。"
                    view == SongView.FOLDER -> "歌放在哪個資料夾？點一下打開。"
                    rows.isEmpty() -> "沒有找到。換別的字試試，一兩個字就好。"
                    view == SongView.TITLE -> "共 ${rows.size} 首，依歌名排列。"
                    else -> "最近加入或打開過的，排在最前面。"
                }
                message.visibility = if (words.isEmpty() || rows.isNullOrEmpty()) View.VISIBLE else View.GONE
                if (rows != null) area.addView(rowList(rows, !found))
            }
        }
        search.addTextChangedListener(object : TextWatcher {
            override fun afterTextChanged(text: Editable) = refresh()
            override fun beforeTextChanged(text: CharSequence, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(text: CharSequence, start: Int, before: Int, count: Int) {}
        })
        val top = ui.column(
            10, back, title, ui.row(*tabs.map { it.second }.toTypedArray()), search, message,
        )
        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            isFocusableInTouchMode = true // 不要一進來就跳出鍵盤
            addView(ui.pad(top, 20, 8), MATCH_PARENT, WRAP_CONTENT)
            addView(area, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
        }
    }

    private fun hideKeyboard(field: View) {
        if (field.hasFocus()) getSystemService(InputMethodManager::class.java).hideSoftInputFromWindow(field.windowToken, 0)
    }

    /** 在資料夾裡先退回資料夾清單，否則回首頁。 */
    private fun leaveChoose() {
        if (trimmer.folder != null) trimmer.showSongs(SongView.FOLDER) else trimmer.goHome()
    }

    private class Row(val title: String, val detail: String, val open: () -> Unit)

    private fun songRow(song: Song, detail: String) =
        Row(song.title, detail) { trimmer.open(Uri.parse(song.uri), song.title) }

    private fun rowList(rows: List<Row>, noSongs: Boolean) = ListView(this).apply {
        addFooterView(ui.pad(notFound(noSongs), 20, 20), null, false)
        adapter = RowAdapter(rows)
        isFastScrollEnabled = rows.size > 30
        setOnItemClickListener { _, _, position, _ -> rows[position].open() }
    }

    /** 清單最下面：找不到歌時怎麼辦。 */
    private fun notFound(empty: Boolean): View {
        val folder = ui.button("打開手機的檔案畫面", onClick = ::pickFile)
        if (!empty) return ui.column(10, ui.label("沒看到您要的歌？"), folder)
        return ui.column(
            16,
            ui.label("要先把歌存在手機裡才能剪，例如從電腦傳過來，或下載 MP3 檔。"),
            ui.label("在 YouTube、Spotify 等 App 裡聽的歌不是檔案，所以不會出現在這裡。"),
            ui.button("再找一次", primary = true, onClick = trimmer::choose), folder,
        )
    }

    private inner class RowAdapter(private val rows: List<Row>) : BaseAdapter() {
        override fun getCount() = rows.size
        override fun getItem(position: Int) = rows[position]
        override fun getItemId(position: Int) = position.toLong()
        override fun getView(position: Int, recycled: View?, parent: ViewGroup): View {
            val row = recycled as LinearLayout?
                ?: ui.pad(ui.column(2, ui.label("", 22f, true), ui.label("")), 24, 14) as LinearLayout
            (row.getChildAt(0) as TextView).text = rows[position].title
            (row.getChildAt(1) as TextView).text = rows[position].detail
            return row
        }
    }

    // ---- 進度 ----
    private fun progress(title: String, detail: String, cancel: () -> Unit): View {
        val percent = ui.label("", 22f, true)
        val bar = ui.progressBar()
        refresh = {
            bar.progress = trimmer.state.progress
            percent.text = "完成 ${trimmer.state.progress}%"
        }
        return page(
            ui.label(title, 26f, true), ui.label(detail),
            bar.apply { minimumHeight = ui.dp(28) }, percent, ui.button("取消", onClick = cancel),
        )
    }

    // ---- 編輯 ----

    private fun edit(): View {
        val songName = ui.label(trimmer.state.songName).apply {
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        val wave = WaveformView(this, ui, trimmer).apply { minimumHeight = ui.dp(216) }
        val status = ui.label("").apply { minLines = 2; isFallbackLineSpacing = false }
        val start = TimeCard("開始", ui.start, "從現在聽到的地方開始", trimmer::nudgeStart, trimmer::startHere)
        val end = TimeCard("結束", ui.end, "到現在聽到的地方結束", trimmer::nudgeEnd, trimmer::endHere)
        val steps = longArrayOf(10_000, 1_000, 100).map { ms -> ms to ui.button("") { trimmer.setStep(ms) } }
        val fadeIn = ui.button("", onClick = trimmer::toggleFadeIn)
        val fadeOut = ui.button("", onClick = trimmer::toggleFadeOut)
        val fadeLengths = longArrayOf(2_000, 3_000, 5_000).map { ms -> ms to ui.button("") { trimmer.setFadeLength(ms) } }
        val otherLength = ui.button("", onClick = ::askFadeLength)
        val fadeQuestion = ui.label("")
        val fadeOptions = ui.column(
            14, fadeQuestion, ui.row(*fadeLengths.map { it.second }.toTypedArray()), otherLength,
        ).apply { visibility = View.GONE }
        val whole = ui.button("從頭聽整首歌", "▶") { trimmer.playSongFrom(0) }
        val undo = ui.button("回到上一步", "↶", onClick = trimmer::undo)
        val length = ui.label("", 22f, true)
        val listen = ui.button("試聽", "▶") { if (trimmer.state.playing) trimmer.stop() else trimmer.playClip() }
        val save = ui.button("存起來", "✓", primary = true, ::askName)

        refresh = {
            val state = trimmer.state
            val s = state.selection
            wave.invalidate()
            status.text = when {
                state.muted -> "手機音量是 0，請按手機側邊的音量鍵調大聲。"
                state.playing -> "正在播放 ${formatTime(state.positionMs)}"
                else -> "拖拉「開始」和「結束」，會馬上播給您聽。"
            }
            val canShorten = s.lengthMs > Selection.MIN_MS
            start.update(s.startMs, state.stepMs, s.startMs > 0, canShorten, state.playing)
            end.update(s.endMs, state.stepMs, canShorten, s.endMs < s.totalMs, state.playing)
            for ((ms, button) in steps) choice(button, stepName(ms), ms == state.stepMs)
            choice(fadeIn, "開頭漸漸大聲", state.fade.atStart)
            choice(fadeOut, "結尾漸漸小聲", state.fade.atEnd)
            val appears = state.fade.isOn && fadeOptions.visibility == View.GONE
            fadeOptions.visibility = if (state.fade.isOn) View.VISIBLE else View.GONE
            // 選項在最下面，剛出現時要捲到看得見；旋轉螢幕重建畫面時不捲
            if (appears && wave.isLaidOut) fadeOptions.post {
                fadeOptions.requestRectangleOnScreen(Rect(0, 0, fadeOptions.width, fadeOptions.height))
            }
            for ((ms, button) in fadeLengths) choice(button, stepName(ms), ms == state.fade.ms)
            val other = fadeLengths.none { it.first == state.fade.ms }
            choice(otherLength, if (other) "自己選：${stepName(state.fade.ms)}" else "自己選秒數", other)
            fadeQuestion.text =
                if (Fade.lengthFor(s.lengthMs, state.fade.ms) == state.fade.ms) "變化多久？"
                else "變化多久？這段比較短，會不到 ${stepName(state.fade.ms)}。"
            ui.enable(undo, trimmer.canUndo)
            length.text = "會留下 ${spokenLength(s.lengthMs)}"
            ui.caption(listen, if (state.playing) "停止" else "試聽", if (state.playing) "■" else "▶")
        }

        val top = ui.row(ui.button("換一首", "←") { leaveEdit(::pick) }, ui.button("怎麼用？", onClick = ::help))
        val content = ui.column(
            14,
            ui.label("選要留下的段落", 26f, true), songName, wave, status, whole,
            start.view, end.view,
            ui.label("每按一次移動多少？"), ui.row(*steps.map { it.second }.toTypedArray()),
            undo,
            ui.label("要讓聲音慢慢變化嗎？"), ui.row(fadeIn, fadeOut), fadeOptions,
        )
        val bottom = ui.column(8, length, ui.row(listen, save)).apply { setBackgroundColor(ui.panel) }

        // 最重要的兩個動作固定在下面，永遠看得到
        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(ui.pad(top, 20, 8), MATCH_PARENT, WRAP_CONTENT)
            addView(
                ScrollView(context).apply { addView(ui.pad(content, 20, 8)) },
                LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f),
            )
            addView(ui.pad(bottom, 20, 12), MATCH_PARENT, WRAP_CONTENT)
        }
    }

    /** 可以選起來的按鈕；沒有改變時不重畫。 */
    private fun choice(button: Button, name: String, selected: Boolean) {
        ui.caption(button, name, if (selected) "✓" else "")
        if (button.isSelected == selected) return
        button.isSelected = selected
        ui.paint(button, selected)
    }

    /** 用按的調秒數，不必打字。 */
    private fun askFadeLength() {
        trimmer.stop()
        var ms = trimmer.state.fade.ms
        val value = ui.label("", 34f, true).apply {
            gravity = Gravity.CENTER
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        lateinit var less: Button
        lateinit var more: Button
        fun change(by: Long) {
            ms += by
            value.text = stepName(ms)
            ui.enable(less, ms > Fade.MIN_MS)
            ui.enable(more, ms < Fade.MAX_MS)
        }
        less = ui.button("少 1 秒") { change(-1_000) }
        more = ui.button("多 1 秒") { change(1_000) }
        change(0)
        showDialog(
            "要變化幾秒？", ui.column(16, value, ui.row(less, more)),
            ui.button("就用這個", "✓", primary = true) { dialog?.dismiss(); trimmer.setFadeLength(ms) },
            ui.button("先不要") { dialog?.dismiss() },
        )
    }

    private fun stepName(ms: Long) = if (ms < 1000) "0.${ms / 100} 秒" else "${ms / 1000} 秒"

    private inner class TimeCard(
        private val name: String, color: Int, hereText: String, nudge: (Int) -> Unit, here: () -> Unit,
    ) {
        private val time = ui.label("", 26f, true).apply { gravity = Gravity.END }
        private val earlier = ui.button("") { nudge(-1) }
        private val later = ui.button("") { nudge(1) }
        private val hereButton = ui.button(hereText, onClick = here)
        val view: View = ui.pad(
            ui.column(12, ui.row(ui.label(name, 26f, true, color), time), ui.row(earlier, later), hereButton), 16, 14,
        ).apply { background = ui.box(getColor(R.color.bg), color) }

        fun update(ms: Long, stepMs: Long, canGoBack: Boolean, canGoForward: Boolean, hearing: Boolean) {
            time.text = formatTime(ms)
            val step = stepName(stepMs)
            earlier.text = "早 $step"
            earlier.contentDescription = "${name}提早 $step"
            later.text = "晚 $step"
            later.contentDescription = "${name}延後 $step"
            ui.enable(earlier, canGoBack)
            ui.enable(later, canGoForward)
            ui.enable(hereButton, hearing)
        }
    }

    private fun leaveEdit(leave: () -> Unit) {
        if (!trimmer.state.unsaved) return leave()
        trimmer.stop()
        showDialog(
            "還沒存檔，要離開嗎？", ui.label("離開後，您選好的段落會不見。原本的歌不受影響。"),
            ui.button("繼續裁剪", primary = true) { dialog?.dismiss() },
            ui.button("不存了，離開") { dialog?.dismiss(); leave() },
        )
    }

    private fun askName() = askName("${trimmer.state.songName}（剪輯）")

    private fun askName(suggested: String) {
        trimmer.stop()
        val format = trimmer.state.format
        val name = EditText(this).apply {
            setText(suggested)
            textSize = 22f
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
            contentDescription = "音樂名稱"
        }
        val body = ui.column(
            12, ui.label("長度 ${spokenLength(trimmer.state.selection.lengthMs)}。名字不改也可以，直接按「存檔」。"), name,
            ui.button("格式：${format.label}（可以換）") { askFormat(name.text.toString()) },
        )
        if (format == SaveFormat.IPHONE_RINGTONE && trimmer.state.selection.lengthMs > 30_000) {
            body.addView(ui.label("iPhone 鈴聲要在 30 秒以內，這段太長了，可能不能用。", bold = true))
        }
        showDialog(
            "取個名字", body,
            ui.button("存檔", "✓", primary = true) { dialog?.dismiss(); trimmer.save(name.text.toString()) },
            ui.button("先不要") { dialog?.dismiss() },
        )
    }

    /** 選好格式後回到取名字的畫面，打好的名字還在。 */
    private fun askFormat(name: String) {
        val choices = SaveFormat.values().map { format ->
            val selected = format == trimmer.state.format
            ui.button("${format.label}\n${format.purpose}", if (selected) "✓" else "", selected) {
                trimmer.setFormat(format)
                askName(name)
            }.apply { isSelected = selected }
        }
        showDialog(
            "要存成哪一種？", ui.label("不確定的話，選 M4A 就好。"), *choices.toTypedArray(),
            ui.button("回上一頁") { askName(name) },
        )
    }

    // ---- 完成 ----

    private fun done(): View {
        val clip = trimmer.state.saved!!
        val info = ui.column(
            8, ui.label(clip.displayName, 22f, true),
            ui.label("放在手機的「${clip.format.folder}」資料夾，裡面的「${ClipExporter.FOLDER}」。"),
            ui.label(
                when (clip.format) {
                    SaveFormat.RINGTONE -> "到手機的「設定」，找「聲音」裡的「鈴聲」，就能選這一首。"
                    SaveFormat.IPHONE_RINGTONE -> "請傳到電腦，再用電腦放進 iPhone。"
                    else -> ""
                }
            ).apply { if (text.isEmpty()) visibility = View.GONE },
        ).also { it.background = ui.box(ui.panel) }
        val listen = ui.button("再聽一次", "▶") { if (trimmer.state.playing) trimmer.stop() else trimmer.playClip() }
        val muted = ui.label("手機音量是 0，請按手機側邊的音量鍵調大聲。", bold = true)
        refresh = {
            val playing = trimmer.state.playing
            ui.caption(listen, if (playing) "停止" else "再聽一次", if (playing) "■" else "▶")
            muted.visibility = if (trimmer.state.muted) View.VISIBLE else View.GONE
        }
        return page(
            ui.label("✓ 存好了！", 34f, true), ui.pad(info, 20, 18), listen, muted,
            ui.button("分享給親友", primary = true) {
                trimmer.stop()
                val share = Intent(Intent.ACTION_SEND).setType(clip.format.mime)
                    .putExtra(Intent.EXTRA_STREAM, clip.uri)
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                startActivity(Intent.createChooser(share, "分享給誰？"))
            },
            ui.button("這首歌再剪一段", onClick = trimmer::backToEdit),
            ui.button("剪另一首歌", "♪", onClick = ::pick),
            ui.button("回到首頁", onClick = trimmer::goHome),
        )
    }

    // ---- 共用 ----

    private fun page(vararg children: View): View =
        ScrollView(this).apply { addView(ui.pad(ui.column(18, *children), 24, 24)) }

    private fun okButton() = ui.button("知道了", primary = true) { dialog?.dismiss() }

    private fun showDialog(title: String, body: View, vararg buttons: Button) {
        dialog?.dismiss()
        dialog = AlertDialog.Builder(this)
            .setView(page(ui.label(title, 26f, true), body, *buttons))
            .show()
    }

    private fun help() {
        fun item(title: String, body: String) = ui.column(2, ui.label(title, 22f, true), ui.label(body))
        showDialog(
            "怎麼用",
            ui.column(
                16,
                item("找不到歌", "按「資料夾」看歌放在哪裡，或按「歌名」輸入一兩個字。"),
                item("最簡單的方法", "按「從頭聽整首歌」。聽到想要的開頭，按「從現在聽到的地方開始」；聽到想要的結尾，按「到現在聽到的地方結束」。"),
                item("想跳到後面聽", "點一下波形，就從那裡播放。"),
                item("用拖的", "用手指左右拖「開始」或「結束」，放開就會播給您聽。"),
                item("微調", "按「早 1 秒」「晚 1 秒」慢慢調整。"),
                item("調錯了", "按「回到上一步」。"),
                item("聲音慢慢變化", "按「開頭漸漸大聲」或「結尾漸漸小聲」，再選要變化幾秒。再按一次就取消。"),
                item("換格式或做鈴聲", "按「存起來」，再按「格式」，就可以選 MP3、鈴聲等等。"),
                item("會不會弄壞原本的歌？", "不會。剪好的音樂會另外存成新檔案。"),
            ),
            okButton(), ui.button("授權說明", onClick = ::license),
        )
    }

    /** MP3 編碼器用了 Shine，它的授權要求每一份 App 都附上說明和全文。 */
    private fun license() = showDialog(
        "授權說明",
        ui.column(
            16,
            ui.label("做 MP3 檔的功能改寫自 Shine 4.0.1，作者是 Gabriel Bouvigne、Pete Everett、Patrick Roberts 等人。"),
            ui.label("這個部分依 GNU LGPL 2.0 或更新版本授權，可以自由使用、修改和分享，不提供任何保證。其他部分是 MIT 授權。"),
            ui.label("完整的原始碼：\ngithub.com/Li732375/MusicTrimmer\n\nShine：\ngithub.com/toots/shine"),
        ),
        ui.button("看授權全文（英文）", onClick = ::licenseText),
        ui.button("回上一頁", onClick = ::help),
    )

    private fun licenseText() {
        val text = assets.open(LICENSE_FILE).bufferedReader().use { it.readText() }
        // 原文每行固定寬度，在手機上會斷得很碎，所以把同一段接起來
        val paragraphs = text.replace("\r", "").split(Regex("\n\\s*\n")).joinToString("\n\n") { it.trim().replace(Regex("\\s+"), " ") }
        // 全文很長，返回按鈕放在最上面
        showDialog("授權全文", ui.column(16, ui.button("回上一頁", onClick = ::license), ui.label(paragraphs)))
    }

    companion object {
        const val LICENSE_FILE = "LGPL-2.0.txt"
    }
}
