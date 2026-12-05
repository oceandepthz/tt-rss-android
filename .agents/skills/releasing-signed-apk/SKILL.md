---
name: releasing-signed-apk
description: tt-rss-android で署名済み APK の GitHub Release を作成するとき、リリースタグを打つとき、または変更内容をまとめてスマホ配布用リリースを公開するときに使用する。
---

# 署名済み APK のリリース作成（releasing-signed-apk）

## 概要

署名済み APK のテスト・Lint・署名ビルド・GitHub Release 公開は、すべて GitHub Actions（`.github/workflows/build-signed-apk.yml`）が自動実行する。リリース時のローカル作業は、変更内容を要約した**注釈付きタグ（`git tag -a`）の作成と `origin` への push のみ**で完結させる。

## 使用タイミング

- 変更がコミット・`origin/master` へ push 済みで、スマホ配布用の新しい GitHub Release を公開するとき
- 途中作業中や未コミット変更が残っている状態では使用しない

## リリース手順（順番どおりに実行）

### 1. 作業ツリーと変更差分の確認

未コミット変更がない状態（`## master...origin/master`）と最新のリモートタグを確認してから、前回リリース以降の差分を把握する。未コミット変更がある場合は勝手にコミットせず、先に整理を確認する（連番重複を防ぐため `git fetch --tags origin` で事前にリモートタグを同期する）。

```bash
git fetch --tags origin
git status -sb
PREV_TAG=$(git describe --tags --abbrev=0 --match 'v*' 2>/dev/null || true)
git log --oneline "${PREV_TAG}..HEAD"
git diff --stat "${PREV_TAG}..HEAD"
```

### 2. タグ名とタグメッセージの作成（出力契約）

タグ名は実行時点の UTC 年月（先頭ゼロなし `YY.M`）と当月内連番（1 始まり）を組み合わせた SemVer 形式 **`v<YY>.<M>.<月内連番>`**（例: `v26.12.1`, `v26.12.2`, `v27.1.1`）とし、年月を固定値にしない。GitHub の Releases 一覧では同日リリースがタグ名の SemVer 降順で並ぶため、ハッシュ末尾ではなく単調増加する連番を使うことで常に最新が先頭になる。

注釈付きタグのメッセージは、必ず次の 2 段落構造で作成する。

| 要素 | ルール | GitHub Release への展開先 |
| :--- | :--- | :--- |
| **タグ名** | `v<YY>.<M>.<月内連番>`（例: `v26.12.1`・重複不可） | タグおよびリリースベース名 |
| **第 1 段落（1 行目）** | 簡潔なタイトル補足（日本語・体言止め、先頭に `- ` を付けない、タグ名を含めない） | Release タイトル: `<タグ名> (<1行目>)` |
| **第 2 段落（空行後）** | ユーザー視点の変更内容を日本語箇条書き（`- ...`）で 2〜4 行に要約 | `## 変更内容` セクション本文 |
| **検証情報・見出し** | タグ本文には**書かない**（`## 変更内容` / `## 検証情報` / SHA-256 / コミットハッシュ不要） | CI が `## 検証情報` と見出しを自動付与 |

```bash
YM="$(date -u +%y).$((10#$(date -u +%m)))"
YM_REGEX="${YM//./\\.}"
LAST_SEQ=$(git tag -l "v${YM}.*" | sed -n "s/^v${YM_REGEX}\.\([0-9][0-9]*\)$/\1/p" | sort -n | tail -n 1)
NEXT_SEQ=$(( ${LAST_SEQ:-0} + 1 ))
TAG_NAME="v${YM}.${NEXT_SEQ}"

git tag -a "${TAG_NAME}" \
  -m "Mermaid 全体表示・全画面ピンチズーム対応" \
  -m "- 記事内の図表をデフォルトで画面幅フィットの全体表示に変更
- 図のタップから SVG 画質のまま全画面ピンチズームできるよう対応"

git push origin "${TAG_NAME}"
```

### 3. CI 完了と Release 公開の確認

`git push origin "${TAG_NAME}"` で自動起動した `Build Signed APK` を監視し、テスト・Lint・署名・Release 作成のすべてが成功したことを確認してから URL を案内する。

```bash
gh run list --repo oceandepthz/tt-rss-android --workflow build-signed-apk.yml --limit 5
gh run watch <RUN_ID> --repo oceandepthz/tt-rss-android --exit-status
gh release view "${TAG_NAME}" --repo oceandepthz/tt-rss-android --json url,name,body,assets
```

## 避けるべきミス

| やりがちな誤り | 起きる問題 | 正しい対処 |
| :--- | :--- | :--- |
| 軽量タグ（`git tag v...`）を打つ | タイトル補足と要約が付かず、コミットログ羅列になる | 必ず `git tag -a` で 2 段落の注釈を付ける |
| コミットメッセージをそのまま並べる | ハッシュや内部作業名（`CI:` 等）が混ざり読みにくい | 差分を読み、ユーザー視点の日本語箇条書きへ要約する |
| `gh release create` やローカル Gradle を手動実行する | ローカル環境は SDK/RAM 不足、かつ CI 自動公開と二重になる | `git tag -a` と `git push origin <TAG>` のみ行う |
| タグ本文に `## 変更内容` や `## 検証情報` を書く | CI 側で見出しが重複生成される | 1 行目＝補足、2 段落目＝`- ` 箇条書きのみ書く |
| 未コミット変更を勝手にコミットしてタグを打つ | 意図しない途中変更がリリースに混入する | `git status -sb` がクリーンな状態で実行する |
