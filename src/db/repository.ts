import { SCHEMA_SQL, STARTER_TASBIHS } from './schema';

export type SensitivityPreset = 'strict' | 'balanced' | 'relaxed';
export type DetectorMode = 'auto' | 'mic' | 'lip';
export type CountSourceDb = 'audio' | 'lip' | 'audio+lip' | 'manual';

export interface SqliteLike {
  execAsync(source: string): Promise<void>;
  runAsync(source: string, ...params: any[]): Promise<{ changes: number; lastInsertRowId: number }>;
  getAllAsync<T>(source: string, ...params: any[]): Promise<T[]>;
  getFirstAsync<T>(source: string, ...params: any[]): Promise<T | null>;
  withTransactionAsync(task: () => Promise<void>): Promise<void>;
}

export interface TasbihRow {
  id: string;
  name: string;
  arabicLabel: string | null;
  targetCount: number | null;
  sensitivity: SensitivityPreset;
  templateJson: string | null;
  enrolledAt: number | null;
  sortOrder: number;
  createdAt: number;
  updatedAt: number;
}

export interface SessionRow {
  id: string;
  tasbihId: string;
  startedAt: number;
  endedAt: number | null;
  totalCount: number;
  audioCount: number;
  lipCount: number;
  fusedCount: number;
  manualAdjust: number;
  mode: DetectorMode;
}

export interface CreateTasbihInput {
  id?: string;
  name: string;
  arabicLabel?: string | null;
  targetCount?: number | null;
  sensitivity?: SensitivityPreset;
}

export interface UpdateTasbihPatch {
  name?: string;
  arabicLabel?: string | null;
  targetCount?: number | null;
  sensitivity?: SensitivityPreset;
}

const TASBIH_COLUMNS = `
  id, name, arabic_label AS arabicLabel, target_count AS targetCount,
  sensitivity, template_json AS templateJson, enrolled_at AS enrolledAt,
  sort_order AS sortOrder, created_at AS createdAt, updated_at AS updatedAt
`;

const SESSION_COLUMNS = `
  id, tasbih_id AS tasbihId, started_at AS startedAt, ended_at AS endedAt,
  total_count AS totalCount, audio_count AS audioCount, lip_count AS lipCount,
  fused_count AS fusedCount, manual_adjust AS manualAdjust, mode
`;

function pad2(n: number): string {
  return n < 10 ? `0${n}` : `${n}`;
}

/** Local calendar date as YYYY-MM-DD. */
export function localDateKey(date: Date = new Date()): string {
  return `${date.getFullYear()}-${pad2(date.getMonth() + 1)}-${pad2(date.getDate())}`;
}

export function addDaysToDateKey(dateKey: string, days: number): string {
  const [y, m, d] = dateKey.split('-').map((v) => parseInt(v, 10));
  const dt = new Date(Date.UTC(y, m - 1, d));
  dt.setUTCDate(dt.getUTCDate() + days);
  return `${dt.getUTCFullYear()}-${pad2(dt.getUTCMonth() + 1)}-${pad2(dt.getUTCDate())}`;
}

export async function initializeDatabase(db: SqliteLike): Promise<void> {
  await db.execAsync('PRAGMA foreign_keys = ON;');
  await db.execAsync(SCHEMA_SQL);

  const seeded = await db.getFirstAsync<{ value: string }>(
    "SELECT value FROM schema_meta WHERE key = 'seeded_v1'"
  );
  if (seeded?.value === '1') return;

  const now = Date.now();
  await db.withTransactionAsync(async () => {
    for (const starter of STARTER_TASBIHS) {
      await db.runAsync(
        `INSERT OR IGNORE INTO tasbihs
          (id, name, arabic_label, target_count, sensitivity, template_json, enrolled_at, sort_order, created_at, updated_at)
         VALUES (?, ?, ?, ?, 'balanced', NULL, NULL, ?, ?, ?)`,
        starter.id,
        starter.name,
        starter.arabicLabel,
        starter.targetCount,
        starter.sortOrder,
        now,
        now
      );
    }
    await db.runAsync(
      "INSERT INTO schema_meta (key, value) VALUES ('seeded_v1', '1') ON CONFLICT(key) DO UPDATE SET value = '1'"
    );
  });
}

