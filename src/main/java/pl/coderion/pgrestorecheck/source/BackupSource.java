package pl.coderion.pgrestorecheck.source;

/**
 * Where backups come from. Implementations select the newest backup, make it available as a local
 * file and describe it. Extension point for further sources (SFTP) and wrappers (decryption with
 * GPG/age): a decorating source can fetch from a delegate and return a handle to the decrypted
 * file.
 */
public interface BackupSource {

    /** Short identifier used in reports, e.g. {@code http}. */
    String type();

    /**
     * Selects and fetches the newest backup.
     *
     * @throws BackupSourceException if no backup can be obtained
     */
    BackupHandle fetch();
}
