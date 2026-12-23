#!/usr/bin/env node
/**
 * PC 側プラグイン（ttrss_plugin-af_feedmod）のクローズ済み Issue と、
 * モバイル側（tt-rss-android）で既に Issue 化済みの参照集合を比較し、
 * 未反映候補を二層差分（自動ウォーターマーク + クライアント資産変更照合）で抽出するスクリプト。
 *
 * Node.js 標準モジュールのみで動作し、外部パッケージへの依存を持たない。
 */

import { execFileSync } from 'node:child_process';
import path from 'node:path';
import { fileURLToPath } from 'node:url';

export const DEFAULT_ANDROID_REPO = 'oceandepthz/tt-rss-android';
export const DEFAULT_PC_REPO = 'oceandepthz/ttrss_plugin-af_feedmod';
export const DEFAULT_FALLBACK_SINCE = '2026-12-07';
export const DEFAULT_MARGIN_DAYS = 7;

export const DEFAULT_EXCLUDED_LABELS = [
	'add-definition',
	'fix-definition',
	'remove-definition',
	'no-change',
	'skill',
	'wontfix',
	'duplicate',
	'invalid',
];

const AF_FEEDMOD_REF_REGEX = /ttrss_plugin-af_feedmod\/(issues|pull)\/(\d+)/gi;
const HASH_NUMBER_REGEX = /(?:^|[^\w/])#(\d+)\b/g;
const ISSUES_URL_REGEX = /\/issues\/(\d+)\b/gi;
const DATE_YYYY_MM_DD_REGEX = /^\d{4}-\d{2}-\d{2}$/;

const CLIENT_IMPACT_EXACT = new Set([
	'init.js',
	'init.css',
]);

const CLIENT_IMPACT_PREFIXES = [
	'mermaid/',
	'mathjax/',
	'highlight/',
	'assets/',
];

const PORTED_ENGINE_EXACT = new Set([
	'classes/ImageProxyHandler.php',
	'classes/ComiciContent.php',
	'classes/AndFactoryContent.php',
	'classes/YanmagaContent.php',
	'classes/ShogakukanContent.php',
	'classes/GorakuwebContent.php',
	'classes/ComicFuzContent.php',
	'classes/NicoMangaContent.php',
	'classes/YnjnContent.php',
]);

const PORTED_ENGINE_PREFIXES = [
	'classes/Newsdig',
	'classes/Yahoo',
	'classes/GigaViewer',
	'classes/Zenn',
	'classes/Qiita',
	'classes/Docswell',
	'classes/SpeakerDeck',
	'classes/Fanbox',
	'classes/Reddit',
	'classes/GanganOnline',
	'classes/Shincomi',
	'classes/Nitter',
];

const LOW_IMPACT_PREFIXES = [
	'tests/',
	'docs/',
	'.opencode/',
	'.agents/',
	'.github/',
	'scripts/',
];

const LOW_IMPACT_EXACT = new Set([
	'site_conf.json',
	'af_feedmod.json',
	'candidates.sh',
	'deletelist.sh',
	'package.json',
	'package-lock.json',
]);

const PRIORITY_RANK = {
	HIGH: 0,
	CHECK: 1,
	LOW: 2,
};

/**
 * パス文字列の先頭の ./ や / を除去し、スラッシュ区切りへ正規化する。
 *
 * @param {string} filePath 対象パス
 * @returns {string} 正規化後のパス
 */
function normalizeRepoPath(filePath) {
	return String(filePath || '')
		.replace(/\\/g, '/')
		.replace(/^(?:\.\/|\/)+/, '')
		.trim();
}

/**
 * 本文・コメント文字列から ttrss_plugin-af_feedmod の Issue / PR 番号を重複除去して抽出する。
 *
 * @param {string} text 走査対象テキスト
 * @returns {{ issues: number[], prs: number[] }} 抽出結果
 */
