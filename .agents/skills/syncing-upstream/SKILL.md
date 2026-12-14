---
name: syncing-upstream
description: tt-rss-android で upstream（tt-rss/tt-rss-android）の最新変更を取り込むとき、フォークを upstream と同期するとき、または upstream 追従用の PR を作成・マージするときに使用する。
---

# `upstream` 変更の取り込み（syncing-upstream）

## 概要

`upstream`（`https://github.com/tt-rss/tt-rss-android`）の `master` ブランチにおける最新変更を、`oceandepthz/tt-rss-android` へ安全かつ再現性高く取り込むための手順書です。

本リポジトリは `master` ブランチ保護（PR 経由必須）かつリポジトリ設定上 `squash` / `rebase` も選択可能であるため、**作業ブランチへの `git merge --no-ff upstream/master`** と **PR の `gh pr merge --merge`（Merge commit）** を徹底し、共通祖先（`merge-base`）を正しく前進させます。

> **責務の分離**: 本スキルは `upstream/master` の取り込み（PR 作成・マージ）までを対象とします。署名済み APK のリリース作成（タグ打ち）は行わず、必要時のみ `.agents/skills/releasing-signed-apk/SKILL.md`（`releasing-signed-apk` スキル）の利用を案内してください。

## 使用タイミング

- `master` がクリーンで、`upstream/master` の最新変更を取り込みたいとき
- 未コミット変更が残っている状態や、別機能・別修正ブランチで作業中のときは使用しない

## 取り込み手順（順番どおりに実行）

### 1. 作業ツリー・リモート・差分の確認

未コミット変更がないことと `upstream` リモートの向き先を確認し、`origin` / `upstream` を最新化してから差分を確認します。未コミット変更がある場合は勝手にコミット・破棄せず中断してください。

```bash
git status -sb
```

1. `upstream` リモートが未設定なら追加し、設定済みなら `tt-rss/tt-rss-android` を指しているか確認します（HTTPS / SSH、`.git` や末尾 `/` の有無は許容。別リポジトリを指していれば停止してユーザーに確認）。

```bash
if ! git remote get-url upstream >/dev/null 2>&1; then
  git remote add upstream https://github.com/tt-rss/tt-rss-android.git
else
  git remote get-url upstream
fi
```

2. リモートを取得し、ローカル `master` を `origin/master` へ fast-forward 同期したうえで未取り込み差分を確認します。

```bash
git fetch --prune origin
git fetch --prune upstream
git checkout master
git merge --ff-only origin/master
git log --oneline master..upstream/master
git diff --stat master...upstream/master
```

- `git log --oneline master..upstream/master` が **0 件（差分なし）** の場合は、「`upstream/master` はすでに `master` へ取り込み済み（最新）」と報告して**ここで終了**してください。空ブランチや空 PR は作成しません。

### 2. 取り込み用ブランチの作成とマージ

UTC 日付ベースで作業ブランチ（`chore/sync-upstream-<YYYYMMDD>`）を作成し、`upstream/master` を Merge commit（`--no-ff`）でマージします。同日に既存ブランチがローカルまたは `origin` に存在する場合は `-2`, `-3` ... を付与してください。

```bash
SYNC_DATE=$(date -u +%Y%m%d)
BRANCH_NAME="chore/sync-upstream-${SYNC_DATE}"
SUFFIX=2
while git show-ref --verify --quiet "refs/heads/${BRANCH_NAME}" || \
      git show-ref --verify --quiet "refs/remotes/origin/${BRANCH_NAME}"; do
  BRANCH_NAME="chore/sync-upstream-${SYNC_DATE}-${SUFFIX}"
  SUFFIX=$((SUFFIX + 1))
done

git checkout -b "${BRANCH_NAME}" master
UPSTREAM_SHA=$(git rev-parse --short=8 upstream/master)
git merge --no-ff upstream/master -m "Chore: upstream/master を取り込み (${UPSTREAM_SHA})"
```

- **`git rebase upstream/master` は禁止**です（公開済み `master` との履歴不整合・強制 push につながるため）。

### 3. 競合解消とフォーク固有制約の確認

