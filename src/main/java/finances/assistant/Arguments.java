package finances.assistant;

import finances.accounts.Scope;
import finances.money.AmountFormatException;
import finances.money.Money;
import java.time.DateTimeException;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.List;
import tools.jackson.databind.JsonNode;

/** The arguments of one tool call, read strictly: what cannot be read is refused with the name of the argument, never guessed. A null counts as not given. */
record Arguments(JsonNode given) {

    boolean has(String name) {
        return given.hasNonNull(name);
    }

    String text(String name) {
        if (!has(name)) {
            return null;
        }
        if (!given.get(name).isString()) {
            throw new ToolRefused(name + " must be a text.");
        }
        return given.get(name).stringValue();
    }

    String requiredText(String name) {
        return required(name, text(name));
    }

    Long number(String name) {
        return has(name) ? Long.valueOf(number(name, given.get(name))) : null;
    }

    long requiredNumber(String name) {
        return required(name, number(name));
    }

    int page(String name, int otherwise, int most) {
        Long value = number(name);
        if (value == null) {
            return otherwise;
        }
        if (value < 1 || value > most) {
            throw new ToolRefused(name + " must be from 1 to " + most + ".");
        }
        return value.intValue();
    }

    List<Long> numbers(String name) {
        if (!has(name) || !given.get(name).isArray()) {
            throw new ToolRefused(name + " must be a list of whole numbers.");
        }
        List<Long> numbers = new ArrayList<>();
        given.get(name).forEach(node -> numbers.add(number(name, node)));
        return numbers.stream().distinct().toList();
    }

    /** One of these words; null when it is not given. */
    String word(String name, String... words) {
        String text = text(name);
        if (text != null && !List.of(words).contains(text)) {
            throw new ToolRefused(name + " must be one of: " + String.join(", ", words) + ".");
        }
        return text;
    }

    Scope scope(String name) {
        String word = word(name, "private", "business");
        return word == null ? null : Scope.parse(word);
    }

    YearMonth month(String name) {
        String text = text(name);
        try {
            return text == null ? null : YearMonth.parse(text);
        } catch (DateTimeException e) {
            throw new ToolRefused(name + " must be a month such as 2026-01.");
        }
    }

    LocalDate date(String name) {
        String text = text(name);
        try {
            return text == null ? null : LocalDate.parse(text);
        } catch (DateTimeException e) {
            throw new ToolRefused(name + " must be a day such as 2026-01-31.");
        }
    }

    /** An amount in cents, without a sign. */
    Long cents(String name) {
        String text = text(name);
        if (text == null) {
            return null;
        }
        if (!text.matches("[0-9]{1,12}(\\.[0-9]{1,2})?")) {
            throw new ToolRefused(name + " must be an amount such as 250.00, without a sign.");
        }
        try {
            return Money.parse(text).cents();
        } catch (AmountFormatException e) {
            throw new ToolRefused(name + " is not an amount this app can hold.");
        }
    }

    private static long number(String name, JsonNode node) {
        if (!node.isIntegralNumber() || !node.canConvertToLong()) {
            throw new ToolRefused(name + " must be a whole number.");
        }
        return node.longValue();
    }

    private static <T> T required(String name, T value) {
        if (value == null) {
            throw new ToolRefused(name + " is missing.");
        }
        return value;
    }
}