export function extractAfFeedmodRefs(text) {
	const issues = new Set();
	const prs = new Set();
	const source = String(text || '');
	AF_FEEDMOD_REF_REGEX.lastIndex = 0;

	let match;
	while ((match = AF_FEEDMOD_REF_REGEX.exec(source)) !== null) {
		const kind = match[1].toLowerCase();
		const num = Number(match[2]);
		if (!Number.isInteger(num) || num <= 0) {
			continue;
		}
		if (kind === 'issues') {
			issues.add(num);
		} else if (kind === 'pull') {
			prs.add(num);
		}
	}

	return {
		issues: [...issues].sort((a, b) => a - b),
		prs: [...prs].sort((a, b) => a - b),
	};
}

/**
 * モバイル側 Issue 一覧の本文およびコメントから、既に参照済みの PC 側 Issue / PR 番号を集約する。
 *
 * @param {Array<{ number: number, body?: string, comments?: Array<{ body?: string }> }>} androidIssues モバイル側 Issue 一覧
 * @returns {{ trackedIssues: Map<number, number[]>, trackedPrs: Map<number, number[]> }} 参照元モバイル Issue 番号への対応マップ
 */
export function collectTrackedRefs(androidIssues) {
	const trackedIssues = new Map();
	const trackedPrs = new Map();

	const addRef = (map, refNum, androidNum) => {
		if (!map.has(refNum)) {
			map.set(refNum, []);
		}
		const list = map.get(refNum);
		if (!list.includes(androidNum)) {
			list.push(androidNum);
			list.sort((a, b) => a - b);
		}
	};

	for (const issue of androidIssues || []) {
		const androidNum = Number(issue?.number);
		if (!Number.isInteger(androidNum) || androidNum <= 0) {
			continue;
		}

		const chunks = [issue?.body || ''];
		if (Array.isArray(issue?.comments)) {
			for (const comment of issue.comments) {
				chunks.push(comment?.body || '');
			}
		}

		const refs = extractAfFeedmodRefs(chunks.join('\n'));
		for (const num of refs.issues) {
			addRef(trackedIssues, num, androidNum);
		}
		for (const num of refs.prs) {
			addRef(trackedPrs, num, androidNum);
		}
	}

	return { trackedIssues, trackedPrs };
}

/**
 * 既参照 PC 側 Issue のうち最新の closedAt から marginDays 日前の日付（UTC, YYYY-MM-DD）を算出する。
 * 一致する Issue が無い場合は fallbackSince を返す。
 *
 * @param {Array<{ number: number, closedAt?: string | null }>} afIssues PC 側クローズ済み Issue 一覧
 * @param {Map<number, number[]> | Set<number>} trackedIssues 既参照 Issue 番号集合
 * @param {number} [marginDays=7] 安全マージン日数
 * @param {string} [fallbackSince='2026-12-07'] 一致 0 件時のフォールバック日付
 * @returns {string} YYYY-MM-DD 形式の基準日
 */
export function computeAutoSinceDate(
	afIssues,
	trackedIssues,
	marginDays = DEFAULT_MARGIN_DAYS,
	fallbackSince = DEFAULT_FALLBACK_SINCE,
) {
	const hasTracked = (num) => (
		trackedIssues instanceof Map || trackedIssues instanceof Set
			? trackedIssues.has(num)
			: false
	);

	let latestMs = -Infinity;
	for (const issue of afIssues || []) {
		const num = Number(issue?.number);
		if (!hasTracked(num) || !issue?.closedAt) {
			continue;
		}
		const ts = Date.parse(issue.closedAt);
		if (Number.isFinite(ts) && ts > latestMs) {
			latestMs = ts;
		}
	}

	if (!Number.isFinite(latestMs)) {
		return fallbackSince;
	}

	const safeMargin = Number.isFinite(marginDays) && marginDays >= 0 ? Math.floor(marginDays) : DEFAULT_MARGIN_DAYS;
	const targetDate = new Date(latestMs - safeMargin * 24 * 60 * 60 * 1000);
	return targetDate.toISOString().slice(0, 10);
}

/**
 * コミットメッセージや PR タイトル・本文から参照 Issue 番号（#123 や /issues/123）を重複除去して抽出する。
 *
 * @param {string} text 走査対象テキスト
 * @returns {number[]} 昇順の Issue 番号配列
 */
