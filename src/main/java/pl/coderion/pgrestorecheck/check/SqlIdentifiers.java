package pl.coderion.pgrestorecheck.check;

import java.util.regex.Pattern;

/** Safe quoting of table/column names taken from the configuration. */
final class SqlIdentifiers {

    private static final Pattern SIMPLE = Pattern.compile("[A-Za-z_][A-Za-z0-9_$]*");

    private SqlIdentifiers() {}

    /**
     * Quotes {@code name} or {@code schema.name}; rejects anything that is not a plain identifier.
     */
    static String quoteQualified(String name) {
        String[] parts = name.split("\\.", -1);
        if (parts.length > 2) {
            throw new IllegalArgumentException("Invalid identifier: " + name);
        }
        StringBuilder sb = new StringBuilder();
        for (String part : parts) {
            if (!SIMPLE.matcher(part).matches()) {
                throw new IllegalArgumentException("Invalid identifier: " + name);
            }
            if (sb.length() > 0) {
                sb.append('.');
            }
            sb.append(quote(part));
        }
        return sb.toString();
    }

    static String quote(String identifier) {
        return '"' + identifier.replace("\"", "\"\"") + '"';
    }
}
