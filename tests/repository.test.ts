import assert from 'node:assert/strict';
import test from 'node:test';
import { DatabaseSync } from 'node:sqlite';

import {
  addDaysToDateKey,
  adjustDailyOnly,
  confirmFusedCount,
  createSession,
  createTasbih,
  deleteTasbih,
  endSession,
  getDailyCount,
  getDailyTotalsByTasbih,
  getSetting,
  getStreakDays,
  getTotalForDate,
  initializeDatabase,
  listSessions,
  listTasbihs,
  localDateKey,
  recordCount,
  resetDailyCount,
  saveTemplate,
  setSetting,
  type SqliteLike,
} from '../src/db/repository';

class NodeSqliteAdapter implements SqliteLike {
  private db = new DatabaseSync(':memory:');

  async execAsync(source: string): Promise<void> {
    this.db.exec(source);
  }

  async runAsync(
    source: string,
    ...params: any[]
  ): Promise<{ changes: number; lastInsertRowId: number }> {
    const stmt = this.db.prepare(source);
    const info = stmt.run(...params);
    return {
      changes: Number(info.changes ?? 0),
      lastInsertRowId: Number(info.lastInsertRowid ?? 0),
    };
  }

  async getAllAsync<T>(source: string, ...params: any[]): Promise<T[]> {
    const stmt = this.db.prepare(source);
    return stmt.all(...params) as unknown as T[];
  }

  async getFirstAsync<T>(source: string, ...params: any[]): Promise<T | null> {
    const stmt = this.db.prepare(source);
    const row = stmt.get(...params);
    return (row as unknown as T) ?? null;
  }

  async withTransactionAsync(task: () => Promise<void>): Promise<void> {
    this.db.exec('BEGIN');
    try {
      await task();
      this.db.exec('COMMIT');
    } catch (err) {
      this.db.exec('ROLLBACK');
      throw err;
    }
  }
}

test('initializeDatabase seeds 5 starter tasbihs exactly once', async () => {
  const db = new NodeSqliteAdapter();
  await initializeDatabase(db);
  const first = await listTasbihs(db);
  assert.equal(first.length, 5);
  assert.deepEqual(
    first.map((t) => t.id),
    ['subhanallah', 'alhamdulillah', 'allahuakbar', 'astaghfirullah', 'subhanallahi-wa-bihamdihi']
  );
  assert.equal(first[0].targetCount, 33);
  assert.equal(first[3].targetCount, 100);
  assert.equal(first[0].templateJson, null);

  // Idempotent; deleting one starter does not re-seed it.
  await deleteTasbih(db, 'astaghfirullah');
  await initializeDatabase(db);
  const second = await listTasbihs(db);
  assert.equal(second.length, 4);
});

test('recordCount atomically updates daily_counts and sessions rollups', async () => {
  const db = new NodeSqliteAdapter();
  await initializeDatabase(db);
  await createSession(db, { id: 's1', tasbihId: 'subhanallah', mode: 'auto', startedAt: 1000 });
  const dateKey = '2026-12-25';

  const r1 = await recordCount(db, {
    sessionId: 's1',
    tasbihId: 'subhanallah',
    dateKey,
    source: 'audio',
    delta: 1,
  });
  assert.equal(r1.dailyCount, 1);
  assert.equal(r1.sessionTotal, 1);

  await recordCount(db, {
    sessionId: 's1',
    tasbihId: 'subhanallah',
    dateKey,
    source: 'lip',
    delta: 1,
  });
  await recordCount(db, {
    sessionId: 's1',
    tasbihId: 'subhanallah',
    dateKey,
    source: 'audio+lip',
    delta: 1,
  });
  await recordCount(db, {
    sessionId: 's1',
    tasbihId: 'subhanallah',
    dateKey,
    source: 'manual',
    delta: 1,
  });

  assert.equal(await getDailyCount(db, 'subhanallah', dateKey), 4);
  const sessions = await listSessions(db);
  assert.equal(sessions.length, 1);
  assert.equal(sessions[0].totalCount, 4);
  assert.equal(sessions[0].audioCount, 1);
  assert.equal(sessions[0].lipCount, 1);
  assert.equal(sessions[0].fusedCount, 1);
  assert.equal(sessions[0].manualAdjust, 1);

  await endSession(db, 's1', 9000);
  const ended = await listSessions(db);
  assert.equal(ended[0].endedAt, 9000);
});

