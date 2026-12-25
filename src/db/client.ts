import * as SQLite from 'expo-sqlite';

import { initializeDatabase } from './repository';

let dbPromise: Promise<SQLite.SQLiteDatabase> | null = null;

export async function getDb(): Promise<SQLite.SQLiteDatabase> {
  if (!dbPromise) {
    dbPromise = (async () => {
      const db = await SQLite.openDatabaseAsync('tasbih.db');
      await db.execAsync('PRAGMA journal_mode = WAL;');
      await initializeDatabase(db as any);
      return db;
    })();
  }
  return dbPromise;
}
