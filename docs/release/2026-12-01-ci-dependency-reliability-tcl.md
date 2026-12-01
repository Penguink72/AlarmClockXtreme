# TCL｜CI 外部依賴可靠性與重複故障預防
日期：2026-12-01
狀態：候選規劃，尚未改動 workflow 或 App。沿用 [ADR-001](ADR-001-parameterized-preview-apk.md) / [DEC-001](DEC-001-release-simplification.md) 的最小發版契約，不開新治理層、不為流程發空版本。

## 1. 已觀測證據與邊界
- V172 commit 7af0ec955d8df446845538a51f4da98e2267c8a4；CI run 46632892822 attempt 1 / job 142591763612。編譯、APK、升級簽章通過；57 tests completed, 5 failed。
- 五項均屬 ManualPlaybackArbiterAndExclusionTest（Robolectric 4.14.1, @Config(sdk=[30])），例外鏈 MavenArtifactFetcher.java:129 -> ExecutionException -> IOException at HttpURLConnection.java:2059。無完整 URL/HTTP code；不可宣稱一定是 429 或指定 Maven 端點故障。
- 既有 retry 只匹配 status code 429、Too Many Requests、Read timed out、Connection timed out。此次日誌僅有摘要，故輸出 non-network reason 並未重試；這不是產品斷言失敗的證據。新增 PlaybackSelectionPolicyTest 不在失敗清單；不等於整個 V172 實機驗收。
- setup-java 已啟用 cache: gradle；Robolectric 執行期 fixture 解析不等同 Gradle 的普通依賴解析。是否命中或缺失特定 cache 尚未證實。CI 目前未保存失敗的完整測試 XML/報告為 artifact，且 device-only coverage 文案誤稱此類下載不阻斷發版，與實際 gating 不符。
- attempt 2 已受理，記錄當下仍在執行單元測試；不將重試等同完成，不干預該次 run，不發布未驗證 APK。

## 2. 失敗因素與處置
| 表徵 | 狀態 | 最小預防 |
|---|---|---|
| 依賴延後至測試執行期取得 | 已存在 | 提前解析精確 fixture |
| 限流/暫時網路故障 | 可能，具體 HTTP 未知 | 針對可重試的取得失敗有限次重試，記錄原因 |
| 快取未命中、淘汰、損壞 | 候選風險，不是已證實根因 | 使用既有 Gradle cache，檢查檔案完整性；冷快取可重建 |
| Robolectric / SDK / target resource fixture 漂移 | 候選風險 | 由固定 Robolectric 版本、實際 runner SDK/資源需求導出精確座標，更新時同步 |
| 模糊失敗摘要/錯誤分類 | 已觀測 | 保存 XML、stacktrace、各次嘗試，明確區分 infrastructure/product/unknown |
| 在單元測試前組裝已簽 APK | 已存在 | 必要測試通過後才 assemble/sign/publish；必要 compile 不省略 |

## 3. D1–D3 方案（同一工作流程，非新的批准階段）
D1 依賴準備：核對 Robolectric 4.14.1 的 SDK provider 及本次 CI 所有 Robolectric 測試實際所需座標（不假定 API30 是唯一 JAR；注意 resource/target SDK 可能需要另一 JAR）。以 Gradle 專用 configuration 固定必要 android-all/預插樁 android-all-instrumented 座標，解析後拷入本機 fixture 目錄。只在 CI 設定 test JVM property robolectric.dependency.dir，令測試使用已準備檔案；不要單獨將 Gradle --offline 當作 Robolectric 離線保障。保留既有 Gradle cache；必要時才增加精確座標/版本鍵的 fixture cache。校驗來源與完整性（優先 Gradle dependency verification 或經核對的 SHA-256），冷 cache 仍可正常取得。暫時性取得故障限定最多 3 次總嘗試、退避；永久 404、座標或校驗錯誤停止並明示。不得用未驗證鏡像或將巨型 JAR 入 git。
D2 測試證據與分流：同一 CI 中分純 JVM 與 Robolectric 測試群；各群全綠才可交付，不降低既有測試。保存每群每次執行 XML/HTML/log 至 diagnostics artifact (if: always，短保留期，不含 APK/secret)。完整 exception cause 分辨依賴 bootstrap I/O、產品斷言、設定錯誤與未知；混合失敗不得因 I/O 文字掩蓋產品斷言。重試聚焦依賴準備或有明確證據的環境失敗；不因任意 AssertionError 自動重試，不循環直到綠。修正過時 CI 文案。先測後組裝/簽章，沿用既有版本、包名、簽章與 Release 契約。
D3 驗證：用現有測試驗證準備好的本機 fixture；暖快取成功、冷快取取得成功、模擬缺件/下載失敗分類、產品斷言仍阻斷、診斷留存；不必每次發版強制演練所有負向案例。可在 CI-only 測試路徑執行，不產生空 APK 版本。若 V172 重試成功，將 D1/D2 合併下一次實際功能修正；若重試仍為依賴取得失敗，先修 D1/D2 並沿用未發布的 V172（前提是未有相同版本 tag/Release）。若出現產品斷言失敗，轉產品修正枝。測試不可跳過。

## 4. 完成定義
依賴在測試前可識別並準備，Robolectric 測試執行不再臨時向 Maven 取 SDK fixture；冷快取可重建，依賴故障有界且能辨識、完整測試證據可下載，真實產品測試失敗仍阻斷，完整 APK 發版契約不變。保留外部網路故障的可能性，不宣稱永久免疫。初次證明後停止此處置枝，只在實際失敗或工具版本更新時重新評估；不新增 D4 或持續治理任務。

## 5. 資料
- [CI attempt 1](https://github.com/Penguink72/AlarmClockXtreme/actions/runs/46632892822/job/142591763612)
- [CI run](https://github.com/Penguink72/AlarmClockXtreme/actions/runs/46632892822)
- [Robolectric 官方：CI android-all 下載](https://robolectric.org/blog/2023/11/11/improving-android-all-downloading/)
- [Robolectric 官方設定](https://robolectric.org/configuring/)
- [GitHub Actions cache](https://docs.github.com/en/actions/reference/workflows-and-actions/dependency-caching)
