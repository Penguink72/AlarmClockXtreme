# ADR-001｜以單一版本來源與固定分支製作完整預覽 APK
日期：2026-12-01  
狀態：已採用、已於 V171 首次成功發布；實機驗收尚未回報。  
關聯：[DEC-001](DEC-001-release-simplification.md)、[TCL-001](TCL-001-release-simplification-closure.md)。

## 背景與問題
V169→V170 需逐版同步 workflow 中的版本號、分支白名單、建置與驗證期待值、APK 名稱、Release tag/title/notes。完整原始碼建置和簽章本身不是問題；重複編輯衍生資料才是問題。舊流程也在單元測試前上傳 APK artifact，可能混淆診斷輸出與可交付包。此處是可由程式碼核對的重複操作與不一致風險，並無實測工時或事故頻率。

## 架構驅動因素
每次實際 App 更新應只需修改功能與一個版本來源。維持同 applicationId、持久化 debug 簽章、完整 APK、既有資料與必要測試；可追溯原始碼、版本、雜湊和發布結果。不為流程治理額外發版，不建立第二個 repo 或審批層。預覽不等同正式商店發布。

## 候選方案與取捨
| 方案 | 優勢 | 代價／不採用原因 |
|---|---|---|
| A 維持每版修改 workflow | 無需一次性重構 | 重複同步、錯配風險延續 |
| B workflow_dispatch version_code 單一輸入 | 發版時明確輸入版本 | 版本不直接存於目標提交；可行但未採用 |
| C repo 版本文件＋固定發版分支 | 版本與原始碼同提交、可直接 push 觸發、衍生名稱一致 | 需維持發版分支與升版紀律；採用 |
| D 新發版管理服務／多層批准 | 可支援大型組織多環境 | 本單一預覽交付無此需求；不採用 |
B/C 為原 R0 明載候選；A 是既有基線，D 是依原不變項整理出的排除方案，非當時曾實作的候選。

## 決策
採 C。唯一預覽 versionCode 來源 `release/preview-version.txt`；Gradle 以 `-PciVersionCode` 接收。固定 `preview/android-release` 分支，現行 workflow 僅在此 ref 執行發布 job；push 依路徑觸發，亦保留 dispatch。Git HEAD 提供目標提交；Git log 從可達的先前發版 tag 生成摘要，非人工保證逐功能描述。自動衍生 APK 名稱與 tag。CI 內兩次以既有命名格式掃描 tags/releases，拒絕不高於最高版本（含同版同提交）。不 clobber；同一 workflow 設 concurrency。既有 package/versionCode/cert、編譯、資源與針對性單元測試、Room 檢查保留；驗證後才上傳可交付 artifact，再發布 GitHub prerelease；若 Release 權限等導致失敗，已驗證 artifact 是備用入口。

## 後果及適用邊界
- 正面：減少多處手工編輯；同提交可追溯版本；編譯或測試失敗不進入交付步驟。V171 發布成功證明正向路徑可運行，不代表每個負向分支已演練。
- 代價：新版本必須提高版本文件；已有 tag 的同版重跑亦被拒絕；發版分支成為本預覽流程的入口。版本防回退僅掃描既有命名規格，不是全 repo 任意 APK 的版本登錄；無法保證外部工作流程不競爭。歷史分支仍保有舊 workflow，不宣稱全 repo 只有一個發布者。
- 既有 Room 差分 guard 仍依賴歷史基準分支，若將來有真正 schema 變更需重新評估該 guard；普通功能分支的測試由其他工作流決定，不宣稱本 workflow 提供它們。
- 不替代 Android 實機覆蓋安裝、背景響鈴、排程與 UI 驗收。未測實際同版／降版拒絕與 Release 失敗 fallback；無阻斷時不為此再開新版本。
- 不改動 Gradle 的正式／預設版本語義；versionName 仍為 1.15.35。若將來有正式商店發版、多簽章、多渠道或不可沿用的資料遷移需求，才重開 ADR。

證據：原始 [R0–R2 紀錄](2026-12-01-apk-build-release-simplification.md)、[V171 整合紀錄](2026-12-01-v171-r1-integration.md)、[V170 952a668](https://github.com/Penguink72/AlarmClockXtreme/commit/952a668b2f6356165a9b5f71ccef6d72460b3c09)、[V171 d22c8c9](https://github.com/Penguink72/AlarmClockXtreme/commit/d22c8c9a35278ecb2666d5df0dbfa3add199207f)、[CI 46539638614](https://github.com/Penguink72/AlarmClockXtreme/actions/runs/46539638614)、[V171 Release](https://github.com/Penguink72/AlarmClockXtreme/releases/tag/s3-s4-debug-v171-d22c8c9)。