export function extractIssueNumbersFromText(text) {
	const nums = new Set();
	const source = String(text || '');

	HASH_NUMBER_REGEX.lastIndex = 0;
	let match;
	while ((match = HASH_NUMBER_REGEX.exec(source)) !== null) {
		const num = Number(match[1]);
		if (Number.isInteger(num) && num > 0) {
			nums.add(num);
		}
	}

	ISSUES_URL_REGEX.lastIndex = 0;
	while ((match = ISSUES_URL_REGEX.exec(source)) !== null) {
		const num = Number(match[1]);
		if (Number.isInteger(num) && num > 0) {
			nums.add(num);
		}
	}

	return [...nums].sort((a, b) => a - b);
}

/**
 * クライアント側（JS / CSS / 同梱アセット）へ直接影響するファイルパスかを判定する。
 *
 * @param {string} filePath リポジトリ相対パス
 * @returns {boolean} 該当する場合 true
 */
export function isClientImpactPath(filePath) {
	const p = normalizeRepoPath(filePath);
	if (!p) {
		return false;
	}
	if (CLIENT_IMPACT_EXACT.has(p)) {
		return true;
	}
	return CLIENT_IMPACT_PREFIXES.some((prefix) => p.startsWith(prefix));
}

/**
 * モバイル側へ移植済みの専用エンジン・画像プロキシ PHP パスかを判定する。
 *
 * @param {string} filePath リポジトリ相対パス
 * @returns {boolean} 該当する場合 true
 */
export function isPortedEnginePath(filePath) {
	const p = normalizeRepoPath(filePath);
	if (!p) {
		return false;
	}
	if (PORTED_ENGINE_EXACT.has(p)) {
		return true;
	}
	return PORTED_ENGINE_PREFIXES.some((prefix) => p.startsWith(prefix));
}

/**
 * 定義 JSON・テスト・ドキュメント・運用スクリプト等の低影響ファイルかを判定する。
 *
 * @param {string} filePath リポジトリ相対パス
 * @returns {boolean} 該当する場合 true
 */
export function isLowImpactOnlyPath(filePath) {
	const p = normalizeRepoPath(filePath);
	if (!p) {
		return false;
	}
	if (LOW_IMPACT_EXACT.has(p)) {
		return true;
	}
	if (p.toLowerCase().endsWith('.md')) {
		return true;
	}
	return LOW_IMPACT_PREFIXES.some((prefix) => p.startsWith(prefix));
}

/**
 * 変更ファイル一覧等から候補 Issue のトリアージ優先度を分類する。
 *
 * @param {{ changedFiles?: string[], labels?: Array<string | { name?: string }>, title?: string }} input 候補情報
 * @returns {'HIGH' | 'CHECK' | 'LOW'} 優先度分類
 */
export function classifyCandidate({ changedFiles = [] } = {}) {
	const files = Array.isArray(changedFiles)
		? changedFiles.map((f) => normalizeRepoPath(f)).filter(Boolean)
		: [];

	if (files.length === 0) {
		return 'CHECK';
	}
	if (files.some((f) => isClientImpactPath(f) || isPortedEnginePath(f))) {
		return 'HIGH';
	}
	if (files.every((f) => isLowImpactOnlyPath(f))) {
		return 'LOW';
	}
	return 'CHECK';
}

/**
 * PC 側クローズ済み Issue 一覧から、除外ラベル・NOT_PLANNED・既 Issue 化済み・既対応 PR 紐づき済みを除外する。
 *
 * @param {Array<{ number: number, labels?: Array<string | { name?: string }>, stateReason?: string }>} afIssues PC 側クローズ済み Issue 一覧
 * @param {Map<number, number[]> | Set<number>} trackedIssues 既参照 Issue 番号集合
 * @param {Map<number, number[]> | Set<number>} trackedPrs 既参照 PR 番号集合
 * @param {Map<number, number[]>} [linkedPrsByIssue=new Map()] Issue 番号から紐づくマージ済み PR 番号配列へのマップ
 * @param {string[]} [excludedLabels=DEFAULT_EXCLUDED_LABELS] 除外対象ラベル一覧
 * @returns {Array<object>} 未参照候補 Issue 一覧
 */
