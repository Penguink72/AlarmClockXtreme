# APK 整合包製作程序簡化紀錄（TCL）

日期：2026-12-01
狀態：R1 已實作；R2 遠端建置與發布成功，實機驗收待使用者回報。
來源：V170 U0–U4 討論、使用者要求「製作程序的簡化應該建立紀錄」。
基準：V170 952a668；既有工作流程 .github/workflows/s3-s4-bilingual-ui.yml；建置設定 app/build.gradle.kts。

## 1. 問題表徵

目前每版均從完整原始碼重新編譯 F-Droid Debug APK，這個做法保留。問題是版本號、分支白名單、APK 檔名、Release tag/title/notes、驗證期待值等散落在 CI，從 v169 到 v170 必須多處手工同步。Gradle 預設 versionCode 137，CI 以 -PciVersionCode=170 覆蓋，versionName 仍為 1.15.35。這些是製作流程的重複操作債，不是產品功能缺口。另有 artifact 早於單元測試上傳的現況：可作診斷輸出，但不可在測試未通過時宣稱正式交付完成。

## 2. 目標與不變項

後續一次指定「版本號 + 目標提交 + 更新摘要」，以同一工作流程產生完整 APK、可追溯的建置資訊與下載入口。版本號應有單一權威來源，其他檔名、tag、標題、版本驗證值由它衍生。
不改 applicationId com.sysadmindoc.alarmclock.debug、不更換持久化 debug 簽章、不改 Room schema 或使用者資料、不將 Debug 預覽宣稱正式簽署的生產版本；不拆 APK 做二進位補丁。不新增部署治理層、審批文件、常駐服務或第二個 repo。

## 3. 最小候選方案（尚未選定具體實作）

- 版本來源：選用 workflow_dispatch 的 version_code 輸入，或 repo 內單一版本文件；二者擇一，禁止雙重權威。建置與驗證必須使用同一解析值；versionName 另有顯示需求才改。
- 分支：以一個明確的預覽發版分支或指定已驗證提交作為發版目標；普通功能分支可跑測試，不自動發布 APK。避免每次新增分支白名單。保留 V170 現有分支及發布流程直到新版完成。
- 版本防回退：整數且嚴格大於已發布的最高預覽 versionCode（同一版本同一提交的重跑可例外，禁止不同內容覆蓋同版已發布資產）。建置時使用 :app:assembleFdroidDebug -PciVersionCode=<version>。
- 檔名、標籤、標題、摘要：統一衍生。例如沿用既有命名 AlarmClockXtreme-S3S4-v<N>-debug.apk、s3-s4-debug-v<N>-<sha7>，避免無意變更下載慣例；摘要從上一個可驗證發布提交至本次目標提交整理，不把未完成項列為已完成。
- 簽章：沿用 CI_DEBUG_KEYSTORE_* secrets 與已分發憑證 SHA-256 檢查，不輸出密鑰；驗證 package/versionCode/簽章/APK SHA-256，記錄 commit、versionName、大小與測試結果。
- 發布：必要編譯與回歸測試成功後才發布開發預覽 Release。未通過的 artifact 明確是診斷用，不作安裝交付；Release 權限受限時，提供已通過檢查的 Actions artifact 頁面而非虛構直鏈。

## 4. TCL 處置枝（不增加治理階段）

R0 目前：只記錄此方案；不更動 V170 正在執行的工作流程、版本號或 APK。
R1 下一個適合的發版：一次將版本設定、建置、驗證和發布命名參數化；保留原有必要回歸檢查與簽章驗證。
R2 使用下一次有實質功能修正的版本（例如 v171，若實際版本仍是下一號）驗證可直接升級、下載、版本追溯。若無功能更新，不為測試流程強制發新 APK。

完成定義：一個版本輸入即可產生一個完整且同簽章的可安裝 APK；不必逐版改 workflow、檔名、tag 或分支白名單；建置失敗不發布；使用者只需一個下載入口。實機是否正常仍由使用者操作結果判定，CI 不替代實機。

## 5. 保留的既有流程與限制

V170 的交付仍以 commit 952a668 的 CI run 46537696809 為準。本文件記錄不是新 APK，不觸發重新建置。每日重複排程、時區/重開機、播放可靠性及實機回饋屬產品工作，不併入本發版簡化任務。無須在完成 V170 前另行展開 R1。

## 6. R1 實作決定（2026-12-01）
- 唯一預覽版本來源：release/preview-version.txt。穩定發版分支 preview/android-release；每次更新完整原始碼並提高版本值，push 觸發。非此分支不發版。
- 發版前兩次查詢 tags/releases，包含 prerelease，拒絕重複或降版（同版重跑若已有 tag 亦拒絕，避免覆蓋）。同一工作流程串行。
- 由版本及提交自動衍生檔名、tag、Release title；摘要從先前祖先發版 tag 至 HEAD 產生。驗證後才上傳正式可用 artifact，保留既有簽章/測試，發布失敗保留已驗證 artifact。
- 本次以 V171 合併真正 App 修正：固定獨立音樂開始/停止日期，過期不默默改到隔天，延遲啟播不延長指定停止時間。未修改起床鬧鐘語義，分鐘從首曲實際開始計算，曲數仍按自然完成。
- 不是實機回報導出的新需求，而是讀碼確認的日期邊界問題；不新增每日重複及多組排程。

## R2 遠端驗證結果（2026-12-01）
- V171 commit d22c8c9a35278ecb2666d5df0dbfa3add199207f；Actions run 46539638614 結論 success，版本解析、防回退、Kotlin 編譯、資源檢查、APK 建置、既有升級簽章、單元回歸測試（含新增時間窗測試）、Room 不變檢查與自動發布皆通過。
- Release tag s3-s4-debug-v171-d22c8c9，APK AlarmClockXtreme-S3S4-v171-debug.apk，30,257,030 bytes，SHA-256 b356303d9dfcc3ade4c92a738c0976601e539f1e1276668fe3baee54d1a76561；同時附 apk-metadata.txt。Actions artifact 15435588598。
- 下載：https://github.com/Penguink72/AlarmClockXtreme/releases/download/s3-s4-debug-v171-d22c8c9/AlarmClockXtreme-S3S4-v171-debug.apk
- 製作程序的首次實際發布驗證完成；未執行手機覆蓋安裝、鎖屏播放或 UI 實機測試，也未實際重跑同版/降版的拒絕案例。下一版有實際功能需求時沿用固定分支及 release/preview-version.txt；不為流程再發空版本。此處僅記錄，不觸發 CI。

## 決策索引（2026-12-01）
- [ADR-001：單一版本來源與固定預覽分支](ADR-001-parameterized-preview-apk.md)
- [DEC-001：製作程序簡化決策帳本](DEC-001-release-simplification.md)
- [TCL-001：狀態枝與收束條件](TCL-001-release-simplification-closure.md)
以上為既有 R0–R2 決策的事後整理，不是新發版條件或新的批准層。
