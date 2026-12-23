---
name: syncing-pc-issues
description: tt-rss-android で PC 側プラグイン（oceandepthz/ttrss_plugin-af_feedmod）のクローズ済み Issue からモバイル側へ反映すべき変更を差分で検出し、tt-rss-android の Issue を起票するときに使用する。
---

# PC 側 Issue からのモバイル Issue 起票（syncing-pc-issues）

## 概要

`oceandepthz/ttrss_plugin-af_feedmod` のクローズ済み Issue と、`oceandepthz/tt-rss-android` で**既に Issue 化されている参照集合との差分**を自動抽出し、モバイル側（Android WebView / 独立アセット / 独立 Java クラス）へ反映すべき変更のみを精査して GitHub Issue として起票するための手順書です。

固定の期間検索（`updated:>@today-2d` 等）ではなく、次の 2 層差分で未反映候補を拾い上げます。

- **既 Issue 化集合の自動収集**: `tt-rss-android` の全 Issue（open / closed）の本文・コメントから `ttrss_plugin-af_feedmod/(issues|pull)/<N>` を抽出して差し引く。
- **二層差分抽出**:
  - **軸 A（自動ウォーターマーク差分）**: 既反映済み `af_feedmod` Issue の最新クローズ日から安全マージン（既定 7 日前）以降にクローズされた未参照 Issue。
  - **軸 B（クライアント資産・移植済み専用エンジン差分）**: `init.js` / `init.css` / 同梱 JS ライブラリ / モバイル移植済み専用エンジン PHP を変更したコミット・PR に紐づく未参照 Issue。

> **責務の分離**: 本スキルは差分検出・精査・Issue 起票・起票後検証までを対象とします。実際のコード修正や PR 作成は各 Issue の実装タスクとして別途進めてください。

## 使用タイミング

- PC 側（`af_feedmod`）の最近の修正・新機能のうち、モバイル側に未起票のものを確認・Issue 化したいとき
- 特定の期間を問わず、過去の取りこぼし（`--all` / `--since`）を含めて差分棚卸ししたいとき
- 既存 Issue に記載済みかを確認せず、直接 `gh issue create` を叩く運用はしない

## 実行手順（順番どおりに実行）

### 1. 差分抽出スクリプトの実行

リポジトリに台帳ファイルは持たず、同梱スクリプト（必ず `node` インタプリタ経由）で最新の未反映候補を抽出します。

```bash
node .agents/skills/syncing-pc-issues/scripts/find_pc_issue_diffs.mjs
```

- オプション（`--since YYYY-MM-DD`, `--margin-days N`, `--all`, `--json` など）は `--help` で確認できます。
- 未参照候補が **0 件** の場合は、「未反映の PC 側 Issue はありません」と報告して**ここで終了**してください。

### 2. 候補 Issue の精査とモバイル側コードの横断調査

スクリプトが出力した候補（特に優先度 `HIGH` および `CHECK`）について、PC 側の変更内容とモバイル側の現状を突き合わせます。

```bash
# 候補 Issue / 関連 PR の詳細を確認する
gh issue view <PC_ISSUE_NUM> --repo oceandepthz/ttrss_plugin-af_feedmod --json number,title,labels,stateReason,body,comments
gh pr view <PC_PR_NUM> --repo oceandepthz/ttrss_plugin-af_feedmod --json number,title,body,files
```

- **モバイル側横展開チェック（必須）**: PC 側で共通化されている処理が、モバイル側では複数ファイルに独立展開されている場合があります（例: 複数サイトで同じレンダラパターンを複製しているケース）。該当キーワードで必ず横断検索し、影響ファイルを漏れなく洗い出してください。

```bash
grep -rn "<キーワードや属性名・クラス名>" \
  org.fox.ttrss/src/main/assets/ \
  org.fox.ttrss/src/main/java/org/fox/ttrss/util/ \
  org.fox.ttrss/src/test/
```

#### モバイル反映要否の判断基準

| 判定 | 該当する変更の例 |
| :--- | :--- |
| **Issue 化（`bug`）** | モバイル側レンダラ JS / Java にも同一不具合がある、サーバー側変更により既存モバイル表示が壊れる |
| **Issue 化（`enhancement`）** | 新規 `.fm-*` / `data-fm-*` マークアップと専用 CSS の追加、新サイトのオンデマンドビューアー対応、自ホスト JS ライブラリ（highlight.js / MathJax 等）による表示強化、Referer 必須画像プロキシ対応 |
| **対象外** | `af_feedmod` 定義 JSON（`site_conf.json` / `af_feedmod.json`）のみ、サーバー側の取得リトライ・ログ・PHP 運用検証のみ、スキル・ドキュメント改善のみ、標準 HTML へ展開済みで Android 側そのまま描画できる変更（例: `<themed-picture>` unwrap）、`no-change` 調査のみ |
| **対応済み** | 既に `tt-rss-android` の既存 Issue / PR / 実装で対応済み（参照 URL 漏れに注意） |

