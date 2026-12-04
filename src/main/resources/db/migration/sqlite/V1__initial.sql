-- ServerStats Schema V1 (SQLite). ${p} = Tabellenpräfix.
-- ${p}schema_history wird vom Migrator vorab angelegt.
CREATE TABLE ${p}player (
  id INTEGER PRIMARY KEY, uuid TEXT NOT NULL UNIQUE, name TEXT NOT NULL, name_lower TEXT NOT NULL,
  last_seen INTEGER, last_sync INTEGER NOT NULL, source TEXT NOT NULL, data_version INTEGER,
  hidden INTEGER NOT NULL DEFAULT 0,
  blocks_mined INTEGER NOT NULL DEFAULT 0, blocks_placed INTEGER NOT NULL DEFAULT 0,
  top_mined_key TEXT, top_mined_count INTEGER NOT NULL DEFAULT 0,
  top_placed_key TEXT, top_placed_count INTEGER NOT NULL DEFAULT 0,
  mob_kills INTEGER NOT NULL DEFAULT 0, animal_kills INTEGER NOT NULL DEFAULT 0,
  player_kills INTEGER NOT NULL DEFAULT 0, deaths INTEGER NOT NULL DEFAULT 0,
  play_time_ticks INTEGER NOT NULL DEFAULT 0,
  distance_cm INTEGER NOT NULL DEFAULT 0, dist_walk_cm INTEGER NOT NULL DEFAULT 0,
  dist_swim_cm INTEGER NOT NULL DEFAULT 0, dist_elytra_cm INTEGER NOT NULL DEFAULT 0,
  dist_boat_cm INTEGER NOT NULL DEFAULT 0, dist_mount_cm INTEGER NOT NULL DEFAULT 0,
  dist_other_cm INTEGER NOT NULL DEFAULT 0
);
CREATE INDEX ${p}player_name ON ${p}player (name_lower);
CREATE INDEX ${p}player_rank_blocks_mined ON ${p}player (hidden, blocks_mined);
CREATE INDEX ${p}player_rank_blocks_placed ON ${p}player (hidden, blocks_placed);
CREATE INDEX ${p}player_rank_distance_cm ON ${p}player (hidden, distance_cm);
CREATE INDEX ${p}player_rank_dist_elytra_cm ON ${p}player (hidden, dist_elytra_cm);
CREATE INDEX ${p}player_rank_mob_kills ON ${p}player (hidden, mob_kills);
CREATE INDEX ${p}player_rank_player_kills ON ${p}player (hidden, player_kills);
CREATE INDEX ${p}player_rank_deaths ON ${p}player (hidden, deaths);
CREATE INDEX ${p}player_rank_play_time_ticks ON ${p}player (hidden, play_time_ticks);
CREATE TABLE ${p}block (
  player_id INTEGER NOT NULL REFERENCES ${p}player (id) ON DELETE CASCADE,
  block_key TEXT NOT NULL, mined INTEGER NOT NULL DEFAULT 0, placed INTEGER NOT NULL DEFAULT 0,
  PRIMARY KEY (player_id, block_key)
) WITHOUT ROWID;
CREATE INDEX ${p}block_mined  ON ${p}block (player_id, mined);
CREATE INDEX ${p}block_placed ON ${p}block (player_id, placed);
