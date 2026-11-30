package finances.backup;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

/**
 * Guard (issue #163): the column tables of {@code docs/contracts/data-export-csv.md} are exactly the columns {@link DataExport} writes, in
 * order, so a column cannot be added, renamed or moved without the public contract saying so. The transactions file is checked against its
 * own contract by {@code TransactionExportTest}.
 */
class ExportContractTest {

    private static final Path CONTRACT = Path.of("docs/contracts/data-export-csv.md");
    private static final Path TRANSACTIONS_CONTRACT = Path.of("docs/contracts/transactions-csv.md");
    private static final Pattern SECTION = Pattern.compile("^## (\\S+\\.csv)\\s*$");
    private static final Pattern COLUMN_ROW = Pattern.compile("^\\| `([a-z_]+)` \\|.*$");

    @Test
    void everyFileHasASectionWhoseColumnTableIsItsColumnsInOrder() throws IOException {
        Map<String, List<String>> documented = documented(CONTRACT);

        for (String entry : DataExport.ENTRIES) {
            assertThat(documented).as("a section for " + entry).containsKey(entry);
            if (!entry.equals(DataExport.TRANSACTIONS_ENTRY)) {
                assertThat(documented.get(entry)).as("columns of " + entry).isEqualTo(DataExport.COLUMNS.get(entry));
            }
        }
        assertThat(documented.keySet()).as("no section for a file the zip does not have").containsExactlyInAnyOrderElementsOf(DataExport.ENTRIES);
    }

    @Test
    void theZipEntriesAreListedInTheContractInTheOrderTheyAreWritten() throws IOException {
        String contract = Files.readString(CONTRACT, StandardCharsets.UTF_8);
        int from = contract.indexOf("Exactly these entries");
        assertThat(from).isPositive();
        String paragraph = contract.substring(from, contract.indexOf("\n- ", from));
        List<String> listed = new ArrayList<>();
        Matcher name = Pattern.compile("`([a-z_]+\\.csv)`").matcher(paragraph);
        while (name.find()) {
            listed.add(name.group(1));
        }

        assertThat(listed).isEqualTo(DataExport.ENTRIES);
    }

    @Test
    void theTransactionsFileInTheZipHasTheColumnsOfTheTransactionsContract() throws IOException {
        List<String> documented = new ArrayList<>();
        for (String line : Files.readAllLines(TRANSACTIONS_CONTRACT, StandardCharsets.UTF_8)) {
            Matcher row = COLUMN_ROW.matcher(line);
            if (row.matches()) {
                documented.add(row.group(1));
            }
        }

        assertThat(documented).isEqualTo(DataExport.COLUMNS.get(DataExport.TRANSACTIONS_ENTRY));
    }

    @Test
    void theContractIsInTheListOfWhatMustNotChange() throws IOException {
        assertThat(Files.readString(Path.of("AGENTS.md"), StandardCharsets.UTF_8)).contains("docs/contracts/data-export-csv.md");
    }

    private static Map<String, List<String>> documented(Path file) throws IOException {
        Map<String, List<String>> sections = new java.util.LinkedHashMap<>();
        List<String> current = null;
        for (String line : Files.readAllLines(file, StandardCharsets.UTF_8)) {
            Matcher section = SECTION.matcher(line);
            if (section.matches()) {
                current = new ArrayList<>();
                sections.put(section.group(1), current);
            } else if (line.startsWith("## ")) {
                current = null;
            } else if (current != null) {
                Matcher row = COLUMN_ROW.matcher(line);
                if (row.matches()) {
                    current.add(row.group(1));
                }
            }
        }
        return sections;
    }
}
