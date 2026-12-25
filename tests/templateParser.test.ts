import assert from 'node:assert/strict';
import { test } from 'node:test';

import { parseTemplate } from '../src/services/templateParser';

const base = {
  version: 1 as const,
  extractorId: 'oww_v1' as const,
  durationMs: 1200,
  audioFrameMs: 80,
  lipFrameMs: 40,
  audioDim: 96,
  lipDim: 24,
  audioWeights: [1],
  lipWeights: [1],
  audioThresholdBal: 0.24,
  lipThresholdBal: 0.2,
  lipMeanMotion: 0.04,
  selfDistanceAudio: 0.08,
  selfDistanceLip: 0.07,
  sampleCountAudio: 0,
  sampleCountLip: 0,
  audioDistMean: 0,
  audioDistStd: 0,
  lipDistMean: 0,
  lipDistStd: 0,
  autoLearned: true,
  audioDurationMs: 1200,
  lipDurationMs: 1200,
};

test('parseTemplate accepts audio-only partial auto-learned templates', () => {
  const json = JSON.stringify({
    ...base,
    audioTemplate: [[0.1, 0.2]],
    lipTemplate: [],
    sampleCountAudio: 12,
    sampleCountLip: 0,
  });
  const parsed = parseTemplate(json);
  assert.ok(parsed);
  assert.equal(parsed.audioTemplate.length, 1);
  assert.equal(parsed.lipTemplate.length, 0);
  assert.equal(parsed.sampleCountAudio, 12);
  assert.equal(parsed.autoLearned, true);
});

test('parseTemplate accepts lip-only partial auto-learned templates', () => {
  const json = JSON.stringify({
    ...base,
    audioTemplate: [],
    lipTemplate: [[0.1, 0.2]],
    sampleCountAudio: 0,
    sampleCountLip: 8,
  });
  const parsed = parseTemplate(json);
  assert.ok(parsed);
  assert.equal(parsed.audioTemplate.length, 0);
  assert.equal(parsed.lipTemplate.length, 1);
  assert.equal(parsed.sampleCountLip, 8);
});

test('parseTemplate rejects empty or malformed templates', () => {
  assert.equal(parseTemplate(null), null);
  assert.equal(parseTemplate('not json'), null);
  assert.equal(
    parseTemplate(JSON.stringify({ ...base, audioTemplate: [], lipTemplate: [] })),
    null
  );
  assert.equal(
    parseTemplate(JSON.stringify({ ...base, version: 2, audioTemplate: [[1]] })),
    null
  );
});
