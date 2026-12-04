-- ServerStats Schema V1 (MySQL >= 8.0.19 / MariaDB). ${p} = Tabellenpräfix.
-- ${p}schema_history wird vom Migrator vorab angelegt.
CREATE TABLE ${p}player (
  id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
  uuid CHAR(36) NOT NULL,
  name VARCHAR(64) NOT NULL,
  name_lower VARCHAR(64) NOT NULL,
  last_seen BIGINT NULL,
  last_sync BIGINT NOT NULL,
  source VARCHAR(16) NOT NULL,
  data_version INT NULL,
  hidden TINYINT(1) NOT NULL DEFAULT 0,
  blocks_mined BIGINT NOT NULL DEFAULT 0, blocks_placed BIGINT NOT NULL DEFAULT 0,
  top_mined_key VARCHAR(128) NULL, top_mined_count BIGINT NOT NULL DEFAULT 0,
  top_placed_key VARCHAR(128) NULL, top_placed_count BIGINT NOT NULL DEFAULT 0,
  mob_kills BIGINT NOT NULL DEFAULT 0, animal_kills BIGINT NOT NULL DEFAULT 0,
  player_kills BIGINT NOT NULL DEFAULT 0, deaths BIGINT NOT NULL DEFAULT 0,
  play_time_ticks BIGINT NOT NULL DEFAULT 0,
  distance_cm BIGINT NOT NULL DEFAULT 0, dist_walk_cm BIGINT NOT NULL DEFAULT 0,
  dist_swim_cm BIGINT NOT NULL DEFAULT 0, dist_elytra_cm BIGINT NOT NULL DEFAULT 0,
  dist_boat_cm BIGINT NOT NULL DEFAULT 0, dist_mount_cm BIGINT NOT NULL DEFAULT 0,
  dist_other_cm BIGINT NOT NULL DEFAULT 0,
  UNIQUE KEY ${p}player_uuid (uuid),
  KEY ${p}player_name (name_lower),
  KEY ${p}player_rank_blocks_mined (hidden, blocks_mined),
  KEY ${p}player_rank_blocks_placed (hidden, blocks_placed),
  KEY ${p}player_rank_distance_cm (hidden, distance_cm),
  KEY ${p}player_rank_dist_elytra_cm (hidden, dist_elytra_cm),
  KEY ${p}player_rank_mob_kills (hidden, mob_kills),
  KEY ${p}player_rank_player_kills (hidden, player_kills),
  KEY ${p}player_rank_deaths (hidden, deaths),
  KEY ${p}player_rank_play_time_ticks (hidden, play_time_ticks)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
CREATE TABLE ${p}block (
  player_id BIGINT NOT NULL,
  block_key VARCHAR(128) NOT NULL,
  mined BIGINT NOT NULL DEFAULT 0,
  placed BIGINT NOT NULL DEFAULT 0,
  PRIMARY KEY (player_id, block_key),
  KEY ${p}block_mined (player_id, mined),
  KEY ${p}block_placed (player_id, placed),
  CONSTRAINT ${p}block_player FOREIGN KEY (player_id) REFERENCES ${p}player (id) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
