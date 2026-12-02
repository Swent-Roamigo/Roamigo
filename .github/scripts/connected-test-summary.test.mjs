// AI assistance was used for implementation support.
import assert from 'node:assert/strict';
import { execFile } from 'node:child_process';
import { mkdirSync, mkdtempSync, readFileSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { dirname, join } from 'node:path';
import { test } from 'node:test';
import { fileURLToPath } from 'node:url';
import { promisify } from 'node:util';

const run = promisify(execFile);

const script = fileURLToPath(new URL('./connected-test-summary.py', import.meta.url));

function fixture(t) {
  const dir = mkdtempSync(join(tmpdir(), 'connected-test-summary-'));
  t.after(() => rmSync(dir, { recursive: true, force: true }));
  const reports = join(dir, 'connected');
  const snapshot = join(dir, 'first-attempt.md');
  const summary = join(dir, 'summary.md');

  return {
    report(path, xml) {
      const file = join(reports, path);
      mkdirSync(dirname(file), { recursive: true });
      writeFileSync(file, xml);
    },
    async capture() {
      const { stdout } = await run('python3', [script, 'capture', reports]);
      writeFileSync(snapshot, stdout);
    },
    async render(first, retry) {
      await run('python3', [script, 'render', '0', first, retry, snapshot], {
        env: { ...process.env, GITHUB_STEP_SUMMARY: summary },
      });
      return readFileSync(summary, 'utf8');
    },
  };
}

test('reports a clean first attempt and no retry', async (t) => {
  const summary = await fixture(t).render('success', 'skipped');
  assert.match(summary, /^### Connected tests — Shard 0/m);
  assert.match(summary, /\| First attempt \| Passed \|\n\| Retry \| Not required \|/);
  assert.match(summary, /Passed on the first attempt\./);
  assert.doesNotMatch(summary, /Diagnostics/);
});

test('keeps the failed first outcome visible after a successful retry', async (t) => {
  const summary = await fixture(t).render('failure', 'success');
  assert.match(summary, /\| First attempt \| Failed \|\n\| Retry \| Passed \|/);
  assert.match(summary, /Passed after retry\. The first attempt failed\./);
  assert.doesNotMatch(summary, /flaky/i);
});

test('reports both attempts failing', async (t) => {
  const summary = await fixture(t).render('failure', 'failure');
  assert.match(summary, /\| First attempt \| Failed \|\n\| Retry \| Failed \|/);
  assert.match(summary, /Failed both attempts\./);
});

test('reports setup failure when neither attempt ran', async (t) => {
  for (const outcome of ['', 'skipped']) {
    const summary = await fixture(t).render(outcome, outcome);
    assert.match(summary, /\| First attempt \| Not executed \|\n\| Retry \| Not executed \|/);
    assert.match(summary, /Tests were not executed\. Check the shard setup steps/);
  }
});

test('reports an interrupted first attempt followed by a skipped retry', async (t) => {
  const summary = await fixture(t).render('cancelled', 'skipped');
  assert.match(summary, /\| First attempt \| Interrupted \|\n\| Retry \| Not executed \|/);
  assert.match(summary, /The first attempt was interrupted\./);
});

test('distinguishes a skipped retry from an interrupted retry', async (t) => {
  const skipped = await fixture(t).render('failure', 'skipped');
  assert.match(skipped, /\| Retry \| Not executed \|/);
  assert.match(skipped, /required retry was not executed/);
  const cancelled = await fixture(t).render('failure', 'cancelled');
  assert.match(cancelled, /\| Retry \| Interrupted \|/);
  assert.match(cancelled, /required retry was interrupted/);
});

test('captures sorted unique failures and errors across reports before retry overwrites them', async (t) => {
  const files = fixture(t);
  const firstReport = 'debug/TEST-device-app.xml';
  const secondReport = 'debug/another-device/TEST-device-app.xml';
  const malformedReport = 'debug/TEST-malformed.xml';
  files.report(firstReport, `<testsuites><testsuite>
    <testcase classname="example.ZTest" name="fails"><failure>internal stack trace</failure></testcase>
    <testcase classname="example.ATest" name="passes"/>
  </testsuite></testsuites>`);
  files.report(secondReport, `<testsuite>
    <testcase classname="example.ATest" name="errors"><error/></testcase>
    <testcase classname="example.ZTest" name="fails"><failure/></testcase>
  </testsuite>`);
  files.report(malformedReport, '<testsuite>');
  await files.capture();
  files.report(firstReport, `<testsuite>
    <testcase classname="example.RetryTest" name="replacementFailure"><failure/></testcase>
  </testsuite>`);
  files.report(secondReport, '<testsuite/>');
  files.report(malformedReport, '<testsuite/>');

  const summary = await files.render('failure', 'success');
  assert.deepEqual(summary.split('\n').filter((line) => line.startsWith('- ')), [
    '- example.ATest.errors',
    '- example.ZTest.fails',
  ]);
  assert.doesNotMatch(summary, /replacementFailure|passes|internal stack trace/);
});

test('displays the first 20 sorted failures and counts the three remaining', async (t) => {
  const files = fixture(t);
  const methods = Array.from({ length: 23 }, (_, index) => `fails${String(index + 1).padStart(2, '0')}`);
  const cases = methods.toReversed().map(
    (name) => `<testcase classname="example.Test" name="${name}"><failure/></testcase>`,
  );
  files.report('debug/TEST-device-app.xml', `<testsuite>${cases.join('\n')}</testsuite>`);
  await files.capture();

  const summary = await files.render('failure', 'failure');
  assert.deepEqual(summary.split('\n').filter((line) => line.startsWith('- ')), [
    ...methods.slice(0, 20).map((name) => `- example.Test.${name}`),
    '- 3 more. See the diagnostic reports for the full list.',
  ]);
});

test('points to diagnostics when reports are missing, empty, or malformed', async (t) => {
  const files = fixture(t);
  await files.capture();
  files.report('TEST-empty.xml', '');
  files.report('TEST-malformed.xml', '<testsuite>');
  files.report('TEST-unknown-encoding.xml', '<?xml version="1.0" encoding="made-up"?><testsuite/>');
  await files.capture();
  const summary = await files.render('failure', 'failure');
  assert.match(summary, /No failing Android instrumentation test names could be extracted/);
  assert.match(summary, /including in backend tests on shard 0/);
  assert.match(summary, /connected-test-results-and-firebase-logs-0-first-attempt/);
});

test('escapes report-derived Markdown, HTML, and line breaks', async (t) => {
  const files = fixture(t);
  files.report('TEST-device-app.xml', `<testsuites><testsuite>
    <testcase classname="example.Test" name="test_[x](u)|&#96;&lt;b&gt;&amp;&#10;#"><failure/></testcase>
  </testsuite></testsuites>`);
  await files.capture();
  assert.match(
    await files.render('failure', 'success'),
    /^- example\.Test\.test&#95;&#91;x&#93;&#40;u&#41;&#124;&#96;&#60;b&#62;&#38;&#10;&#35;$/m,
  );
});