export function filterUnreferencedIssues(
	afIssues,
	trackedIssues,
	trackedPrs,
	linkedPrsByIssue = new Map(),
	excludedLabels = DEFAULT_EXCLUDED_LABELS,
) {
	const excludedSet = new Set((excludedLabels || []).map((l) => String(l).toLowerCase()));
	const hasIssue = (num) => (
		trackedIssues instanceof Map || trackedIssues instanceof Set
			? trackedIssues.has(num)
			: false
	);
	const hasPr = (num) => (
		trackedPrs instanceof Map || trackedPrs instanceof Set
			? trackedPrs.has(num)
			: false
	);

	return (afIssues || []).filter((issue) => {
		const num = Number(issue?.number);
		if (!Number.isInteger(num) || num <= 0) {
			return false;
		}
		if (String(issue?.stateReason || '').toUpperCase() === 'NOT_PLANNED') {
			return false;
		}
		const labelNames = (issue?.labels || []).map((label) => (
			typeof label === 'string' ? label : String(label?.name || '')
		));
		if (labelNames.some((name) => excludedSet.has(name.toLowerCase()))) {
			return false;
		}
		if (hasIssue(num)) {
			return false;
		}
		const linkedPrs = linkedPrsByIssue instanceof Map ? (linkedPrsByIssue.get(num) || []) : [];
		if (linkedPrs.some((prNum) => hasPr(prNum))) {
			return false;
		}
		return true;
	});
}

/**
 * CLI 引数を解析する。
 *
 * @param {string[]} argv process.argv.slice(2)
 * @returns {{
 *   since: string | null,
 *   marginDays: number,
 *   all: boolean,
 *   json: boolean,
 *   help: boolean,
 *   androidRepo: string,
 *   pcRepo: string
 * }} 解析済みオプション
 */
export function parseArgs(argv) {
	const options = {
		since: null,
		marginDays: DEFAULT_MARGIN_DAYS,
		all: false,
		json: false,
		help: false,
		androidRepo: DEFAULT_ANDROID_REPO,
		pcRepo: DEFAULT_PC_REPO,
	};

	const readValue = (args, index, flag) => {
		if (index + 1 >= args.length) {
			throw new Error(`${flag} には値が必要です`);
		}
		return args[index + 1];
	};

	for (let i = 0; i < argv.length; i++) {
		const arg = argv[i];
		if (arg === '--help' || arg === '-h') {
			options.help = true;
		} else if (arg === '--all') {
			options.all = true;
		} else if (arg === '--json') {
			options.json = true;
		} else if (arg === '--since') {
			const val = readValue(argv, i, '--since');
			i++;
			if (!DATE_YYYY_MM_DD_REGEX.test(val) || Number.isNaN(Date.parse(`${val}T00:00:00Z`))) {
				throw new Error(`--since は YYYY-MM-DD 形式で指定してください: ${val}`);
			}
			options.since = val;
		} else if (arg === '--margin-days') {
			const val = readValue(argv, i, '--margin-days');
			i++;
			if (!/^\d+$/.test(val)) {
				throw new Error(`--margin-days は 0 以上の整数で指定してください: ${val}`);
			}
			options.marginDays = Number(val);
		} else if (arg === '--android-repo') {
			options.androidRepo = readValue(argv, i, '--android-repo');
			i++;
		} else if (arg === '--pc-repo') {
			options.pcRepo = readValue(argv, i, '--pc-repo');
			i++;
		} else {
			throw new Error(`不明なオプションです: ${arg}`);
		}
	}

	return options;
}

/**
 * ヘルプ文字列を返す。
 *
 * @returns {string} ヘルプ文言
 */