test('undo never goes below zero and other days/sessions accumulate', async () => {
  const db = new NodeSqliteAdapter();
  await initializeDatabase(db);
  await createSession(db, { id: 's1', tasbihId: 'subhanallah', mode: 'auto' });
  await recordCount(db, { sessionId: 's1', tasbihId: 'subhanallah', dateKey: '2026-12-24', source: 'audio', delta: 1 });
  await recordCount(db, { sessionId: 's1', tasbihId: 'subhanallah', dateKey: '2026-12-25', source: 'audio', delta: 1 });
  await recordCount(db, { sessionId: 's1', tasbihId: 'subhanallah', dateKey: '2026-12-25', source: 'audio', delta: 1 });

  const down = await recordCount(db, {
    sessionId: 's1',
    tasbihId: 'subhanallah',
    dateKey: '2026-12-25',
    source: 'manual',
    delta: -1,
  });
  assert.equal(down.dailyCount, 1);
  assert.equal(down.sessionTotal, 2);

  await recordCount(db, {
    sessionId: 's1',
    tasbihId: 'subhanallah',
    dateKey: '2026-12-25',
    source: 'manual',
    delta: -1,
  });
  const floored = await recordCount(db, {
    sessionId: 's1',
    tasbihId: 'subhanallah',
    dateKey: '2026-12-25',
    source: 'manual',
    delta: -1,
  });
  assert.equal(floored.dailyCount, 0);
  assert.equal(floored.sessionTotal, 0);

  assert.equal(await getTotalForDate(db, '2026-12-24'), 1);
  const map = await getDailyTotalsByTasbih(db, '2026-12-24');
  assert.equal(map.subhanallah, 1);
});

test('adjustDailyOnly and resetDailyCount work while paused', async () => {
  const db = new NodeSqliteAdapter();
  await initializeDatabase(db);
  const key = '2026-12-25';
  assert.equal(await adjustDailyOnly(db, 'alhamdulillah', 3, key), 3);
  assert.equal(await adjustDailyOnly(db, 'alhamdulillah', -1, key), 2);
  await resetDailyCount(db, 'alhamdulillah', key);
  assert.equal(await getDailyCount(db, 'alhamdulillah', key), 0);
});

test('confirmFusedCount shifts modality column without changing total', async () => {
  const db = new NodeSqliteAdapter();
  await initializeDatabase(db);
  await createSession(db, { id: 's1', tasbihId: 'subhanallah', mode: 'auto' });
  await recordCount(db, {
    sessionId: 's1',
    tasbihId: 'subhanallah',
    dateKey: '2026-12-25',
    source: 'audio',
    delta: 1,
  });
  await confirmFusedCount(db, 's1', 'audio');
  const [session] = await listSessions(db);
  assert.equal(session.totalCount, 1);
  assert.equal(session.audioCount, 0);
  assert.equal(session.fusedCount, 1);
});

test('streak counts consecutive active days (including yesterday if today is empty)', async () => {
  const db = new NodeSqliteAdapter();
  await initializeDatabase(db);
  await createSession(db, { id: 's1', tasbihId: 'subhanallah', mode: 'auto' });
  const today = '2026-12-25';
  for (const offset of [0, -1, -2, -4]) {
    const key = addDaysToDateKey(today, offset);
    await recordCount(db, {
      sessionId: 's1',
      tasbihId: 'subhanallah',
      dateKey: key,
      source: 'audio',
      delta: 1,
    });
  }
  assert.equal(await getStreakDays(db, today), 3);
  assert.equal(await getStreakDays(db, '2026-12-26'), 3); // today empty, yesterday active
  assert.equal(await getStreakDays(db, '2026-12-28'), 0);
});

test('settings and template persistence round-trip', async () => {
  const db = new NodeSqliteAdapter();
  await initializeDatabase(db);
  await setSetting(db, 'feedbackType', 'voice');
  await setSetting(db, 'feedbackType', 'chime');
  assert.equal(await getSetting(db, 'feedbackType'), 'chime');
  assert.equal(await getSetting(db, 'missing'), null);

  const custom = await createTasbih(db, {
    name: 'Custom Dhikr',
    arabicLabel: 'ذِكْر',
    targetCount: null,
  });
  assert.equal(custom.name, 'Custom Dhikr');
  assert.equal(custom.targetCount, null);
  await saveTemplate(db, custom.id, '{"version":1}', 12345);
  const all = await listTasbihs(db);
  const row = all.find((t) => t.id === custom.id);
  assert.equal(row?.templateJson, '{"version":1}');
  assert.equal(row?.enrolledAt, 12345);
});

test('localDateKey formats local YYYY-MM-DD', () => {
  const d = new Date(2026, 0, 5, 23, 59);
  assert.equal(localDateKey(d), '2026-01-05');
});
