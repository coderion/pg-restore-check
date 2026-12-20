package pl.coderion.pgrestorecheck.check;

/** Result of a single {@link Check#run}. */
public record CheckOutcome(boolean passed, String message) {

    public static CheckOutcome pass(String message) {
        return new CheckOutcome(true, message);
    }

    public static CheckOutcome fail(String message) {
        return new CheckOutcome(false, message);
    }
}