export function getHelpText() {
	return [
		'使い方: node .agents/skills/syncing-pc-issues/scripts/find_pc_issue_diffs.mjs [オプション]',
		'',
		'PC 側プラグイン（af_feedmod）のクローズ済み Issue から、',
		'tt-rss-android 側でまだ Issue 化されていない候補を二層差分で抽出します。',
		'',
		'オプション:',
		`  --since YYYY-MM-DD     軸 A / 軸 B の基準日を手動指定（既定: 自動ウォーターマーク / ${DEFAULT_FALLBACK_SINCE}）`,
		`  --margin-days N        自動ウォーターマークの安全マージン日数（既定: ${DEFAULT_MARGIN_DAYS}）`,
		'  --all                  期間絞り込みを行わず除外ラベル後の未参照 Issue 全件を表示',
		'  --json                 JSON 形式で出力',
		`  --android-repo OWNER/REPO  モバイル側リポジトリ（既定: ${DEFAULT_ANDROID_REPO}）`,
		`  --pc-repo OWNER/REPO       PC 側リポジトリ（既定: ${DEFAULT_PC_REPO}）`,
		'  -h, --help             このヘルプを表示',
	].join('\n');
}

/**
 * gh CLI を実行して JSON 出力をパースして返す。
 *
 * @param {string[]} args gh コマンド引数
 * @returns {any} パース済み JSON
 */
function runGhJson(args) {
	const stdout = execFileSync('gh', args, {
		encoding: 'utf8',
		maxBuffer: 32 * 1024 * 1024,
		stdio: ['ignore', 'pipe', 'pipe'],
	});
	return JSON.parse(stdout);
}

/**
 * 二層差分レポートオブジェクトを組み立てる（テスト・再利用可能な純粋関数）。
 *
 * @param {{
 *   androidIssues: Array<object>,
 *   afIssues: Array<object>,
 *   mergedPrs?: Array<object>,
 *   frontendCommits?: Array<{ path: string, commits: Array<object> }>,
 *   options?: { since?: string | null, marginDays?: number, all?: boolean, androidRepo?: string, pcRepo?: string }
 * }} params 入力データ
 * @returns {object} 差分レポート
 */
