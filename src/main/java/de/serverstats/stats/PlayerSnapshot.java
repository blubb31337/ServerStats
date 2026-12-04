package de.serverstats.stats;

import java.util.UUID;

/**
 * Ein schreibfertiger Stand eines Spielers.
 *
 * @param lastSeen    Epoch-Millis oder {@code null}
 * @param dataVersion DataVersion aus der Datei oder {@code null}
 */
public record PlayerSnapshot(UUID uuid, String name, Long lastSeen, Source source, Integer dataVersion,
                             boolean hidden, PlayerStats stats) {

    public enum Source { ONLINE, IMPORT }

    /** Gleiche Spielerzeile (ohne Zeitstempel), d. h. kein Update der player-Zeile nötig. */
    public boolean sameRow(PlayerSnapshot other) {
        return other != null
                && name.equals(other.name)
                && hidden == other.hidden
                && stats.totals().equals(other.stats.totals());
    }
}
