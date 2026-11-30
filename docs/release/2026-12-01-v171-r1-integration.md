# V171：R1 與定時音樂時間邊界修正
基底 a7a2631（已發布 V170 為 952a668）。版本來源 release/preview-version.txt；固定 preview/android-release 分支。發版與原簽章檢查共用。CI 不通過則不得發布；尚未取得實機驗收。
App 修正：開始選擇時即固定實際日期與 epoch，過期須重選。指定停止依原排程開始日期推算，延遲跨過截止點則不播放，不重新推到隔天。分鐘及自然完成曲數語義不變。新增兩項時間窗單元測試與三語提示。此批未修改 Room、鬧鐘排程或既有音樂庫授權。

## R2 遠端驗證結果（2026-12-01）
- V171 commit d22c8c9a35278ecb2666d5df0dbfa3add199207f；Actions run 46539638614 結論 success，版本解析、防回退、Kotlin 編譯、資源檢查、APK 建置、既有升級簽章、單元回歸測試（含新增時間窗測試）、Room 不變檢查與自動發布皆通過。
- Release tag s3-s4-debug-v171-d22c8c9，APK AlarmClockXtreme-S3S4-v171-debug.apk，30,257,030 bytes，SHA-256 b356303d9dfcc3ade4c92a738c0976601e539f1e1276668fe3baee54d1a76561；同時附 apk-metadata.txt。Actions artifact 15435588598。
- 下載：https://github.com/Penguink72/AlarmClockXtreme/releases/download/s3-s4-debug-v171-d22c8c9/AlarmClockXtreme-S3S4-v171-debug.apk
- 製作程序的首次實際發布驗證完成；未執行手機覆蓋安裝、鎖屏播放或 UI 實機測試，也未實際重跑同版/降版的拒絕案例。下一版有實際功能需求時沿用固定分支及 release/preview-version.txt；不為流程再發空版本。此處僅記錄，不觸發 CI。
