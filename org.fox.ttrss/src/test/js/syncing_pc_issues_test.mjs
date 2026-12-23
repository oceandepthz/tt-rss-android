import assert from 'node:assert/strict';
import test from 'node:test';

import {
	buildDiffReport,
	classifyCandidate,
	collectTrackedRefs,
	computeAutoSinceDate,
	extractAfFeedmodRefs,
	extractIssueNumbersFromText,
	filterUnreferencedIssues,
	formatMarkdownReport,
	isClientImpactPath,
	isLowImpactOnlyPath,
	isPortedEnginePath,
	parseArgs,
} from '../../../../.agents/skills/syncing-pc-issues/scripts/find_pc_issue_diffs.mjs';

test('extractAfFeedmodRefs: Issue URL・PR URL を重複除去して抽出する', () => {
	const text = [
		'関連: https://github.com/oceandepthz/ttrss_plugin-af_feedmod/issues/2225',
		'PR: https://github.com/oceandepthz/ttrss_plugin-af_feedmod/pull/2227',
		'再掲: https://github.com/oceandepthz/ttrss_plugin-af_feedmod/issues/2225',
		'別件: https://github.com/oceandepthz/ttrss_plugin-af_feedmod/issues/1800',
		'他リポジトリ: https://github.com/oceandepthz/tt-rss-android/issues/57',
	].join('\n');

	const refs = extractAfFeedmodRefs(text);
	assert.deepEqual(refs, {
		issues: [1800, 2225],
		prs: [2227],
	});
});

test('collectTrackedRefs: body と comments の両方から参照を収集する', () => {
	const { trackedIssues, trackedPrs } = collectTrackedRefs([
		{
			number: 57,
			body: 'https://github.com/oceandepthz/ttrss_plugin-af_feedmod/issues/2225',
			comments: [
				{ body: 'https://github.com/oceandepthz/ttrss_plugin-af_feedmod/pull/2227' },
			],
		},
		{
			number: 58,
			body: 'https://github.com/oceandepthz/ttrss_plugin-af_feedmod/issues/2225',
			comments: [],
		},
	]);

	assert.deepEqual(trackedIssues.get(2225), [57, 58]);
	assert.deepEqual(trackedPrs.get(2227), [57]);
});

test('computeAutoSinceDate: 既参照 Issue の最新 closedAt からマージン日数を引いた日付を返す', () => {
	const afIssues = [
		{ number: 2225, closedAt: '2026-12-23T01:48:20Z' },
		{ number: 1800, closedAt: '2026-12-22T02:39:38Z' },
		// 未参照の新しい Issue はウォーターマーク計算に含めない
		{ number: 9999, closedAt: '2026-12-30T00:00:00Z' },
	];
	const trackedIssues = new Map([
		[2225, [57]],
		[1800, [53]],
	]);

	assert.equal(computeAutoSinceDate(afIssues, trackedIssues, 7), '2026-12-16');
	assert.equal(computeAutoSinceDate(afIssues, new Map(), 7, '2026-12-07'), '2026-12-07');
});

test('extractIssueNumbersFromText: #番号 および /issues/番号 を抽出する', () => {
	const nums = extractIssueNumbersFromText('Closes #2225 / fix: (#1799, #1802) see /issues/1800 and #1800');
	assert.deepEqual(nums, [1799, 1800, 1802, 2225]);
});

test('filterUnreferencedIssues: 既参照 Issue・PR 紐づき済み・除外ラベル・NOT_PLANNED を除外する', () => {
	const afIssues = [
		{ number: 100, labels: [], stateReason: 'COMPLETED' }, // 既参照 Issue
		{ number: 101, labels: [], stateReason: 'COMPLETED' }, // 既参照 PR 紐づき
		{ number: 102, labels: [{ name: 'no-change' }], stateReason: 'COMPLETED' }, // 除外ラベル
		{ number: 103, labels: [], stateReason: 'NOT_PLANNED' }, // NOT_PLANNED
		{ number: 104, labels: [{ name: 'bug' }], stateReason: 'COMPLETED' }, // 残る
	];
	const trackedIssues = new Map([[100, [10]]]);
	const trackedPrs = new Map([[501, [11]]]);
	const linkedPrsByIssue = new Map([[101, [501]]]);

	const result = filterUnreferencedIssues(afIssues, trackedIssues, trackedPrs, linkedPrsByIssue);
	assert.deepEqual(result.map((i) => i.number), [104]);
});

