# DEC-001｜製作程序簡化的處置決策帳本
日期：2026-12-01  
狀態：決策已落地；V171 遠端發布成功；手機驗收待回報。  
關聯：[ADR-001](ADR-001-parameterized-preview-apk.md)、[TCL-001](TCL-001-release-simplification-closure.md)。

DEC 在本目錄作具體決策紀錄（Decision Record），非另一層審批。使用者明示授權和實作者的具體取捨分開列出，不把實作者選擇冒充使用者逐條核准。

| ID | 問題／原因 | 決策及界線 | 決策依據／權威 | 證據與狀態 |
|---|---|---|---|---|
| DEC-001.1 | V170 正在建置，不能讓流程改造阻斷原交付 | 先只記錄 R0；不重建 V170 | 使用者要求建立紀錄；實作者決定 docs-only | a7a2631，已完成 |
| DEC-001.2 | CI 版本欄位反覆同步 | 版本文件為唯一預覽版本來源；固定 preview/android-release，推送目標提交即發版 | 使用者同意開始 R1 並合併 App 修正；具體選型由實作者決定 | d22c8c9，已實作 |
| DEC-001.3 | 版本錯配、覆寫舊包風險 | 兩次檢查既有命名 tags/releases；拒絕同版/降版；不 clobber；workflow concurrency | ADR-001 技術取捨 | d22c8c9；正向檢查通過，負向未演練 |
| DEC-001.4 | 測試前 artifact 容易被當交付 | 先完成必要測試與簽章檢查才上傳交付 artifact；Release 失敗可用已驗證 artifact | 原 R0 的交付契約；實作者落地 | run 46539638614，正常發布成功；fallback 未演練 |
| DEC-001.5 | 單做流程改造會製造無功能版本 | R1 隨 V171 真實 App 修正發版：設定日期過期須重選；指定停止以排程開始日期為基準，延遲越界則跳過；分鐘/自然完成曲數與鬧鐘語義不變 | 使用者明示合併功能修正；兩項具體 bug 為實作者讀碼發現，非實機回報 | d22c8c9；新增兩項時間窗測試並通過 CI |
| DEC-001.6 | 製作流程容易演變成無止境治理 | R2 以 V171 首次完整 CI 和發布為工程收束點；不開 R3，不為流程再發空版本。實機驗收分離；後續按真實需求改功能 | R0/R1/R2 討論的完成定義；實作者收束決策 | d3399c0，工程收束；實機未驗收 |
| DEC-001.7 | 決策理由若只存在對話，後續 Agent 可能重複規劃 | 建立 ADR/DEC/TCL 與原紀錄互鏈，僅文件提交；不修改 App/CI、不升版 | 使用者本次要求整理 ADR 與 DEC；實作者選擇文件位置與最小格式 | 本文件提交；已記錄 |

未決項不是新的批次：手機實際安裝及鎖屏/定時播放；重複版本/降版拒絕與發布失敗備援的實際演練。僅在使用需求或觀測到問題時處置。原本既有簽章與 Room 不變條件不等於將來永遠禁止資料遷移。

證據：原始 [R0–R2 紀錄](2026-12-01-apk-build-release-simplification.md)、[V171 整合紀錄](2026-12-01-v171-r1-integration.md)、[V170 952a668](https://github.com/Penguink72/AlarmClockXtreme/commit/952a668b2f6356165a9b5f71ccef6d72460b3c09)、[V171 d22c8c9](https://github.com/Penguink72/AlarmClockXtreme/commit/d22c8c9a35278ecb2666d5df0dbfa3add199207f)、[CI 46539638614](https://github.com/Penguink72/AlarmClockXtreme/actions/runs/46539638614)、[V171 Release](https://github.com/Penguink72/AlarmClockXtreme/releases/tag/s3-s4-debug-v171-d22c8c9)。