export async function listTasbihs(db: SqliteLike): Promise<TasbihRow[]> {
  return db.getAllAsync<TasbihRow>(
    `SELECT ${TASBIH_COLUMNS} FROM tasbihs ORDER BY sort_order ASC, created_at ASC`
  );
}

export async function getTasbih(db: SqliteLike, id: string): Promise<TasbihRow | null> {
  return db.getFirstAsync<TasbihRow>(
    `SELECT ${TASBIH_COLUMNS} FROM tasbihs WHERE id = ?`,
    id
  );
}

export async function createTasbih(
  db: SqliteLike,
  input: CreateTasbihInput
): Promise<TasbihRow> {
  const now = Date.now();
  const id =
    input.id ?? `tasbih-${now.toString(36)}-${Math.random().toString(36).slice(2, 7)}`;
  const nextOrderRow = await db.getFirstAsync<{ nextOrder: number | null }>(
    'SELECT MAX(sort_order) + 1 AS nextOrder FROM tasbihs'
  );
  const sortOrder = nextOrderRow?.nextOrder ?? 0;
  await db.runAsync(
    `INSERT INTO tasbihs
      (id, name, arabic_label, target_count, sensitivity, template_json, enrolled_at, sort_order, created_at, updated_at)
     VALUES (?, ?, ?, ?, ?, NULL, NULL, ?, ?, ?)`,
    id,
    input.name.trim(),
    input.arabicLabel?.trim() || null,
    input.targetCount ?? null,
    input.sensitivity ?? 'balanced',
    sortOrder,
    now,
    now
  );
  const row = await getTasbih(db, id);
  if (!row) throw new Error('Failed to create tasbih');
  return row;
}

export async function updateTasbih(
  db: SqliteLike,
  id: string,
  patch: UpdateTasbihPatch
): Promise<void> {
  const sets: string[] = [];
  const params: any[] = [];
  if (patch.name !== undefined) {
    sets.push('name = ?');
    params.push(patch.name.trim());
  }
  if (patch.arabicLabel !== undefined) {
    sets.push('arabic_label = ?');
    params.push(patch.arabicLabel?.trim() || null);
  }
  if (patch.targetCount !== undefined) {
    sets.push('target_count = ?');
    params.push(patch.targetCount);
  }
  if (patch.sensitivity !== undefined) {
    sets.push('sensitivity = ?');
    params.push(patch.sensitivity);
  }
  if (sets.length === 0) return;
  sets.push('updated_at = ?');
  params.push(Date.now());
  params.push(id);
  await db.runAsync(`UPDATE tasbihs SET ${sets.join(', ')} WHERE id = ?`, ...params);
}

export async function saveTemplate(
  db: SqliteLike,
  id: string,
  templateJson: string,
  enrolledAt: number = Date.now()
): Promise<void> {
  await db.runAsync(
    'UPDATE tasbihs SET template_json = ?, enrolled_at = ?, updated_at = ? WHERE id = ?',
    templateJson,
    enrolledAt,
    Date.now(),
    id
  );
}

/**
 * Save an automatically learned/refined template without changing enrolled_at
 * (keeps the distinction between optional guided calibration and auto-learning).
 */
export async function saveLearnedTemplate(
  db: SqliteLike,
  id: string,
  templateJson: string
): Promise<void> {
  await db.runAsync(
    'UPDATE tasbihs SET template_json = ?, updated_at = ? WHERE id = ?',
    templateJson,
    Date.now(),
    id
  );
}

/** Clear a learned/calibrated pattern so the tasbih starts learning fresh. */
export async function clearTemplate(db: SqliteLike, id: string): Promise<void> {
  await db.runAsync(
    'UPDATE tasbihs SET template_json = NULL, enrolled_at = NULL, updated_at = ? WHERE id = ?',
    Date.now(),
    id
  );
}

export async function deleteTasbih(db: SqliteLike, id: string): Promise<void> {
  await db.withTransactionAsync(async () => {
    await db.runAsync('DELETE FROM daily_counts WHERE tasbih_id = ?', id);
    await db.runAsync('DELETE FROM sessions WHERE tasbih_id = ?', id);
    await db.runAsync('DELETE FROM tasbihs WHERE id = ?', id);
  });
}

