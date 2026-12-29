# 測速提醒（含「走哪條」交流道提示）

Android App，也能顯示在 Android Auto 的音樂小卡片。

**下載**：[Releases](https://github.com/n821129x-cmd/Speed/releases/latest) 裡的 `speedcam-*.apk`

![行車](docs/screenshots/03-overspeed.png)

## 功能

| 功能 | 說明 |
|---|---|
| 固定測速 | 全台，順向才提醒，對向不提醒 |
| 區間測速 | 即時計算平均速度，超過時告知「剩餘路段請維持多少以下」 |
| 避車彎 | 國道避車彎，提醒可能有臨時測速 |
| 高架／平面 | 自動（比對國道線形＋走向＋車速）或手動切換；分不出來時兩層都提醒 |
| 通過提示 | 通過固定測速點時出聲並顯示「已通過」 |
| 走哪條 | 讀取 Google 地圖導航通知，放大顯示交流道與岔路；方向不明時不猜。車機卡片在 2 公里內才出現 |
| 提醒方式 | 距離 300／500／800／1000 公尺或依車速；語音、嗶聲、靜音；大圖、小圖、文字 |
| 聲音 | 告警時音樂自動暫停，講完自動恢復 |
| 車機按鈕 | START 開始提醒；STOP 停止提醒，時速照樣顯示 |
| 顯示位置 | App、懸浮膠囊、子母畫面、Android Auto 小卡片 |

## 資料

| 資料 | 來源 |
|---|---|
| 固定、區間測速 | 警政署 https://data.gov.tw/dataset/7320 |
| 避車彎 | 高速公路局 https://data.gov.tw/dataset/95068 （手動下載後放到 `data/raw/freeway_bays.csv`，存成 UTF-8） |
| 省道里程 | 公路局 https://data.gov.tw/dataset/7040 |
| 國道線形、速限 | OpenStreetMap（ODbL） |

更新資料：每週一 03:17（台灣時間）自動抓警政署最新資料，App 每天自動檢查並下載。要立刻更新，到 Actions →「更新測速點資料」→ Run workflow。避車彎清單需手動更換檔案。

官方檔案抓不到或筆數驟減時，會停止更新並沿用上一版。

`tools/build_cameras.py` 會把「往南」這類名目方向換算成道路實際走向、用里程換算區間起訖點，並校正原始資料中標錯的國道座標。

## 程式

- `AlertEngine.kt`：告警判斷，不依賴 Android，可單獨測試
- `NavParser.kt`：導航通知解析；提示不準時，把 App 內「通知紀錄」的原文加進 `NavParserTest.kt`
- `CarMediaService.kt`：Android Auto 小卡片
- 推送到 main 會自動測試、編譯並發布 APK；「模擬器實機測試」可手動執行

## 限制

- 實際速限與執法以現場標誌為準。
- 移動式測速無法預知；避車彎只代表「可能」。
- 隧道與高架橋下 GPS 會中斷。國1主線與汐五、五楊高架上下重疊，GPS 分不出來，請手動切換。