export function buildDiffReport({
	androidIssues,
	afIssues,
	mergedPrs = [],
	frontendCommits = [],
	options = {},
}) {
	const marginDays = options.marginDays ?? DEFAULT_MARGIN_DAYS;
	const all = Boolean(options.all);
	const androidRepo = options.androidRepo || DEFAULT_ANDROID_REPO;
	const pcRepo = options.pcRepo || DEFAULT_PC_REPO;

	const { trackedIssues, trackedPrs } = collectTrackedRefs(androidIssues);
	const autoSince = computeAutoSinceDate(afIssues, trackedIssues, marginDays, DEFAULT_FALLBACK_SINCE);
	const effectiveSince = options.since || autoSince;
	const axisBSince = options.since || DEFAULT_FALLBACK_SINCE;

	const linkedPrsByIssue = new Map();
	const changedFilesByIssue = new Map();
	const frontendCommitHitIssues = new Set();

	const addLinkedPr = (issueNum, prNum) => {
		if (!linkedPrsByIssue.has(issueNum)) {
			linkedPrsByIssue.set(issueNum, []);
		}
		const list = linkedPrsByIssue.get(issueNum);
		if (!list.includes(prNum)) {
			list.push(prNum);
			list.sort((a, b) => a - b);
		}
	};

	const addChangedFile = (issueNum, filePath) => {
		const norm = normalizeRepoPath(filePath);
		if (!norm) {
			return;
		}
		if (!changedFilesByIssue.has(issueNum)) {
			changedFilesByIssue.set(issueNum, new Set());
		}
		changedFilesByIssue.get(issueNum).add(norm);
	};

	// マージ済み PR から Issue 番号との紐づけ・変更ファイル一覧を集計する
	for (const pr of mergedPrs || []) {
		const prNum = Number(pr?.number);
		if (!Number.isInteger(prNum) || prNum <= 0) {
			continue;
		}
		const refIssues = extractIssueNumbersFromText(`${pr?.title || ''}\n${pr?.body || ''}`);
		const prFiles = Array.isArray(pr?.files)
			? pr.files.map((f) => (typeof f === 'string' ? f : f?.path)).filter(Boolean)
			: [];
		const mergedDate = String(pr?.mergedAt || '').slice(0, 10);
		const inAxisBWindow = all || !mergedDate || mergedDate >= axisBSince;

		for (const issueNum of refIssues) {
			if (issueNum === prNum) {
				continue;
			}
			addLinkedPr(issueNum, prNum);
			if (inAxisBWindow) {
				for (const f of prFiles) {
					addChangedFile(issueNum, f);
				}
			}
		}
	}

	// init.js / init.css のコミット履歴から直接参照されている Issue 番号を集計する
	for (const entry of frontendCommits || []) {
		const filePath = entry?.path;
		for (const commit of entry?.commits || []) {
			const commitDate = String(commit?.commit?.committer?.date || commit?.commit?.author?.date || '').slice(0, 10);
			if (!all && commitDate && commitDate < axisBSince) {
				continue;
			}
			const message = String(commit?.commit?.message || '');
			const refNums = extractIssueNumbersFromText(message);
			for (const num of refNums) {
				addChangedFile(num, filePath);
				frontendCommitHitIssues.add(num);
			}
		}
	}

	const unreferenced = filterUnreferencedIssues(
		afIssues,
		trackedIssues,
		trackedPrs,
		linkedPrsByIssue,
		DEFAULT_EXCLUDED_LABELS,
	);

	const candidates = [];
	for (const issue of unreferenced) {
		const num = Number(issue.number);
		const closedDate = String(issue.closedAt || '').slice(0, 10);
		const changedFiles = [...(changedFilesByIssue.get(num) || new Set())].sort();
		const linkedPrs = linkedPrsByIssue.get(num) || [];
		const labels = (issue.labels || []).map((l) => (typeof l === 'string' ? l : l?.name)).filter(Boolean);

		const hitAxisA = all || (closedDate && closedDate >= effectiveSince);
		const hitAxisB = frontendCommitHitIssues.has(num)
			|| changedFiles.some((f) => isClientImpactPath(f) || isPortedEnginePath(f));

		if (!hitAxisA && !hitAxisB) {
			continue;
		}

		const axes = [];
		if (hitAxisA) {
			axes.push(all ? 'ALL' : 'A');
		}
		if (hitAxisB) {
			axes.push('B');
		}

		candidates.push({
			number: num,
			title: issue.title || '',
			closedAt: issue.closedAt || '',
			closedDate,
			url: issue.url || `https://github.com/${pcRepo}/issues/${num}`,
			labels,
			linkedPrs,
			changedFiles,
			axes,
			priority: classifyCandidate({ changedFiles, labels, title: issue.title }),
		});
	}

	candidates.sort((a, b) => {
		const rankDiff = (PRIORITY_RANK[a.priority] ?? 9) - (PRIORITY_RANK[b.priority] ?? 9);
		if (rankDiff !== 0) {
			return rankDiff;
		}
		if (a.closedDate !== b.closedDate) {
			return b.closedDate.localeCompare(a.closedDate);
		}
		return b.number - a.number;
	});

	return {
		androidRepo,
		pcRepo,
		mode: all ? 'all' : (options.since ? 'since' : 'auto'),
		autoSince,
		effectiveSince,
		axisBSince,
		marginDays,
		trackedIssueCount: trackedIssues.size,
		trackedPrCount: trackedPrs.size,
		totalAfClosedFiltered: (afIssues || []).length,
		candidates,
	};
}

/**
 * 差分レポートを Markdown 形式で整形する。
 *
 * @param {object} report buildDiffReport の戻り値
 * @returns {string} Markdown 文字列
 */
