# 画面との距離 (Android / Kotlin / Compose)

## 開発環境
- Android Studio
- JDK 17
- Android SDK 35
- 実機推奨（前面カメラが必要）

## ビルド
1. このフォルダをAndroid Studioで開く
2. Gradle Sync
3. Android実機をUSB接続し、実行
4. カメラ権限を許可
5. 設定画面で監視スイッチをON
6. 「他のアプリの上に重ねて表示」の設定画面が開いたら許可し、アプリに戻って再度ON

## 距離推定
`D(cm) = f_px * 6.3 / eyeDistance_px`
`f_px = focalLength_mm / sensorWidth_mm * imageWidth_px`

ML Kitの左右目ランドマーク間隔を使用し、直近7回の測定値を平均します。
端末によってセンサー情報を取得できない場合は距離を算出できません（安全側に倒して推測値を作りません）。

## Androidの制約と注意
- Android 14以降のcamera Foreground Service要件に合わせ、CAMERAとFOREGROUND_SERVICE_CAMERAを宣言しています。
- カメラForeground Serviceは、通常はアプリが表示されている状態でユーザー操作により開始してください。
- OS・端末メーカー・他アプリのカメラ利用状況により、バックグラウンド中のカメラ継続が停止される場合があります。
- SYSTEM_ALERT_WINDOWによる表示はAndroidのシステムUIや権限画面を完全にロックするものではありません。
- このアプリの距離は概算です。目の間隔6.3cmという平均値、顔の向き、カメラ特性により誤差があります。健康上の診断・保証には使用しないでください。

## 既知の改善候補
実機ごとの画角・画像クロップ補正、カメラ特性が取得できない端末向けのユーザー校正、サービス再接続、端末メーカー別のバックグラウンド制限対応は、実機検証後に追加してください。
