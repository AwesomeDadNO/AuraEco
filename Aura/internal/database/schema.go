package database

const schemaSQL = `
CREATE TABLE IF NOT EXISTS media_progress (
    media_id TEXT PRIMARY KEY,
    status TEXT NOT NULL,
    position_ms INTEGER NOT NULL DEFAULT 0,
    duration_ms INTEGER NOT NULL DEFAULT 0,
    updated_at INTEGER NOT NULL
);

CREATE TABLE IF NOT EXISTS custom_lists (
    list_id TEXT PRIMARY KEY,
    name TEXT NOT NULL,
    icon TEXT,
    color TEXT,
    sort_order INTEGER NOT NULL DEFAULT 0,
    updated_at INTEGER NOT NULL
);

CREATE TABLE IF NOT EXISTS custom_list_items (
    item_id TEXT PRIMARY KEY,
    list_id TEXT NOT NULL,
    media_id TEXT NOT NULL,
    title TEXT NOT NULL,
    subtitle TEXT,
    added_at INTEGER NOT NULL,
    FOREIGN KEY(list_id) REFERENCES custom_lists(list_id) ON DELETE CASCADE
);

CREATE TABLE IF NOT EXISTS availability_cache (
    cache_id TEXT PRIMARY KEY,
    media_id TEXT NOT NULL,
    region TEXT NOT NULL,
    provider_name TEXT NOT NULL,
    type TEXT NOT NULL,
    deep_link TEXT,
    updated_at INTEGER NOT NULL
);

CREATE TABLE IF NOT EXISTS sync_events (
    event_id TEXT PRIMARY KEY,
    device_id TEXT NOT NULL,
    entity TEXT NOT NULL,
    action TEXT NOT NULL,
    payload TEXT NOT NULL,
    hlc_timestamp INTEGER NOT NULL
);

CREATE TABLE IF NOT EXISTS user_profiles (
    profile_id TEXT PRIMARY KEY,
    name TEXT NOT NULL,
    avatar TEXT,
    is_kids INTEGER NOT NULL DEFAULT 0,
    age_group TEXT NOT NULL DEFAULT '',
    updated_at INTEGER NOT NULL
);

CREATE TABLE IF NOT EXISTS profile_tmdb_rules (
    profile_id TEXT PRIMARY KEY,
    max_age_rating TEXT DEFAULT 'PG-13',
    allowed_genres TEXT DEFAULT '[]',
    disallowed_genres TEXT DEFAULT '[]',
    updated_at INTEGER NOT NULL,
    FOREIGN KEY(profile_id) REFERENCES user_profiles(profile_id) ON DELETE CASCADE
);

CREATE INDEX IF NOT EXISTS idx_sync_events_timestamp ON sync_events(hlc_timestamp);
CREATE INDEX IF NOT EXISTS idx_media_progress_updated ON media_progress(updated_at);
`
