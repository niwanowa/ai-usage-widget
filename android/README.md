# Android アプリ

Worker から残量を読み取り、ホーム画面のウィジェットに表示する。Android 12 以上で動く。見た目と表示の決まりは[設計](../design/design.md)にある。

約15分ごとに自動で更新する。15分は目安で、Android の省電力機能によって遅れることがある。

すぐに更新するときは、右上の更新ボタンを押す。ボタン以外の場所をタップしても同じように更新する。ただし、muse のカードをタップすると Muse アプリが開く。

更新で取るのは Worker にある最新の値で、PC や Muse に新しい値を送らせるわけではない。値がいつのものかは、各カードの「○分前の値」で分かる。

## はじめの設定

1. アプリを開き、Worker の URL と読み取り用の鍵（`READ_KEY`）を入れる。コピーした値は「貼り付け」で入る
2. 「保存して確認」を押し、使用量を読み取れたと表示されるのを確かめる
3. 「ホーム画面にウィジェットを追加」を押す

URL と鍵は Android Keystore の鍵で暗号化して端末の中に保存し、バックアップには含めない。APK にも入っていない。

## ビルドとテスト

JDK 21 と、Android SDK の Platform 37・Build Tools 36 を使う。

```sh
cd android
./gradlew :app:testDebugUnitTest
```

テストではウィジェットと設定画面を実際の部品で描き、`app/build/widget/` に PNG で保存する。表示を変えたら、この画像で確かめる。

インストール用の APK は署名鍵の場所とパスワードを環境変数で渡して作る。鍵の別名は `widget` にする。

```sh
WIDGET_KEYSTORE=（keystore のパス） WIDGET_KEYSTORE_PASSWORD=（パスワード） \
  ./gradlew :app:assembleRelease --no-daemon --no-configuration-cache
```

パスワードはコマンドに直接書かず、パスワード管理ツールから環境変数へ渡す。末尾の2つのオプションはパスワードを Gradle の常駐プロセスやキャッシュに残さないために付ける。

上書き更新には、前と同じ署名鍵が要る。更新するときは `versionCode` も上げる。