export function formatMarkdownReport(report) {
	const lines = [
		'# PC 側 Issue 差分レポート',
		'',
		`- 対象: \`${report.pcRepo}\` → \`${report.androidRepo}\``,
		`- 抽出モード: \`${report.mode}\`（軸 A 基準日: \`${report.effectiveSince}\` / 自動算出値: \`${report.autoSince}\` / マージン: ${report.marginDays} 日 / 軸 B 基準日: \`${report.axisBSince}\`）`,
		`- 既 Issue 化済み参照: PC Issue ${report.trackedIssueCount} 件 / PC PR ${report.trackedPrCount} 件`,
		`- 除外ラベル適用後の PC クローズ済み母集団: ${report.totalAfClosedFiltered} 件`,
		`- 未参照候補: **${report.candidates.length} 件**`,
		'',
	];

	if (report.candidates.length === 0) {
		lines.push('未反映候補の Issue はありません。');
		return lines.join('\n');
	}

	lines.push('| 優先度 | 軸 | PC Issue | クローズ日 | 関連 PR | タイトル | 主な変更ファイル |');
	lines.push('| :--- | :--- | :--- | :--- | :--- | :--- | :--- |');

	for (const c of report.candidates) {
		const prsText = c.linkedPrs.length > 0 ? c.linkedPrs.map((n) => `#${n}`).join(', ') : '-';
		const keyFiles = c.changedFiles
			.filter((f) => isClientImpactPath(f) || isPortedEnginePath(f))
			.slice(0, 3);
		const displayFiles = keyFiles.length > 0 ? keyFiles : c.changedFiles.slice(0, 2);
		const filesText = displayFiles.length > 0 ? displayFiles.map((f) => `\`${f}\``).join(', ') : '-';
		const safeTitle = String(c.title).replace(/\|/g, '\\|');
		lines.push(`| **${c.priority}** | ${c.axes.join('+')} | [#${c.number}](${c.url}) | ${c.closedDate || '-'} | ${prsText} | ${safeTitle} | ${filesText} |`);
	}

	lines.push('');
	lines.push('> 優先度: `HIGH` = フロントエンド資産または移植済み専用エンジン変更あり / `CHECK` = 要内容確認 / `LOW` = 定義・テスト・文書・運用のみ');

	return lines.join('\n');
}

/**
 * CLI エントリポイント。
 */
function main() {
	const options = parseArgs(process.argv.slice(2));
	if (options.help) {
		console.log(getHelpText());
		return;
	}

	const androidIssues = runGhJson([
		'issue', 'list',
		'--repo', options.androidRepo,
		'--state', 'all',
		'--limit', '1000',
		'--json', 'number,state,title,body,comments,url',
	]);

	const labelFilter = DEFAULT_EXCLUDED_LABELS.map((l) => `-label:${l}`).join(' ');
	const afIssues = runGhJson([
		'issue', 'list',
		'--repo', options.pcRepo,
		'--state', 'closed',
		'--search', labelFilter,
		'--limit', '500',
		'--json', 'number,title,labels,closedAt,updatedAt,stateReason,url',
	]);

	const { trackedIssues } = collectTrackedRefs(androidIssues);
	const autoSince = computeAutoSinceDate(afIssues, trackedIssues, options.marginDays, DEFAULT_FALLBACK_SINCE);
	const effectiveSince = options.since || autoSince;
	const axisBSince = options.since || DEFAULT_FALLBACK_SINCE;

	// PR 検索の下限は軸 A と軸 B のうち早い日付を使用する
	const prSince = effectiveSince < axisBSince ? effectiveSince : axisBSince;
	const prSearchArgs = [
		'pr', 'list',
		'--repo', options.pcRepo,
		'--state', 'merged',
		'--limit', '100',
		'--json', 'number,title,body,mergedAt,files,url',
	];
	if (!options.all) {
		prSearchArgs.push('--search', `merged:>=${prSince}`);
	}
	const mergedPrs = runGhJson(prSearchArgs);

	const initJsCommits = runGhJson(['api', `repos/${options.pcRepo}/commits?path=init.js&per_page=100`]);
	const initCssCommits = runGhJson(['api', `repos/${options.pcRepo}/commits?path=init.css&per_page=100`]);

	const report = buildDiffReport({
		androidIssues,
		afIssues,
		mergedPrs,
		frontendCommits: [
			{ path: 'init.js', commits: initJsCommits },
			{ path: 'init.css', commits: initCssCommits },
		],
		options,
	});

	if (options.json) {
		console.log(JSON.stringify(report, null, 2));
	} else {
		console.log(formatMarkdownReport(report));
	}
}

const isDirectExecution = process.argv[1]
	&& path.resolve(process.argv[1]) === fileURLToPath(import.meta.url);

if (isDirectExecution) {
	try {
		main();
	} catch (err) {
		console.error(`エラー: ${err instanceof Error ? err.message : String(err)}`);
		process.exit(1);
	}
}
