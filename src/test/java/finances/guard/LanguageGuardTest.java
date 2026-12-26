package finances.guard;

import static org.assertj.core.api.Assertions.assertThat;

import finances.money.Language;
import java.io.IOException;
import java.io.StringReader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.text.MessageFormat;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/** Every text is there in every language, with the same facts in it (docs/decisions/languages.md). A new text is added to every messages file. */
class LanguageGuardTest {

    private static final Path RESOURCES = Path.of("src", "main", "resources");
    private static final Pattern PLACEHOLDER = Pattern.compile("\\{(\\d+)");
    /** An apostrophe that is not doubled starts quoted text in a message with placeholders, and the reader sees the placeholder itself. */
    private static final Pattern SINGLE_APOSTROPHE = Pattern.compile("(?<!')'(?:'')*(?!')");
    /** The signs a page puts before a text; they mean the same in every language. */
    private static final Pattern SIGN = Pattern.compile("^[⚠⏸✓:]");

    private static Map<String, String> read(String text) throws IOException {
        Properties properties = new Properties();
        properties.load(new StringReader(text));
        Map<String, String> sorted = new TreeMap<>();
        properties.forEach((key, value) -> sorted.put((String) key, (String) value));
        return sorted;
    }

    private static Map<String, String> messages(Language language) throws IOException {
        return read(Files.readString(RESOURCES.resolve(language == Language.ENGLISH ? "messages.properties" : "messages_" + language.code() + ".properties")));
    }

    static List<String> problems(String code, Map<String, String> english, Map<String, String> other) {
        List<String> found = new ArrayList<>();
        for (Map.Entry<String, String> text : english.entrySet()) {
            String translated = other.get(text.getKey());
            String where = code + " " + text.getKey();
            if (translated == null || translated.isBlank()) {
                if (!text.getValue().isBlank()) {
                    found.add(where + ": missing");
                }
                continue;
            }
            if (!placeholders(text.getValue()).equals(placeholders(translated))) {
                found.add(where + ": other placeholders than in English");
            }
            if (!sign(text.getValue()).equals(sign(translated))) {
                found.add(where + ": another sign in front than in English");
            }
            if (translated.contains("{")) {
                if (SINGLE_APOSTROPHE.matcher(translated).find()) {
                    found.add(where + ": write an apostrophe twice in a text with placeholders");
                }
                try {
                    new MessageFormat(translated, java.util.Locale.of(code)).format(new Object[] {1, 1, 1, 1, 1, 1, 1, 1, 1, 1});
                } catch (IllegalArgumentException e) {
                    found.add(where + ": not a valid message");
                }
            } else if (translated.contains("''")) {
                found.add(where + ": write an apostrophe once in a text without placeholders");
            }
        }
        for (String key : other.keySet()) {
            if (!english.containsKey(key)) {
                found.add(code + " " + key + ": not in messages.properties");
            }
        }
        return found;
    }

    private static TreeSet<String> placeholders(String text) {
        TreeSet<String> numbers = new TreeSet<>();
        Matcher matcher = PLACEHOLDER.matcher(text);
        while (matcher.find()) {
            numbers.add(matcher.group(1));
        }
        return numbers;
    }

    private static String sign(String text) {
        Matcher matcher = SIGN.matcher(text);
        return matcher.find() ? matcher.group() : "";
    }

    @Test
    void everyTextIsThereInEveryLanguage() throws IOException {
        Map<String, String> english = messages(Language.ENGLISH);
        List<String> found = new ArrayList<>();
        for (Language language : Language.values()) {
            if (language != Language.ENGLISH) {
                found.addAll(problems(language.code(), english, messages(language)));
            }
        }
        assertThat(found).as("add each text to every messages file, in the words of docs/decisions/languages.md").isEmpty();
    }

    @Test
    void everyMessagesFileIsALanguageThatCanBeChosen() throws IOException {
        TreeSet<String> files = new TreeSet<>();
        try (Stream<Path> all = Files.list(RESOURCES)) {
            all.map(file -> file.getFileName().toString()).filter(name -> name.startsWith("messages_")).forEach(files::add);
        }
        assertThat(files).containsExactlyElementsOf(Stream.of(Language.values()).filter(language -> language != Language.ENGLISH)
                .map(language -> "messages_" + language.code() + ".properties").sorted().toList());
    }

    /** The name of a language is in that language in every file, or the person who needs it cannot find it. */
    @Test
    void everyLanguageIsNamedInItsOwnWords() throws IOException {
        for (Language language : Language.values()) {
            assertThat(messages(language)).containsEntry("language.option.en", "English").containsEntry("language.option.nl", "Nederlands")
                    .containsEntry("language.option.es", "Español");
        }
    }

    @Test
    void theGuardFindsWhatItIsMeantToFind() throws IOException {
        Map<String, String> english = read("a=One\nb=Of {0} and {1}\nc=\\u26A0 Late\nd={0}\ne=It's\nf={0}\n");
        assertThat(problems("nl", english, read("b=Van {0}\nc=Laat\nd=foto's {0}\ne=foto''s\nf={0,choice,1#een|1<\ng=Extra\n"))).hasSize(7);
        assertThat(problems("nl", english, read("a=Een\nb=Van {1} en {0}\nc=\\u26A0 Laat\nd=foto''s {0}\ne=foto's\nf={0}\n"))).isEmpty();
    }
}
