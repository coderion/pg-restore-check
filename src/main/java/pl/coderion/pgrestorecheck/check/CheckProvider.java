package pl.coderion.pgrestorecheck.check;

import pl.coderion.pgrestorecheck.config.RestoreCheckProperties.CheckSpec;
import java.util.Collection;

/**
 * Turns an entry of the {@code checks} configuration list into {@link Check} instances. Every Spring bean of this
 * type is consulted; the built-in checks are provided by {@link BuiltInCheckProvider}.
 */
public interface CheckProvider {

    Collection<Check> create(CheckSpec spec);
}
