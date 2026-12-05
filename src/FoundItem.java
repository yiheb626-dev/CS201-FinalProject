import java.net.IDN;
import java.time.LocalDateTime;
import java.util.Objects;
import java.util.UUID;
import java.util.regex.Pattern;

/** Immutable report metadata. The photo is stored separately from metadata in memory. */
record FoundItem(UUID id, ItemType type, LocalDateTime foundAt, int areaId,
                 String name, String description, String phone, String email) {
    private static final Pattern LOCAL_PART = Pattern.compile("[A-Za-z0-9!#$%&'*+/=?^_`{|}~-]+"
            + "(?:\\.[A-Za-z0-9!#$%&'*+/=?^_`{|}~-]+)*");
    private static final Pattern DOMAIN_SUFFIX = Pattern.compile("(?i:[a-z]{2,63}|xn--[a-z0-9-]{1,59})");
    private static final int MAX_EMAIL_LENGTH = 254;

    FoundItem {
        Objects.requireNonNull(id);
        Objects.requireNonNull(type);
        Objects.requireNonNull(foundAt);
        if (areaId < 1 || areaId > 24) throw new IllegalArgumentException("Choose a campus area.");

        name = text(name, 100, "Name");
        description = text(description, 1500, "Description");
        phone = text(phone, 30, "Phone number");
        email = text(email, MAX_EMAIL_LENGTH, "Email address");
        if (name.isEmpty()) throw new IllegalArgumentException("Enter an item name.");
        if (phone.isEmpty() && email.isEmpty()) {
            throw new IllegalArgumentException("Enter a phone number or email address.");
        }
        if (!phone.isEmpty() && (!phone.matches("[+0-9() .-]+") || phone.replaceAll("\\D", "").length() < 5)) {
            throw new IllegalArgumentException("Check your phone number.");
        }
        if (!email.isEmpty() && !email.matches("[^\\s@]+@[^\\s@.]+(?:\\.[^\\s@.]+)+")) {
            throw new IllegalArgumentException("Check your email address.");
        }
    }

    /**
     * Checks an optional address at the form and storage boundaries. This is syntax validation
     * and never contacts a mail server. Loading older records still uses the constructor checks.
     */
    static void validateEmailForNewReport(String email) {
        if (email.isEmpty()) return;
        int at = email.indexOf('@');
        if (at <= 0 || at > 64 || at != email.lastIndexOf('@')
                || !LOCAL_PART.matcher(email.substring(0, at)).matches()) {
            throw invalidEmail();
        }

        String domain;
        try {
            // Also validates domain labels, including their length and where a hyphen is permitted.
            domain = IDN.toASCII(email.substring(at + 1), IDN.USE_STD3_ASCII_RULES);
        } catch (IllegalArgumentException error) {
            throw invalidEmail();
        }
        int lastDot = domain.lastIndexOf('.');
        if (lastDot <= 0 || at + 1 + domain.length() > MAX_EMAIL_LENGTH
                || !DOMAIN_SUFFIX.matcher(domain.substring(lastDot + 1)).matches()) {
            throw invalidEmail();
        }
    }

    private static IllegalArgumentException invalidEmail() {
        return new IllegalArgumentException("Enter a valid email address, such as name@example.com.");
    }

    private static String text(String value, int limit, String field) {
        String stripped = Objects.requireNonNull(value).strip();
        if (stripped.length() > limit) {
            throw new IllegalArgumentException(field + " must be at most " + limit + " characters.");
        }
        return stripped;
    }
}
