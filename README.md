# AudioRouteProbe

實驗用的 iPhone App：在 Discord 通話時，藍牙耳機能不能維持 A2DP（立體聲高音質），不要掉到 HFP（通話模式）。

- 即時顯示目前的輸出／輸入路由、取樣率、聲道數，每次改變都記下來
- 可切換本 App 工作階段的類別與選項（可混音、允許 A2DP／HFP、指定 iPhone 內建麥克風、實際收音）
- 路由變成 HFP 時可自動重新請求（每分鐘最多 15 次），記下每次的結果與錯誤碼
- 記錄可從右上角分享或複製
- 內建瀏覽器分頁（Discord 手機版網頁、YT Music）：通話在本 App 裡，音訊工作階段由本 App 決定

GitHub Actions 編譯沒簽章的 IPA（Artifacts 裡的 `AudioRouteProbe-ipa`），用 Sideloadly 安裝。
