export const SCHEMA_SQL = `
CREATE TABLE IF NOT EXISTS schema_meta (
  key TEXT PRIMARY KEY NOT NULL,
  value TEXT NOT NULL
);

CREATE TABLE IF NOT EXISTS tasbihs (
  id TEXT PRIMARY KEY NOT NULL,
  name TEXT NOT NULL,
  arabic_label TEXT,
  target_count INTEGER,
  sensitivity TEXT NOT NULL DEFAULT 'balanced',
  template_json TEXT,
  enrolled_at INTEGER,
  sort_order INTEGER NOT NULL DEFAULT 0,
  created_at INTEGER NOT NULL,
  updated_at INTEGER NOT NULL
);

CREATE TABLE IF NOT EXISTS daily_counts (
  date_key TEXT NOT NULL,
  tasbih_id TEXT NOT NULL,
  count INTEGER NOT NULL DEFAULT 0,
  updated_at INTEGER NOT NULL,
  PRIMARY KEY (date_key, tasbih_id),
  FOREIGN KEY (tasbih_id) REFERENCES tasbihs(id) ON DELETE CASCADE
);

CREATE TABLE IF NOT EXISTS sessions (
  id TEXT PRIMARY KEY NOT NULL,
  tasbih_id TEXT NOT NULL,
  started_at INTEGER NOT NULL,
  ended_at INTEGER,
  total_count INTEGER NOT NULL DEFAULT 0,
  audio_count INTEGER NOT NULL DEFAULT 0,
  lip_count INTEGER NOT NULL DEFAULT 0,
  fused_count INTEGER NOT NULL DEFAULT 0,
  manual_adjust INTEGER NOT NULL DEFAULT 0,
  mode TEXT NOT NULL DEFAULT 'auto',
  FOREIGN KEY (tasbih_id) REFERENCES tasbihs(id) ON DELETE CASCADE
);

CREATE TABLE IF NOT EXISTS settings (
  key TEXT PRIMARY KEY NOT NULL,
  value TEXT NOT NULL
);

CREATE INDEX IF NOT EXISTS idx_sessions_started_at ON sessions(started_at DESC);
CREATE INDEX IF NOT EXISTS idx_daily_counts_date ON daily_counts(date_key DESC);
`;

export interface StarterTasbih {
  id: string;
  name: string;
  arabicLabel: string;
  targetCount: number;
  sortOrder: number;
}

export const STARTER_TASBIHS: StarterTasbih[] = [
  {
    id: 'subhanallah',
    name: 'SubhanAllah',
    arabicLabel: 'سُبْحَانَ اللَّهِ',
    targetCount: 33,
    sortOrder: 0,
  },
  {
    id: 'alhamdulillah',
    name: 'Alhamdulillah',
    arabicLabel: 'الْحَمْدُ لِلَّهِ',
    targetCount: 33,
    sortOrder: 1,
  },
  {
    id: 'allahuakbar',
    name: 'Allahu Akbar',
    arabicLabel: 'اللَّهُ أَكْبَرُ',
    targetCount: 33,
    sortOrder: 2,
  },
  {
    id: 'astaghfirullah',
    name: 'Astaghfirullah',
    arabicLabel: 'أَسْتَغْفِرُ اللَّهَ',
    targetCount: 100,
    sortOrder: 3,
  },
  {
    id: 'subhanallahi-wa-bihamdihi',
    name: 'SubhanAllahi wa bihamdihi',
    arabicLabel: 'سُبْحَانَ اللَّهِ وَبِحَمْدِهِ',
    targetCount: 100,
    sortOrder: 4,
  },
];
