# 画面ミラー

Androidスマホの画面を、同じWi-Fi内のPCのブラウザに表示します。

## APKの作り方

1. このフォルダの中身をGitHubのリポジトリの直下に置いてpushする(`.github` フォルダも含める)
2. Actionsタブの `build-apk` が終わったら、`screen-mirror-apk` をダウンロードする
3. 解凍した `app-debug.apk` をスマホに入れる

Android Studioがある場合は、このフォルダを開いて実行しても作れます。

## 使い方

1. スマホとPCを同じWi-Fiにつなぐ
2. アプリで「画面の送信を開始」を押して許可する
3. 表示されたURLをPCのChromeかEdgeで開く

音声は送りません。同時に見られるのは1画面です。通信はhttpのため、信頼できるWi-Fiで使ってください。