競合が発生した場合（および競合がなくても該当ファイルに変更が入った場合）は、下表のルールに従って解消・点検します。`--ours` / `--theirs` の無条件一括採用は避け、必ず 3-way 差分を確認してください。

| 分類 | 対象ファイル | マージ時の方針 |
| :--- | :--- | :--- |
| **削除維持（`modify/delete` 競合）** | `.github/workflows/build-debug-apk.yml`<br>`.gitlab-ci.yml`<br>`CONTRIBUTING.md`<br>`utils/autoMergeRequest.sh` | フォークで意図的に削除済み。原則 `git rm <path>` で削除を維持する（upstream 側に不可欠な変更がある場合はユーザーへ確認）。 |
| **独自統合（`both modified` 競合）** | `org.fox.ttrss/src/main/java/org/fox/ttrss/ArticleFragment.java` | upstream の修正を取り込みつつ、全 `*WebViewSupport` 連携・JS 設定 OFF 時の厳格 CSP（`script-src https://appassets.androidplatform.net;`）・ホワイトリスト配信・動画/画像/Mermaid/各種漫画ビューア連携を保持する。 |
| **独自リソース・設定** | `org.fox.ttrss/src/main/res/values/strings.xml`<br>`org.fox.ttrss/src/main/res/values-ja/strings.xml`<br>`org.fox.ttrss/src/main/res/xml/preferences.xml` | Mermaid 関連 4 文字列および `article_mermaid_enabled` 設定を保持し、英語・日本語両リソースの整合性を維持する。 |
| **依存・ビルド定義** | `org.fox.ttrss/build.gradle`<br>`gradle/wrapper/gradle-wrapper.properties` | Dependabot 等でフォーク側が先行更新済みの依存は新しい版を優先する。AGP / Gradle / SDK のメジャー更新など破壊的変更は大規模変更としてユーザー確認対象とする。 |

- Java / Gradle ファイルを編集した場合は `.editorconfig`（`*.java`: UTF-8・タブ幅 4・LF・末尾空白なし、`*.gradle`: スペース 4）および ErrorProne / Android Lint（`SuspiciousIndentation`・`abortOnError = true`）に違反しないか確認します。
- 競合解消後にステージしてマージコミットを確定します。

```bash
git commit -m "Chore: upstream/master を取り込み (${UPSTREAM_SHA})"
```

### 4. ローカル検証（`./gradlew` は実行しない）

ローカル環境は Android SDK 未導入かつ省メモリのため、**`./gradlew`（`testDebugUnitTest` 等）は一切実行しません**（ユーザーから実行を求められても環境制約を説明し、GitHub Actions に委ねてください）。

```bash
# Node.js によるローカル JS ユニットテスト全件の実行
node --test org.fox.ttrss/src/test/js/*_test.mjs

# 競合マーカー残り・末尾空白・意図しないファイル復活がないか確認
git diff --check origin/master...HEAD
git diff --stat origin/master...HEAD
```

### 5. push・PR 作成・CI（`Validate PR`）確認

作業ブランチを `origin` へ push し、PR を作成します。

```bash
git push -u origin "${BRANCH_NAME}"

gh pr create \
  --repo oceandepthz/tt-rss-android \
  --base master \
  --head "${BRANCH_NAME}" \
  --title "Chore: upstream/master の最新変更を取り込み (${UPSTREAM_SHA})" \
  --body "## 概要
\`upstream\` (\`tt-rss/tt-rss-android\`) の \`master\` ブランチにおける最新変更（\`${UPSTREAM_SHA}\` まで）を取り込みます。

## 取り込み対象コミット
- （\`git log --oneline origin/master..upstream/master\` の内容を要約）

## 影響範囲とマージ方針
- （変更ファイル・競合解消の有無と内容を記載）
- 今後の upstream 追従時に共通祖先（\`merge-base\`）を正しく前進させるため、Merge commit（\`--merge\`）でマージします。

## 検証内容
- ローカルで \`node --test org.fox.ttrss/src/test/js/*_test.mjs\` を実行し、全テスト成功を確認済み。
- GitHub Actions の \`Validate PR\`（\`./gradlew --no-daemon check assembleDebug\`）による検証を実施します（対象外パスのみの場合はスキップ）。"
```