test('パス判定と classifyCandidate: HIGH / LOW / CHECK を正しく分類する', () => {
	assert.equal(isClientImpactPath('init.js'), true);
	assert.equal(isClientImpactPath('./init.css'), true);
	assert.equal(isClientImpactPath('highlight/highlight.min.js'), true);
	assert.equal(isClientImpactPath('classes/ArticleFetcher.php'), false);

	assert.equal(isPortedEnginePath('classes/ImageProxyHandler.php'), true);
	assert.equal(isPortedEnginePath('classes/ShogakukanContent.php'), true);
	assert.equal(isPortedEnginePath('classes/QiitaCodeNormalizer.php'), true);
	assert.equal(isPortedEnginePath('classes/SomeOtherHandler.php'), false);

	assert.equal(isLowImpactOnlyPath('tests/Unit/FooTest.php'), true);
	assert.equal(isLowImpactOnlyPath('af_feedmod.json'), true);
	assert.equal(isLowImpactOnlyPath('docs/adr/0016-test.md'), true);
	assert.equal(isLowImpactOnlyPath('classes/SomeOtherHandler.php'), false);

	assert.equal(classifyCandidate({ changedFiles: ['init.js', 'tests/foo.mjs'] }), 'HIGH');
	assert.equal(classifyCandidate({ changedFiles: ['classes/ImageProxyHandler.php'] }), 'HIGH');
	assert.equal(classifyCandidate({ changedFiles: ['tests/Unit/FooTest.php', 'README.md'] }), 'LOW');
	assert.equal(classifyCandidate({ changedFiles: ['classes/ArticleFetcher.php'] }), 'CHECK');
	assert.equal(classifyCandidate({ changedFiles: [] }), 'CHECK');
});

test('buildDiffReport: 軸 A / 軸 B の和集合抽出と優先度ソートを行う', () => {
	const report = buildDiffReport({
		androidIssues: [
			{
				number: 57,
				body: 'https://github.com/oceandepthz/ttrss_plugin-af_feedmod/issues/2225',
				comments: [],
			},
		],
		afIssues: [
			{ number: 2225, title: '既対応', closedAt: '2026-12-23T01:00:00Z', labels: [], stateReason: 'COMPLETED' },
			{ number: 2230, title: '新機能フロント', closedAt: '2026-12-20T00:00:00Z', labels: [], stateReason: 'COMPLETED' },
			{ number: 2229, title: '運用のみ', closedAt: '2026-12-22T00:00:00Z', labels: [], stateReason: 'COMPLETED' },
			{ number: 1500, title: '古いフロント修正', closedAt: '2026-12-08T00:00:00Z', labels: [], stateReason: 'COMPLETED' },
			{ number: 1400, title: '古い無関係修正', closedAt: '2026-11-20T00:00:00Z', labels: [], stateReason: 'COMPLETED' },
		],
		mergedPrs: [
			{
				number: 2300,
				title: 'feat: 新機能 (#2230)',
				body: 'Closes #2230',
				mergedAt: '2026-12-20T00:00:00Z',
				files: [{ path: 'init.css' }, { path: 'tests/Unit/FooTest.php' }],
			},
			{
				number: 2301,
				title: 'chore: 運用 (#2229)',
				body: '',
				mergedAt: '2026-12-22T00:00:00Z',
				files: [{ path: 'docs/memo.md' }],
			},
		],
		frontendCommits: [
			{
				path: 'init.js',
				commits: [
					{
						commit: {
							committer: { date: '2026-12-08T00:00:00Z' },
							message: 'fix: 古いフロント修正 (#1500)',
						},
					},
				],
			},
		],
		options: { marginDays: 7 },
	});

	assert.equal(report.autoSince, '2026-12-16');
	assert.deepEqual(
		report.candidates.map((c) => ({ number: c.number, priority: c.priority, axes: c.axes })),
		[
			{ number: 2230, priority: 'HIGH', axes: ['A', 'B'] },
			{ number: 1500, priority: 'HIGH', axes: ['B'] },
			{ number: 2229, priority: 'LOW', axes: ['A'] },
		],
	);

	const md = formatMarkdownReport(report);
	assert.match(md, /#2230/);
	assert.match(md, /HIGH/);
});

test('parseArgs: 各種オプション解析と不正入力エラー', () => {
	assert.deepEqual(parseArgs([]), {
		since: null,
		marginDays: 7,
		all: false,
		json: false,
		help: false,
		androidRepo: 'oceandepthz/tt-rss-android',
		pcRepo: 'oceandepthz/ttrss_plugin-af_feedmod',
	});

	assert.deepEqual(parseArgs(['--since', '2026-12-10', '--margin-days', '14', '--all', '--json', '--help']), {
		since: '2026-12-10',
		marginDays: 14,
		all: true,
		json: true,
		help: true,
		androidRepo: 'oceandepthz/tt-rss-android',
		pcRepo: 'oceandepthz/ttrss_plugin-af_feedmod',
	});

	assert.throws(() => parseArgs(['--since', '2026/12/10']), /YYYY-MM-DD/);
	assert.throws(() => parseArgs(['--margin-days', '-1']), /0 以上の整数/);
	assert.throws(() => parseArgs(['--unknown']), /不明なオプション/);
});
