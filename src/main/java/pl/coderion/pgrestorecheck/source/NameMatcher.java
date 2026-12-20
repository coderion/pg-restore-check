package pl.coderion.pgrestorecheck.source;

import java.nio.file.FileSystems;
import java.nio.file.Path;
import java.nio.file.PathMatcher;
import java.util.function.Predicate;
import java.util.regex.Pattern;

/** Matches file names against a glob ({@code *.dump}) or a regex ({@code regex:db-\d+\.dump}). */
public final class NameMatcher {

    private NameMatcher() {
    }

    public static Predicate<String> of(String pattern) {
        String p = (pattern == null || pattern.isBlank()) ? "*" : pattern;
        if (p.startsWith("regex:")) {
            Pattern regex = Pattern.compile(p.substring("regex:".length()));
            return name -> regex.matcher(name).matches();
        }
        String glob = p.startsWith("glob:") ? p.substring("glob:".length()) : p;
        PathMatcher matcher = FileSystems.getDefault().getPathMatcher("glob:" + glob);
        return name -> matcher.matches(Path.of(name));
    }
}
