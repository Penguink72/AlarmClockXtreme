# TCL-001｜從重複操作債到製作程序收束
日期：2026-12-01  
狀態：工程路徑收束，實機驗收未回報。  
關聯：[ADR-001](ADR-001-parameterized-preview-apk.md)、[DEC-001](DEC-001-release-simplification.md)。

本文件沿用原紀錄的問題表徵、候選處置枝、證據、狀態轉移、完成定義；不是新流程或新的治理層。業力帳本是分析視角，不是量測成本的會計資料。

## 問題表徵
P0 真實需求：可安裝的鬧鐘/音樂功能更新。P1 衍生負擔：每次發版重複改版本、分支白名單、檔名及標籤。P2 風險：衍生資訊各自成為可變權威，可能錯配。P3 交付語義：舊 artifact 在測試前上傳，須避免誤報。上述是讀碼可見的結構風險；沒有證明過往發生版本錯配事故，也無工時、Token 或金錢實測。

## 狀態枝
```text
S0 可建置、每版手動同步（V169/V170）
 └─ R0 記錄問題及候選，保留 V170 發版
    └─ S1 V170 發布 + 簡化方案已記錄 (a7a2631)
       ├─ A 維持舊流程 → 操作債持續（不選）
       ├─ B dispatch 版本輸入 → 可行但未選
       ├─ D 額外管理服務/審批 → 無當前需要（排除）
       └─ C 單一版本文件 + 固定預覽分支（ADR-001）
          └─ R1 合併 F1/F2 實際功能修正 (d22c8c9)
             ├─ 版本/編譯/測試/簽章失敗 → 不交付，修實際失敗
             ├─ Release 發布失敗 → 已驗證 artifact 備用（未演練）
             └─ R2 CI success + Release APK 存在
                └─ S2 工程收束 (d3399c0)
                   ├─ 實機無新問題 → 使用既有流程，不發空版
                   ├─ 實機功能問題 → App 修正，升版沿用 R1
                   └─ 製作架構新需求/實際缺陷 → 按證據重開 ADR
```
B/C 是原候選；A 是基線；D 是原排除條件的整理；非聲稱所有枝都實際執行。R2 成功只沿正向分支，不代表其他分支均驗證。

## 轉換契約
輸入 = 功能差分 + 目標 commit + 單一預覽版本號。  
自動推導 = Gradle 建置值、驗證值、tag、APK 名稱、Git log 摘要。  
不變項 = 既有 package/debug cert/完整 APK/必要測試；本次 Room 不變。  
輸出 = 已驗證 APK + metadata + Release 或備用 artifact。  
外部狀態 = 手機可安裝與實際操作是否正常，由實機驗收判定。

## 驗收與關閉
R0 記錄完成；R1 程式化完成；R2 正向路徑 CI success，V171 Release asset 存在，30,257,030 bytes，SHA-256 b356303d9dfcc3ade4c92a738c0976601e539f1e1276668fe3baee54d1a76561。已證明一套參數化 workflow 成功交付一次 V171；尚未證明 V172 等所有後續版本、同版拒絕/降版拒絕/備援發布或手機行為。未測項保留，不創造必經 R3。

## 重啟條件
觀測到版本/簽章/發布失敗、出現無法用現有參數表達的真實需求（多渠道、多簽章、正式發版等），才回到相應決策。一般功能變更只是消費此製作能力，並不重新開啟 ADR。實際資料遷移需要時重新檢視歷史 Room guard，而非放任或永遠禁止。無證據或新需求則停止分析與製作流程改造。

證據：原始 [R0–R2 紀錄](2026-12-01-apk-build-release-simplification.md)、[V171 整合紀錄](2026-12-01-v171-r1-integration.md)、[V170 952a668](https://github.com/Penguink72/AlarmClockXtreme/commit/952a668b2f6356165a9b5f71ccef6d72460b3c09)、[V171 d22c8c9](https://github.com/Penguink72/AlarmClockXtreme/commit/d22c8c9a35278ecb2666d5df0dbfa3add199207f)、[CI 46539638614](https://github.com/Penguink72/AlarmClockXtreme/actions/runs/46539638614)、[V171 Release](https://github.com/Penguink72/AlarmClockXtreme/releases/tag/s3-s4-debug-v171-d22c8c9)。
