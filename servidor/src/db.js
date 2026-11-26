// Banco de dados local (SQLite embutido no Node 22, sem instalação extra)
import { DatabaseSync } from 'node:sqlite';
import path from 'node:path';
import { cfg } from './config.js';

export const db = new DatabaseSync(path.join(cfg.dataDir, 'orbita.db'));

db.exec(`
PRAGMA journal_mode=WAL;
CREATE TABLE IF NOT EXISTS items(
  id INTEGER PRIMARY KEY, source TEXT, ext_id TEXT UNIQUE, sender TEXT, subject TEXT,
  text TEXT, received_at INTEGER, processed INTEGER DEFAULT 0);
CREATE TABLE IF NOT EXISTS tasks(
  id INTEGER PRIMARY KEY, title TEXT, source TEXT, sender TEXT, theme TEXT, due_at INTEGER,
  importance TEXT, reason TEXT, status TEXT DEFAULT 'aberta', deferred INTEGER DEFAULT 0,
  created_at INTEGER, done_at INTEGER, item_ids TEXT, evidence TEXT,
  alerted INTEGER DEFAULT 0, reminded INTEGER DEFAULT 0);
CREATE TABLE IF NOT EXISTS themes(
  id INTEGER PRIMARY KEY, name TEXT, sources TEXT, needs_action INTEGER, task_id INTEGER,
  notice_id INTEGER, created_at INTEGER);
CREATE TABLE IF NOT EXISTS notices(
  id INTEGER PRIMARY KEY, title TEXT, source TEXT, sender TEXT, importance TEXT, reason TEXT,
  recognition INTEGER DEFAULT 0, created_at INTEGER);
CREATE TABLE IF NOT EXISTS events(
  id TEXT PRIMARY KEY, subject TEXT, start_at INTEGER, end_at INTEGER, online INTEGER, organizer TEXT);
CREATE TABLE IF NOT EXISTS chat(id INTEGER PRIMARY KEY, role TEXT, text TEXT, at INTEGER);
CREATE TABLE IF NOT EXISTS settings(key TEXT PRIMARY KEY, value TEXT);
CREATE TABLE IF NOT EXISTS reports(week INTEGER PRIMARY KEY, json TEXT, at INTEGER);
CREATE INDEX IF NOT EXISTS ix_items_proc ON items(processed);
CREATE INDEX IF NOT EXISTS ix_tasks_status ON tasks(status);
`);

const clean = a => a.map(v => (v === undefined ? null : v));
export const q = (sql, ...a) => db.prepare(sql).all(...clean(a));
export const one = (sql, ...a) => db.prepare(sql).get(...clean(a));
export const run = (sql, ...a) => db.prepare(sql).run(...clean(a));

export function getS(key, def = null) {
  const r = one('SELECT value FROM settings WHERE key=?', key);
  return r ? JSON.parse(r.value) : def;
}
export function setS(key, value) {
  run('INSERT INTO settings(key,value) VALUES(?,?) ON CONFLICT(key) DO UPDATE SET value=excluded.value',
    key, JSON.stringify(value));
}
