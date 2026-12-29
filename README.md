# 音樂裁剪

給長輩用的 Android 音樂裁剪 App：選一首手機裡的歌、邊調邊聽、存成新檔案。

給使用者看的說明在 [使用說明.md](使用說明.md)，這份是給開發的人看的。

**下載安裝檔：** 到 [Releases](https://github.com/Li732375/MusicTrimmer/releases/latest) 下載 `MusicTrimmer-1.1.apk`，安裝步驟請看同一頁的安裝引導 PDF。

- 支援 Android 10（API 29）以上
- App 本身不使用任何外部函式庫，APK 約 48 KB
- 能打開手機支援解碼的格式（MP3、M4A、WAV、FLAC、OGG 等），存成 M4A（AAC，雙聲道約 192 kbps）
- 歌曲清單只列出 `Trimmer.FORMATS` 裡的格式；清單是空的或缺少資訊時，會請系統重新掃描 Music 與 Download
- 存在 `Music/音樂裁剪/`，不會更動原檔

## 尼爾森十大可用性準則的對應

| 準則 | 作法 |
|---|---|
| 1. 系統狀態可見 | 打開與存檔顯示百分比；播放時有移動的線與時間；永遠顯示「會留下幾秒」 |
| 2. 貼近真實世界 | 用「早 1 秒／晚 1 秒」「從現在聽到的地方開始」，不用專業術語 |
| 3. 控制與自由 | 可回到上一步、隨時停止、打開與存檔都能取消 |
| 4. 一致性 | 實心按鈕是主要動作；藍色是開始、棕色是結束，全程相同 |
| 5. 預防錯誤 | 開始不會超過結束、不能按的按鈕變淡、離開前確認、音量為 0 時提醒 |
| 6. 辨識優於回想 | 直接列出手機裡可以剪的歌；每個按鈕都有文字；檔名預先填好 |
| 7. 彈性與效率 | 拖拉、按鈕、邊聽邊標記三種方式；每次可移動 10、1 或 0.1 秒 |
| 8. 簡約設計 | 一頁一件事；試聽和存檔固定在下方 |
| 9. 協助改正錯誤 | 錯誤訊息用白話說明原因與下一步 |
| 10. 說明 | 首頁與編輯頁都有「怎麼用？」 |

長輩友善：字至少 20sp 並跟隨系統字體放大，按鈕至少 64dp 高，高對比配色，不只靠顏色區分，支援深色模式與螢幕報讀文字。

## 測試

裝置測試在 Android 10 與 15 都要通過：

- `RoundTripTest`：各種格式（MP3 CBR／VBR、WAV、M4A、FLAC、Opus、AMR）解碼、裁剪、存檔後重新打開比對
- `StabilityTest`：反覆取消、連按、壞檔、快速播放停止

載入時會先解碼整首歌，所以很長的錄音需要等一下。VBR MP3 若沒有長度資訊，歌曲清單上的「約」長度可能不準，進入編輯後才是實際長度。

## 編譯

用 Android Studio 開啟此資料夾即可。專案沒有附 `gradlew`；命令列請用 JDK 17 與 Gradle 8.9：

    gradle testDebugUnitTest          # 單元測試
    gradle connectedDebugAndroidTest  # 需要接手機或模擬器
    gradle assembleRelease            # 產生 APK

`release` 目前使用 debug 金鑰簽章，可直接安裝；上架 Google Play 前請在 `app/build.gradle.kts` 換成自己的金鑰。

## 版本

- `v1.1`：選歌留在 App 裡，只列出可以剪的格式；加入長輩版使用說明
- `v1.0`：第一個版本

## 協作

這個專案由 Eagle Li 與 Anthropic 的 AI 助理 Claude（透過 Claude Code）協作完成。

- Eagle Li：提出需求、決定方向、在實體手機上試用並回報問題
- Claude：撰寫程式、介面設計、測試與說明文件

## 授權

[MIT License](LICENSE)