### 3. 仕分け表と Issue ドラフトの提示・承認

原則として、**起票前に「仕分け表」と「Issue ドラフト」をユーザーへ提示し、承認を待ってください**（ユーザーから「確認なしで起票して」と明示された場合のみ省略可）。

#### Issue ドラフトの必須構成（出力契約）

既存 Issue（#53, #54, #57〜#59）と同等の形式で記述します。

1. **`## 概要`**:
   - モバイル側で何を実現・修正するか。
   - **関連 `af_feedmod` Issue / PR のフル URL を必ず記載する**（例: `https://github.com/oceandepthz/ttrss_plugin-af_feedmod/issues/<N>`）。これにより次回実行時に自動で「既 Issue 化済み」として除外される。
2. **`## 対象 HTML` または `## 影響範囲と原因`**:
   - 対象クラス名・データ属性・影響する全モバイル側ファイルパス（横展開チェック結果）。
3. **`## 現状と原因`**:
   - `ArticleFragment.java` が `af_feedmod/init.js` / `init.css` を読まない前提で起きる現象・根本原因。
4. **`## 対応方針案`**:
   - `AGENTS.md` の設計制約（**JS 設定 OFF 維持**・外部 CDN 禁止・APK 同梱アセット＋仮想ホスト `https://appassets.androidplatform.net/...` 完全一致ホワイトリスト・厳格 CSP `script-src https://appassets.androidplatform.net;`）に沿った方針。
   - 更新・追加する JUnit / Node.js テスト名。

> **Public リポジトリ厳守**: `oceandepthz/tt-rss-android` は Public リポジトリです。PC 側 Issue・コメントに含まれている**個人サーバー URL・ローカル固有パス・ログ抜粋・トークン・メールアドレス等**は絶対に転載しないでください。

### 4. Issue 起票

バッククォートや `$` がシェル展開で破損しないよう、本文を一時 Markdown ファイルへ書き出してから `--body-file` で起票します。ラベルは不具合修正に `bug`、機能・CSS・表示対応に `enhancement` を付与します。

```bash
gh issue create \
  --repo oceandepthz/tt-rss-android \
  --title "<簡潔で具体的な日本語タイトル>" \
  --label "<bug または enhancement>" \
  --body-file "<本文 Markdown ファイルのパス>"
```

### 5. 起票後の検証と報告

起票後は `gh issue list` / `gh issue view` で登録内容を確認し、番号・ラベル・タイトル・URL を一覧表でユーザーへ報告します。

```bash
gh issue list --repo oceandepthz/tt-rss-android --state open --limit 10 --json number,title,labels,url
gh issue view <起票した番号> --repo oceandepthz/tt-rss-android --json number,title,labels,body,url
```

確認観点:
- タイトル・ラベル（`bug` / `enhancement`）が正しいこと
- 本文に文字化け・バッククォート欠損・シェル展開破損がないこと
- 関連 `af_feedmod` Issue / PR のフル URL が記載されていること
- 個人サーバー URL やローカル固有パス等の機密情報が混入していないこと

## 避けるべきミス

| やりがちな誤り | 起きる問題 | 正しい対処 |
| :--- | :--- | :--- |
| `updated:>@today-2d` のような期間指定だけで探す | `gh` の検索構文で展開されず 0 件になる、または長期未確認分を取りこぼす | `find_pc_issue_diffs.mjs` の既 Issue 化集合差分を使う |
| 起票本文に `af_feedmod` のフル URL を入れ忘れる | 次回実行時に「未反映候補」として再検出され重複起票につながる | `## 概要` に必ず `https://github.com/oceandepthz/ttrss_plugin-af_feedmod/issues/<N>`（および `pull/<M>`）を記載する |
| `gh issue create --body "..."` に長文 Markdown を直接渡す | バッククォートや `$` がシェル展開され本文が破損する | 一時 Markdown ファイルを作成し `--body-file` で渡す |
| PC 側の修正対象ファイルだけ見てモバイル側を調査しない | 独立複製された他レンダラ・他ユーティリティの同種バグを見落とす | 必ず `assets/`・`util/`・`src/test/` を横断 `grep` する |
| PC 側 Issue のログや個人ドメインをそのまま貼る | Public リポジトリへ個人環境情報が流出する | 起票前・起票後に必ず機密・個人環境情報を除外／確認する |
| `init.js` 等をそのまま外部読み込みする前提で方針を書く | JS 設定 OFF での安全描画・厳格 CSP 制約に違反する | 同梱アセット＋完全一致ホワイトリスト＋厳格 CSP、または Java HTML 前処理で設計する |