- PR 作成後、`.github/workflows/validate-pr.yml`（`Validate PR`）の起動を確認します。
  - **起動した場合**: `gh run watch <RUN_ID> --repo oceandepthz/tt-rss-android --exit-status` で成功完了を待ちます。
  - **`paths-ignore` のみの場合**: 差分が `.github/**`, `utils/**`, `.*`, `*.md` のみで構成されているときは `Validate PR` が自動スキップされるため、無限待機せず差分ファイルの内容（権限・YAML 構文・削除維持ファイルの復活有無）を確認したうえで次ステップへ進みます。

```bash
gh pr checks <PR_NUMBER> --repo oceandepthz/tt-rss-android
gh run list --repo oceandepthz/tt-rss-android --workflow validate-pr.yml --branch "${BRANCH_NAME}" --limit 5
```

### 6. Merge commit でのマージと `merge-base` 検証

#### マージ前停止条件（該当時は自動マージせずユーザー承認を待つ）

次のいずれかに該当する場合は PR をマージせず、**PR URL・変更要約・競合解消内容（または CI 失敗箇所）を提示して停止**し、ユーザーの承認を待ってください。

1. **競合解消を伴った場合**（`modify/delete` や `both modified` の手動解消を含む）
2. **大規模・破壊的変更を含む場合**（Gradle / AGP / targetSdk・compileSdk のメジャー更新、`ArticleFragment.java` の大幅改変など）
3. **`Validate PR` が失敗した場合**

#### マージ実行（停止条件に該当しない場合、またはユーザー承認後）

- マージ方式は**必ず `--merge`（Merge commit）**を使用します（ユーザーから `--squash` / `--rebase` を求められても、`merge-base` が前進せず次回以降に再競合する理由を説明して `--merge` を採用してください）。
- リポジトリ設定および既存運用に合わせ、**`--delete-branch` は付けません**。

```bash
gh pr merge <PR_NUMBER> --repo oceandepthz/tt-rss-android --merge
```

マージ完了後、ローカル `master` を `origin/master` へ同期し、`merge-base` が取り込んだ `upstream/master` と完全一致することを検証します。

```bash
git checkout master
git fetch --prune origin
git merge --ff-only origin/master
test "$(git merge-base master upstream/master)" = "$(git rev-parse upstream/master)"
```

必要に応じて、「スマホ配布用のリリースを作成する場合は `releasing-signed-apk` スキルを使用できます」と案内して完了します。

## 避けるべきミス

| やりがちな誤り | 起きる問題 | 正しい対処 |
| :--- | :--- | :--- |
| `--squash` / `--rebase` でマージする | `merge-base` が前進せず、次回取り込み時に過去変更が再競合する | 作業ブランチは `--no-ff`、PR は `gh pr merge --merge` を使う |
| `git rebase upstream/master` を使う | 公開済み `master` の履歴改変・強制 push になりルール違反 | 必ずマージコミットで取り込む |
| `master` へ直接マージ・push する | Repository Ruleset で拒否される | `chore/sync-upstream-<YYYYMMDD>` ブランチから PR を出す |
| ローカルで `./gradlew` を実行する | Android SDK 未導入・省メモリ環境のため失敗または高負荷になる | ローカルは `node --test org.fox.ttrss/src/test/js/*_test.mjs` のみ実行し、Gradle 検証は CI に任せる |
| 削除維持ファイル（`build-debug-apk.yml` 等）を競合解消で復活させる | 不要ワークフローや GitLab 時代のファイルが再混入する | `git rm` で削除を維持する |
| 競合解消や大規模変更を無確認で自動マージする | `ArticleFragment.java` の独自機能・JS OFF 厳格 CSP が壊れる恐れがある | PR 作成と検証まで行い、マージ前に停止してユーザー承認を待つ |
| `paths-ignore` のみ変更時に `Validate PR` を待ち続ける | `Validate PR` は起動しないため完了しない | 変更パスを確認し、スキップ仕様を明記して次へ進む |
| 差分 0 件のまま作業ブランチや空 PR を作る | 無意味な履歴や空 PR が増える | `master..upstream/master` が 0 件なら即報告して終了する |