export async function getDailyCount(
  db: SqliteLike,
  tasbihId: string,
  dateKey: string = localDateKey()
): Promise<number> {
  const row = await db.getFirstAsync<{ count: number }>(
    'SELECT count FROM daily_counts WHERE date_key = ? AND tasbih_id = ?',
    dateKey,
    tasbihId
  );
  return row?.count ?? 0;
}

export async function getDailyTotalsByTasbih(
  db: SqliteLike,
  dateKey: string = localDateKey()
): Promise<Record<string, number>> {
  const rows = await db.getAllAsync<{ tasbihId: string; count: number }>(
    'SELECT tasbih_id AS tasbihId, count FROM daily_counts WHERE date_key = ?',
    dateKey
  );
  const result: Record<string, number> = {};
  for (const row of rows) result[row.tasbihId] = row.count;
  return result;
}

export async function getTotalForDate(
  db: SqliteLike,
  dateKey: string = localDateKey()
): Promise<number> {
  const row = await db.getFirstAsync<{ total: number | null }>(
    'SELECT SUM(count) AS total FROM daily_counts WHERE date_key = ?',
    dateKey
  );
  return row?.total ?? 0;
}

export async function getDailyTotalsRange(
  db: SqliteLike,
  startDateKey: string,
  endDateKey: string
): Promise<Record<string, number>> {
  const rows = await db.getAllAsync<{ dateKey: string; total: number }>(
    `SELECT date_key AS dateKey, SUM(count) AS total
     FROM daily_counts
     WHERE date_key >= ? AND date_key <= ?
     GROUP BY date_key`,
    startDateKey,
    endDateKey
  );
  const result: Record<string, number> = {};
  for (const row of rows) result[row.dateKey] = row.total ?? 0;
  return result;
}

export async function getStreakDays(
  db: SqliteLike,
  todayKey: string = localDateKey()
): Promise<number> {
  const rows = await db.getAllAsync<{ dateKey: string; total: number }>(
    `SELECT date_key AS dateKey, SUM(count) AS total
     FROM daily_counts
     GROUP BY date_key
     ORDER BY date_key DESC`
  );
  const active = new Set<string>();
  for (const row of rows) {
    if ((row.total ?? 0) > 0) active.add(row.dateKey);
  }
  let cursor = todayKey;
  if (!active.has(cursor)) {
    cursor = addDaysToDateKey(todayKey, -1);
    if (!active.has(cursor)) return 0;
  }
  let streak = 0;
  while (active.has(cursor)) {
    streak++;
    cursor = addDaysToDateKey(cursor, -1);
  }
  return streak;
}

export async function createSession(
  db: SqliteLike,
  input: { id: string; tasbihId: string; mode: DetectorMode; startedAt?: number }
): Promise<void> {
  const startedAt = input.startedAt ?? Date.now();
  await db.runAsync(
    `INSERT INTO sessions (id, tasbih_id, started_at, ended_at, total_count, audio_count, lip_count, fused_count, manual_adjust, mode)
     VALUES (?, ?, ?, NULL, 0, 0, 0, 0, 0, ?)`,
    input.id,
    input.tasbihId,
    startedAt,
    input.mode
  );
}

export async function endSession(
  db: SqliteLike,
  id: string,
  endedAt: number = Date.now()
): Promise<void> {
  await db.runAsync('UPDATE sessions SET ended_at = ? WHERE id = ?', endedAt, id);
}

export interface RecordCountInput {
  sessionId?: string | null;
  tasbihId: string;
  dateKey?: string;
  source: CountSourceDb;
  delta: 1 | -1;
}

/**
 * Atomically persists a count or undo into daily_counts and (when a session is
 * active) the sessions rollup. Runs inside a single transaction so an OS kill
 * or battery drain loses zero counts.
 */
