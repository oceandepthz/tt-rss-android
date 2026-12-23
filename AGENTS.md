# AGENTS.md

このリポジトリ（`oceandepthz/tt-rss-android`）で作業する AI エージェント向けの常時ルールです。

## 1. リポジトリの位置づけと公開前提

- `tt-rss/tt-rss-android`（`upstream`）のフォーク（**Public リポジトリ**・GPLv3）です。
- `upstream` からの追従・マージをしやすくするため、既存クラスへの変更は最小限に抑え、独自機能は独立したクラス・アセット・リソースへ分離してください。
- **Public リポジトリ厳守**: Keystore・パスワード・トークン・個人サーバー URL・ローカル固有パスなどの機密情報や個人環境情報をコード・コメント・コミット・Issue に含めないでください。

## 2. ビルド・テスト環境と検証方針

- **ローカル環境で `./gradlew` を実行しない**: この環境は Android SDK 未導入（`ANDROID_HOME` 未設定）かつ省メモリのため、Gradle ビルド・Android ユニットテスト・Lint はローカル実行せず GitHub Actions で検証します。
- **ローカルで実行可能なテスト**: Mermaid レンダラの JS ユニットテストは Node.js で即時実行できます。
  ```bash
  node --test org.fox.ttrss/src/test/js/mermaid_renderer_test.mjs
  ```
- **CI 検証内容**:
  - PR 作成・更新時（`.github/workflows/validate-pr.yml`）: コード変更時に JDK 21 環境で `./gradlew --no-daemon check assembleDebug` が実行されます（`*.md` や `.github/**` 等のみの変更時は `paths-ignore` によりスキップ）。
  - `master` / `v*` タグの push 時（`.github/workflows/build-signed-apk.yml`）: JDK 21 環境で `./gradlew --no-daemon testDebugUnitTest lintDebug` と `assembleSigned` が実行されます。
  - **ErrorProne が有効**かつ **Android Lint は `abortOnError = true`**（`SuspiciousIndentation` 有効）のため、CI 失敗を避けるよう型・null・インデント・リソース参照に注意してください。

## 3. コーディング規約

- `.editorconfig` に従ってください。
  - `*.java`: UTF-8 / **タブインデント（幅 4）** / LF / 末尾空白なし
  - `*.gradle`: UTF-8 / スペース 4 / LF / 末尾空白なし
- UI 文言を追加・変更する場合は、`org.fox.ttrss/src/main/res/values/strings.xml`（英語）と `org.fox.ttrss/src/main/res/values-ja/strings.xml`（日本語）の両方を揃えてください。
- 独自追加・変更するコードのコメントやドキュメントは日本語で記述してください。

## 4. 独自機能（Mermaid 描画）の設計制約

- アプリの「JavaScript を有効にする」設定が **OFF のままでも安全に描画できる設計** を維持してください。
  - 外部 CDN は使用せず、APK 同梱アセット（`org.fox.ttrss/src/main/assets/mermaid/`）のみを仮想ホスト `https://appassets.androidplatform.net/assets/mermaid/...` 経由で配信します（`MermaidWebViewSupport.interceptRequest()` の完全一致ホワイトリストを維持すること）。
  - JS 設定 OFF の記事では `MermaidWebViewSupport` の厳格 CSP（`script-src https://appassets.androidplatform.net;`）を必ず付与し、記事由来の任意スクリプト実行を防いでください。
- `mermaid-renderer.js` や `MermaidArticleProcessor` を変更した場合は、対応するテスト（`org.fox.ttrss/src/test/js/mermaid_renderer_test.mjs` / `org.fox.ttrss/src/test/java/org/fox/ttrss/MermaidArticleProcessorTest.java`）も併せて更新してください。

## 5. Git・リリース運用

- **`master` への直接 push 禁止（PR 経由必須）**: デフォルトブランチの `master` は GitHub の Repository Ruleset で保護されています（オーナー含め直 push・削除・強制 push 不可）。変更は必ず作業ブランチ（例: `feat/...`, `fix/...`, `chore/...`）を作成して `origin` へ push し、Pull Request 経由で `master` へマージしてください。
- `upstream`（`tt-rss/tt-rss-android`）の変更を取り込む場合は、必ず `.agents/skills/syncing-upstream/SKILL.md`（`syncing-upstream` スキル）の手順に従い、作業ブランチへのマージおよび Merge commit（`--merge`）による PR マージを行ってください。
- PC 側プラグイン（`oceandepthz/ttrss_plugin-af_feedmod`）のクローズ済み Issue からモバイル側 Issue を起票する場合は、必ず `.agents/skills/syncing-pc-issues/SKILL.md`（`syncing-pc-issues` スキル）の手順に従い、既 Issue 化集合との差分で未反映候補を検出してください。
- 署名済み APK のビルドおよび GitHub Release 公開はすべて `.github/workflows/build-signed-apk.yml` に任せます。ローカルで `gh release create` や手動の署名ビルドを行わないでください。
- 新しいリリースを作成する場合は、必ず `.agents/skills/releasing-signed-apk/SKILL.md`（`releasing-signed-apk` スキル）の手順に従い、2 段落形式の注釈付きタグ（`git tag -a v<YY>.<M>.<月内連番>`、例: `v26.12.1`）を作成して `origin` へ push してください。
- `master` や既存リリース用タグの履歴書き換え・強制 push は禁止です。
