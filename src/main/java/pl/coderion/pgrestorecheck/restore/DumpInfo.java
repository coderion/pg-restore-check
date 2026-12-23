package pl.coderion.pgrestorecheck.restore;

/**
 * What can be learned about a dump without restoring it.
 *
 * @param format archive format
 * @param sourceMajor major version of the server the dump was taken from, {@code null} if unknown
 * @param sourceVersion full server version string from the dump header
 * @param pgDumpVersion version of the pg_dump binary that wrote the dump
 */
public record DumpInfo(
        Format format, Integer sourceMajor, String sourceVersion, String pgDumpVersion) {

    public enum Format {
        CUSTOM,
        TAR,
        PLAIN,
        GZIP,
        /** A base backup of the whole cluster, restored by replaying WAL. */
        PHYSICAL,
        UNKNOWN
    }

    public static DumpInfo unknown() {
        return new DumpInfo(Format.UNKNOWN, null, null, null);
    }
}
