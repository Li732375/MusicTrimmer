# 音樂裁剪

給長輩用的 Android 音樂裁剪 App：選一首手機裡的歌、邊調邊聽、存成新檔案。

給使用者看的說明在 [使用說明.md](使用說明.md)，這份是給開發的人看的。

**下載安裝檔：** 到 [Releases](https://github.com/Li732375/MusicTrimmer/releases/latest) 下載最新的 `.apk`，安裝步驟請看同一頁的安裝引導 PDF。

- 支援 Android 10（API 29）以上
- App 本身不使用任何外部函式庫，APK 約 85 KB；MP3 編碼器改寫自 [Shine](https://github.com/toots/shine)，原始碼直接放在專案裡
- 能打開手機支援解碼的格式（MP3、M4A、WAV、FLAC、OGG 等）
- 可以存成五種：M4A（預設，AAC 雙聲道約 192 kbps）、MP3（雙聲道 256 kbps）、WAV、手機鈴聲（MP3）、iPhone 鈴聲（M4R）
- 淡入、淡出可以分開選，秒數共用：2、3（預設）、5 秒，或自己選 1 到 20 秒；最長不超過段落的一半。試聽和存檔用同一段程式（`ClipReader`），聽到的就是存下來的
- 歌曲清單只列出 `Trimmer.FORMATS` 裡的格式；清單是空的或缺少資訊時，會請系統重新掃描 Music 與 Download
- 三種找歌方式：最近（加入或打開過的時間）、資料夾、歌名（可搜尋）；打開紀錄只存在手機裡
- 存在 `Music/音樂裁剪/`（鈴聲在 `Ringtones/音樂裁剪/`，M4R 在 `Download/音樂裁剪/`），不會更動原檔

## 測試

裝置測試在 Android 10 與 15 都要通過：

- `RoundTripTest`：各種格式（MP3 CBR／VBR、WAV、M4A、FLAC、Opus、AMR）解碼、裁剪、存檔後重新打開比對
- `FormatTest`：每一種存檔格式的位置、長度、淡入淡出；WAV 逐位元比對，MP3 在各取樣率解碼後計算雜訊比
- `StabilityTest`：反覆取消、連按、壞檔、快速播放停止
- `SecurityTest`：假造或損壞的音樂檔、惡意檔名；加上 `-e rounds 100` 會測更多

載入時會先解碼整首歌，所以很長的錄音需要等一下。VBR MP3 若沒有長度資訊，歌曲清單上的「約」長度可能不準，進入編輯後才是實際長度。

## 編譯

用 Android Studio 開啟此資料夾即可。專案沒有附 `gradlew`；命令列請用 JDK 17 與 Gradle 8.9：

    gradle testDebugUnitTest          # 單元測試
    gradle connectedDebugAndroidTest  # 需要接手機或模擬器
    gradle assembleRelease            # 產生 APK

產生的 `release` APK 沒有簽章，請用自己的金鑰以 `apksigner` 簽章後再安裝。

## 資安

- 沒有網路權限，只要求讀取音樂；除了主畫面，沒有其他對外開放的元件
- 不備份、不外傳任何資料；打開紀錄只存在手機裡
- 把音樂檔的內容和檔名都當成不可信任的輸入處理
- 從 1.4 起使用正式金鑰簽章（APK Signature Scheme v3），1.3 以前的版本可以直接更新

用 `apksigner verify --print-certs` 可以確認安裝檔是不是正版，憑證 SHA-256 應該是：

    e03bba1f0568aeedf733751addcba8c17fa2634f252be9ba994332832a214d71

## 版本

- `v1.6`：「怎麼用？」裡加上 Shine 的來源與授權說明，安裝檔附上 LGPL 全文
- `v1.5`：可以加淡入、淡出，秒數可選；存檔時可選 M4A、MP3、WAV、手機鈴聲、iPhone 鈴聲；修正快存好時才取消會留下檔案
- `v1.4`：改用正式金鑰簽章；加強對惡意檔案與檔名的防護
- `v1.3`：打開歌曲和存檔更快
- `v1.2`：可依最近、資料夾、歌名找歌；修正 Android 10 按選單鍵後按鍵沒反應
- `v1.1`：選歌留在 App 裡，只列出可以剪的格式；加入長輩版使用說明
- `v1.0`：第一個版本

## 協作

這個專案由 Eagle Li 與 Anthropic 的 AI 助理 Claude（透過 Claude Code）協作完成。

- Eagle Li：提出需求、決定方向、在實體手機上試用並回報問題
- Claude：撰寫程式、介面設計、測試與說明文件

## 授權

[MIT License](LICENSE)，但以下兩個檔案例外：

- `audio/Mp3Encoder.kt` 和 `audio/Mp3Tables.kt` 改寫自 Shine 4.0.1，依 [LGPL 2.0 或更新版本](LICENSES/LGPL-2.0.txt) 授權。`LICENSES` 裡的檔案會一起包進安裝檔，在「怎麼用？」的「授權說明」可以看到。