export async function recordCount(
  db: SqliteLike,
  input: RecordCountInput
): Promise<{ dailyCount: number; sessionTotal: number | null }> {
  const dateKey = input.dateKey ?? localDateKey();
  const now = Date.now();
  const delta = input.delta;

  await db.withTransactionAsync(async () => {
    await db.runAsync(
      `INSERT INTO daily_counts (date_key, tasbih_id, count, updated_at)
       VALUES (?, ?, MAX(0, ?), ?)
       ON CONFLICT(date_key, tasbih_id) DO UPDATE SET
         count = MAX(0, daily_counts.count + ?),
         updated_at = ?`,
      dateKey,
      input.tasbihId,
      delta,
      now,
      delta,
      now
    );

    if (input.sessionId) {
      const sourceColumn =
        input.source === 'audio'
          ? 'audio_count'
          : input.source === 'lip'
            ? 'lip_count'
            : input.source === 'audio+lip'
              ? 'fused_count'
              : 'manual_adjust';

      if (sourceColumn === 'manual_adjust') {
        await db.runAsync(
          `UPDATE sessions
           SET total_count = MAX(0, total_count + ?),
               manual_adjust = manual_adjust + ?
           WHERE id = ?`,
          delta,
          delta,
          input.sessionId
        );
      } else {
        await db.runAsync(
          `UPDATE sessions
           SET total_count = MAX(0, total_count + ?),
               ${sourceColumn} = MAX(0, ${sourceColumn} + ?)
           WHERE id = ?`,
          delta,
          delta,
          input.sessionId
        );
      }
    }
  });

  const dailyCount = await getDailyCount(db, input.tasbihId, dateKey);
  let sessionTotal: number | null = null;
  if (input.sessionId) {
    const row = await db.getFirstAsync<{ totalCount: number }>(
      'SELECT total_count AS totalCount FROM sessions WHERE id = ?',
      input.sessionId
    );
    sessionTotal = row?.totalCount ?? null;
  }
  return { dailyCount, sessionTotal };
}

/** Adjust daily count only (used by manual controls while paused). */
export async function adjustDailyOnly(
  db: SqliteLike,
  tasbihId: string,
  delta: number,
  dateKey: string = localDateKey()
): Promise<number> {
  const now = Date.now();
  await db.runAsync(
    `INSERT INTO daily_counts (date_key, tasbih_id, count, updated_at)
     VALUES (?, ?, MAX(0, ?), ?)
     ON CONFLICT(date_key, tasbih_id) DO UPDATE SET
       count = MAX(0, daily_counts.count + ?),
       updated_at = ?`,
    dateKey,
    tasbihId,
    delta,
    now,
    delta,
    now
  );
  return getDailyCount(db, tasbihId, dateKey);
}

export async function resetDailyCount(
  db: SqliteLike,
  tasbihId: string,
  dateKey: string = localDateKey()
): Promise<void> {
  await db.runAsync(
    `INSERT INTO daily_counts (date_key, tasbih_id, count, updated_at)
     VALUES (?, ?, 0, ?)
     ON CONFLICT(date_key, tasbih_id) DO UPDATE SET count = 0, updated_at = ?`,
    dateKey,
    tasbihId,
    Date.now(),
    Date.now()
  );
}

/** Upgrade an already counted event to fused (audio+lip) without changing total. */
export async function confirmFusedCount(
  db: SqliteLike,
  sessionId: string,
  originalSource: 'audio' | 'lip'
): Promise<void> {
  const sourceColumn = originalSource === 'audio' ? 'audio_count' : 'lip_count';
  await db.withTransactionAsync(async () => {
    await db.runAsync(
      `UPDATE sessions
       SET fused_count = fused_count + 1,
           ${sourceColumn} = MAX(0, ${sourceColumn} - 1)
       WHERE id = ?`,
      sessionId
    );
  });
}

export async function listSessions(
  db: SqliteLike,
  limit: number = 100
): Promise<SessionRow[]> {
  return db.getAllAsync<SessionRow>(
    `SELECT ${SESSION_COLUMNS} FROM sessions ORDER BY started_at DESC LIMIT ?`,
    limit
  );
}

export async function getSetting(db: SqliteLike, key: string): Promise<string | null> {
  const row = await db.getFirstAsync<{ value: string }>(
    'SELECT value FROM settings WHERE key = ?',
    key
  );
  return row?.value ?? null;
}

export async function setSetting(db: SqliteLike, key: string, value: string): Promise<void> {
  await db.runAsync(
    `INSERT INTO settings (key, value) VALUES (?, ?)
     ON CONFLICT(key) DO UPDATE SET value = excluded.value`,
    key,
    value
  );
}

export async function getAllSettings(db: SqliteLike): Promise<Record<string, string>> {
  const rows = await db.getAllAsync<{ key: string; value: string }>(
    'SELECT key, value FROM settings'
  );
  const result: Record<string, string> = {};
  for (const row of rows) result[row.key] = row.value;
  return result;
}
