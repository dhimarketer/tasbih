import assert from 'node:assert/strict';
import test from 'node:test';

import {
  formatMilestoneSpeech,
  nextMilestoneHint,
  shouldTriggerMilestone,
} from '../src/services/milestones';

test('every 33 interval announces multiples of 33 plus target', () => {
  assert.equal(shouldTriggerMilestone(32, 33, '33').announce, false);
  assert.equal(shouldTriggerMilestone(33, 33, '33').announce, true);
  assert.equal(shouldTriggerMilestone(33, null, '33').kind, 'interval');
  assert.equal(shouldTriggerMilestone(66, 100, '33').announce, true);
  assert.equal(shouldTriggerMilestone(34, 100, '33').announce, false);
  const target = shouldTriggerMilestone(100, 100, '33');
  assert.equal(target.announce, true);
  assert.equal(target.kind, 'target');
});

test('every 100 interval announces multiples of 100 plus target', () => {
  assert.equal(shouldTriggerMilestone(33, 33, '100').announce, true);
  assert.equal(shouldTriggerMilestone(33, 33, '100').kind, 'target');
  assert.equal(shouldTriggerMilestone(100, 33, '100').announce, true);
  assert.equal(shouldTriggerMilestone(100, 33, '100').kind, 'interval');
  assert.equal(shouldTriggerMilestone(100, 100, '100').announce, true);
  assert.equal(shouldTriggerMilestone(100, null, '100').kind, 'interval');
});

test('target only and off modes behave correctly', () => {
  assert.equal(shouldTriggerMilestone(33, 33, 'target_only').announce, true);
  assert.equal(shouldTriggerMilestone(33, 33, 'target_only').kind, 'target');
  assert.equal(shouldTriggerMilestone(33, 100, 'target_only').announce, false);
  assert.equal(shouldTriggerMilestone(100, null, 'target_only').announce, false);
  assert.equal(shouldTriggerMilestone(33, 33, 'off').announce, false);
  assert.equal(shouldTriggerMilestone(0, 33, '33').announce, false);
});

test('speech formatting and next milestone hint', () => {
  assert.equal(formatMilestoneSpeech(33, 33, 'target'), '33, target complete');
  assert.equal(formatMilestoneSpeech(66, 100, 'interval'), '66');
  assert.equal(nextMilestoneHint(30, 33, '33'), 33);
  assert.equal(nextMilestoneHint(33, 100, '33'), 66);
  assert.equal(nextMilestoneHint(90, 100, '33'), 99);
  assert.equal(nextMilestoneHint(50, 100, '100'), 100);
  assert.equal(nextMilestoneHint(100, 100, '100'), 200);
  assert.equal(nextMilestoneHint(10, 33, 'target_only'), 33);
  assert.equal(nextMilestoneHint(33, 33, 'target_only'), null);
  assert.equal(nextMilestoneHint(10, 33, 'off'), null);
});
