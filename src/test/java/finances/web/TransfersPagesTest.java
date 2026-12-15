package finances.web;

import static org.assertj.core.api.Assertions.assertThat;

import finances.accounts.AccountService;
import finances.accounts.DeliveredTransaction;
import finances.accounts.Kind;
import finances.accounts.Scope;
import finances.accounts.Source;
import finances.accounts.TransactionService;
import finances.accounts.TransactionStatus;
import finances.accounts.TransferService;
import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/** Pairing by hand, the proposed transfers and the overview notice (issue #148), through the real application. Fictional data only. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class TransfersPagesTest {

    private static final Path DATA = createTempDataFolder();
    private static final HttpClient CLIENT = HttpClient.newHttpClient();
    private static final String ENERGY_IBAN = "NL10SHOP0000000101";

    @DynamicPropertySource
    static void dataFolder(DynamicPropertyRegistry registry) {
        registry.add("finances.data-dir", DATA::toString);
    }

    private static Path createTempDataFolder() {
        try {
            return Files.createTempDirectory("finances-test-transfers");
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    @AfterAll
    static void removeDataFolder() throws IOException {
        try (Stream<Path> paths = Files.walk(DATA)) {
            paths.sorted(Comparator.reverseOrder()).forEach(path -> path.toFile().delete());
        }
    }

    @LocalServerPort
    int port;

    @Autowired
    AccountService accounts;

    @Autowired
    TransactionService transactions;

    @Autowired
    TransferService transfers;

    @Autowired
    finances.accounts.OwnIbanService ownIbans;

    @Autowired
    JdbcClient jdbc;

    private long current;
    private long savings;
    private long company;

    @BeforeEach
    void empty() {
        for (String table : List.of("own_iban", "transfer_rejection", "transfer_choice", "transaction_split_part", "transaction_split", "transaction_category",
                "transaction_review_skip", "transaction_note")) {
            jdbc.sql("delete from " + table).update();
        }
        jdbc.sql("update transactions set transfer_with = null").update();
        jdbc.sql("delete from transactions").update();
        current = accounts.addManual("Pair Current", Scope.PRIVATE, Kind.CURRENT, "").id();
        savings = accounts.addManual("Pair Savings", Scope.PRIVATE, Kind.SAVINGS, "").id();
        company = accounts.addManual("Pair Company", Scope.BUSINESS, Kind.CURRENT, "").id();
    }

    private HttpResponse<String> post(String path, Map<String, String> form) throws Exception {
        String body = form.entrySet().stream()
                .map(e -> URLEncoder.encode(e.getKey(), StandardCharsets.UTF_8) + "=" + URLEncoder.encode(e.getValue(), StandardCharsets.UTF_8))
                .collect(Collectors.joining("&"));
        return CLIENT.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
                .header("Content-Type", "application/x-www-form-urlencoded").POST(HttpRequest.BodyPublishers.ofString(body)).build(),
                HttpResponse.BodyHandlers.ofString());
    }

    private HttpResponse<String> get(String path) throws Exception {
        return CLIENT.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path)).build(), HttpResponse.BodyHandlers.ofString());
    }

    private void deliver(long to, long cents, String reference, LocalDate date) {
        transactions.deliver(to, Source.CSV, List.of(new DeliveredTransaction(date, null, cents, "EUR", "Sam Voorbeeld", null, "Move " + reference,
                TransactionStatus.BOOKED, reference, "raw")));
    }

    private long idOf(String reference) {
        return jdbc.sql("select id from transactions where reference = ?").param(reference).query(Long.class).single();
    }

    private static final LocalDate DAY = LocalDate.of(2026, 10, 10);

    /** A list-row date the way the page writes it: {@code 12 Oct}, with the year when it is not this year. */
    private static String shortDate(LocalDate date) {
        return date.format(java.time.format.DateTimeFormatter.ofPattern(date.getYear() == LocalDate.now().getYear() ? "d MMM" : "d MMM uuuu",
                java.util.Locale.ENGLISH));
    }

    @Test
    void theTransactionPageOffersTheCandidatesAndPairingMakesBothSidesATransferByHand() throws Exception {
        deliver(current, -10000, "P-OUT", DAY);
        deliver(savings, 10000, "P-IN", DAY.plusDays(2));
        deliver(savings, 10000, "P-FAR", DAY.plusDays(5));
        long out = idOf("P-OUT");
        long in = idOf("P-IN");

        String page = get("/transactions/" + out).body();

        assertThat(page).contains("id=\"transfer-candidates\"").contains("class=\"candidate-date\"").contains("class=\"candidate-amount\"").contains("Pair Savings").contains("€100.00").contains(shortDate(DAY.plusDays(2)))
                .contains("action=\"/transactions/" + out + "/transfer/pair\"").contains("name=\"with\" value=\"" + in + "\"")
                .doesNotContain(shortDate(DAY.plusDays(5)));

        HttpResponse<String> paired = post("/transactions/" + out + "/transfer/pair", Map.of("with", Long.toString(in)));

        assertThat(paired.statusCode()).isEqualTo(302);
        assertThat(paired.headers().firstValue("Location").orElse("")).endsWith("/transactions/" + out + "#transfer");
        String after = get("/transactions/" + out).body();
        assertThat(after).contains("Transfer to Pair Savings").contains("by hand").contains("Let the dashboard decide").doesNotContain("transfer-candidates");
        assertThat(get("/transactions/" + in).body()).contains("Transfer from Pair Current").contains("by hand");
        assertThat(get("/transactions?account=" + current + "&category=transfers").body()).contains("Transfer to Pair Savings");
    }

    @Test
    void aRowInARecognisedPairIsPairedWithAnotherRowFromItsPageInOneStep() throws Exception {
        long a = accounts.addManual("Re Current", Scope.PRIVATE, Kind.CURRENT, "NL12XMPL0000000071").id();
        long b = accounts.addManual("Re Savings", Scope.PRIVATE, Kind.SAVINGS, "NL12XMPL0000000072").id();
        transactions.deliver(a, Source.CSV, List.of(new DeliveredTransaction(DAY, null, -10000, "EUR", "Sam Voorbeeld", "NL12XMPL0000000072",
                "Move X-OUT", TransactionStatus.BOOKED, "X-OUT", "raw")));
        transactions.deliver(b, Source.CSV, List.of(new DeliveredTransaction(DAY.plusDays(1), null, 10000, "EUR", "Sam Voorbeeld", "NL12XMPL0000000071",
                "Move X-IN", TransactionStatus.BOOKED, "X-IN", "raw")));
        deliver(company, 10000, "X-OTHER", DAY.plusDays(2));
        transfers.recognise();
        long out = idOf("X-OUT");
        long in = idOf("X-IN");
        long other = idOf("X-OTHER");

        String page = get("/transactions/" + out).body();

        assertThat(page).contains("Transfer to Re Savings").contains("id=\"transfer-candidates\"").contains("id=\"transfer-candidates-replace\"")
                .contains("Pairing it with another one ends that pair").contains("Pair Company").contains("name=\"with\" value=\"" + other + "\"")
                .doesNotContain("name=\"with\" value=\"" + in + "\"");

        HttpResponse<String> paired = post("/transactions/" + out + "/transfer/pair", Map.of("with", Long.toString(other)));

        assertThat(paired.statusCode()).isEqualTo(302);
        assertThat(get("/transactions/" + out).body()).contains("Transfer to Pair Company").contains("by hand").doesNotContain("transfer-candidates-replace");
        // The old partner names an own account, so it is a transfer without a pair, and the page does not claim a pair or a hand choice for it.
        String old = get("/transactions/" + in).body();
        assertThat(old).doesNotContain("by hand").doesNotContain("Transfer from Re Current");
        assertThat(jdbc.sql("select transfer_with from transactions where id = ?").param(out).query(Long.class).single()).isEqualTo(other);
        assertThat(jdbc.sql("select count(*) from transfer_choice").query(Integer.class).single()).isEqualTo(2);
    }

    @Test
    void theTransactionsListMarksTheRowsOfAProposedTransferWithAWordAndALinkAndNothingElse() throws Exception {
        deliver(current, -10000, "M-OUT", DAY);
        deliver(savings, 10000, "M-IN", DAY.plusDays(1));
        deliver(current, -777, "M-LONE", DAY);
        long out = idOf("M-OUT");
        long in = idOf("M-IN");

        String page = get("/transactions").body();

        assertThat(page).contains("class=\"pending possible-transfer\" href=\"/transfers/proposals\">Possible transfer</a>");
        long marks = count(page, "class=\"pending possible-transfer\"");
        assertThat(get("/accounts/" + current).body()).doesNotContain("possible-transfer");
        assertThat(marks).as("one mark for each side of the proposal, and none for the lone row").isEqualTo(2);

        // Rejecting the pair removes the marks; a row that is no proposal never had one.
        assertThat(post("/transfers/proposals/reject", Map.of("out", Long.toString(out), "in", Long.toString(in))).statusCode()).isEqualTo(302);
        String after = get("/transactions").body();
        assertThat(after).doesNotContain("possible-transfer");

        // Undoing it brings them back; pairing makes the rows transfers and the mark goes for good.
        assertThat(post("/transfers/rejections/undo", Map.of("out", Long.toString(out), "in", Long.toString(in))).statusCode()).isEqualTo(302);
        assertThat(get("/transactions").body()).contains("possible-transfer");
        assertThat(post("/transactions/" + out + "/transfer/pair", Map.of("with", Long.toString(in))).statusCode()).isEqualTo(302);
        assertThat(get("/transactions").body()).doesNotContain("possible-transfer").contains("Transfer to Pair Savings");
    }

    @Test
    void aMoveToAnAccountWithoutAnIbanThatTheCounterpartyNameSaysIsProposedMarkedAndConfirmedByHand() throws Exception {
        // The bank shows an IBAN the dashboard does not know for "Pocket Fund", which has none here (issue #229). Accounts of earlier tests stay
        // in this shared database, so the name is one that no other account has.
        long pocket = accounts.addManual("Pocket Fund", Scope.PRIVATE, Kind.SAVINGS, "").id();
        transactions.deliver(current, Source.CSV, List.of(new DeliveredTransaction(DAY, null, -10000, "EUR", "Pocket Fund", ENERGY_IBAN, "Move N-OUT",
                TransactionStatus.BOOKED, "N-OUT", "raw")));
        deliver(pocket, 10000, "N-IN", DAY.plusDays(2));
        long out = idOf("N-OUT");
        long in = idOf("N-IN");

        String proposals = get("/transfers/proposals").body();
        assertThat(proposals).contains("From Pair Current, 10 October 2026").contains("To Pocket Fund, 12 October 2026").contains("action=\"/transfers/proposals/pair\"");
        assertThat(proposals).as("why it is proposed (issue #611)").contains("The name on the outgoing row says Pocket Fund.")
                .doesNotContain("only the amount and the dates match");
        assertThat(count(get("/transactions").body(), "class=\"pending possible-transfer\"")).isEqualTo(2);

        assertThat(post("/transfers/proposals/pair", Map.of("out", Long.toString(out), "in", Long.toString(in))).statusCode()).isEqualTo(302);

        assertThat(get("/transactions").body()).doesNotContain("possible-transfer");
        assertThat(jdbc.sql("select transfer_with from transactions where id = ?").param(out).query(Long.class).single()).isEqualTo(in);
        assertThat(jdbc.sql("select count(*) from transfer_choice").query(Integer.class).single()).isEqualTo(2);
    }

    private static long count(String text, String part) {
        return java.util.regex.Pattern.compile(java.util.regex.Pattern.quote(part)).matcher(text).results().count();
    }

    @Test
    void aPairByHandThatIsRefusedShowsWhyAndSavesNothing() throws Exception {
        deliver(current, -10000, "R-OUT", DAY);
        deliver(current, 10000, "R-SAME", DAY);
        deliver(savings, 9999, "R-OFF", DAY);
        long out = idOf("R-OUT");

        HttpResponse<String> same = post("/transactions/" + out + "/transfer/pair", Map.of("with", Long.toString(idOf("R-SAME"))));
        HttpResponse<String> off = post("/transactions/" + out + "/transfer/pair", Map.of("with", Long.toString(idOf("R-OFF"))));

        assertThat(same.statusCode()).isEqualTo(200);
        assertThat(same.body()).contains("A transfer needs two different accounts. Nothing was saved.");
        assertThat(off.body()).contains("These two are not the two sides of one move").contains("Nothing was saved.");
        assertThat(post("/transactions/" + out + "/transfer/pair", Map.of("with", "99999999")).statusCode()).isEqualTo(404);
        assertThat(post("/transactions/99999999/transfer/pair", Map.of("with", Long.toString(out))).statusCode()).isEqualTo(404);
        assertThat(jdbc.sql("select count(*) from transfer_choice").query(Integer.class).single()).isZero();
    }

    @Test
    void theOverviewNoticeAndThePageListAProposalAndPairingOrRejectingItAnswersIt() throws Exception {
        assertThat(get("/").body()).doesNotContain("id=\"transfer-proposals\"");
        assertThat(get("/transfers/proposals").body()).contains("Proposed transfers").contains("Nothing is proposed.").contains("You have not rejected any pair yet.");
        deliver(current, -10000, "Q-OUT", DAY);
        deliver(savings, 10000, "Q-IN", DAY.plusDays(1));
        deliver(company, -5000, "Q-BIZ", DAY);
        deliver(current, 5000, "Q-PRIV", DAY);
        long out = idOf("Q-OUT");
        long in = idOf("Q-IN");

        assertThat(get("/").body()).contains("id=\"transfer-proposals\"").contains("1 possible transfer to confirm").contains("href=\"/review/transfers\"");
        String page = get("/transfers/proposals").body();
        assertThat(page).contains("€100.00").contains("From Pair Current, 10 October 2026").contains("To Pair Savings, 11 October 2026")
                .contains("href=\"/transactions/" + out + "\"").contains("href=\"/transactions/" + in + "\"")
                .contains("action=\"/transfers/proposals/pair\"").contains("action=\"/transfers/proposals/reject\"").contains("Not a pair")
                .doesNotContain("€50.00").satisfies(PageAssertions.ONLY_THE_APP_SCRIPT);
        assertThat(page).contains("Neither row shows an IBAN or a name of an account; only the amount and the dates match.");
        assertThat(get("/transactions?category=transfers").body()).contains("href=\"/transfers/proposals\"");

        HttpResponse<String> rejected = post("/transfers/proposals/reject", Map.of("out", Long.toString(out), "in", Long.toString(in)));

        assertThat(rejected.statusCode()).isEqualTo(302);
        assertThat(get("/").body()).doesNotContain("id=\"transfer-proposals\"");
        String after = get("/transfers/proposals").body();
        assertThat(after).contains("Nothing is proposed.").contains("Propose again").contains("action=\"/transfers/rejections/undo\"");
        assertThat(post("/transfers/rejections/undo", Map.of("out", Long.toString(out), "in", Long.toString(in))).statusCode()).isEqualTo(302);
        assertThat(get("/").body()).contains("1 possible transfer to confirm");

        assertThat(post("/transfers/proposals/pair", Map.of("out", Long.toString(out), "in", Long.toString(in))).statusCode()).isEqualTo(302);
        assertThat(get("/").body()).doesNotContain("id=\"transfer-proposals\"");
        assertThat(get("/transactions/" + out).body()).contains("Transfer to Pair Savings");
    }

    @Test
    void aStaleAnswerShowsTheProposalsPageWithAnErrorAndSavesNothing() throws Exception {
        deliver(current, -10000, "S-OUT", DAY);
        deliver(savings, 10000, "S-IN", DAY.plusDays(1));
        long out = idOf("S-OUT");
        long in = idOf("S-IN");
        HttpResponse<String> reversed = post("/transfers/proposals/reject", Map.of("out", Long.toString(in), "in", Long.toString(out)));

        assertThat(reversed.statusCode()).isEqualTo(200);
        assertThat(reversed.body()).contains("Nothing was saved.");
        assertThat(post("/transfers/proposals/pair", Map.of("out", Long.toString(out), "in", "99999999")).statusCode()).isEqualTo(404);
        assertThat(jdbc.sql("select count(*) from transfer_rejection").query(Integer.class).single()).isZero();
    }

    // ----- own IBANs without an account (issue #149)

    @Test
    void theOwnIbansPageListsAddsAndRemovesEntriesAndTheTransactionShowsTheTransfer() throws Exception {
        assertThat(get("/accounts").body()).contains("href=\"/transfers/own-ibans\"");
        assertThat(get("/transfers/proposals").body()).contains("href=\"/transfers/own-ibans\"");
        String empty = get("/transfers/own-ibans").body();
        assertThat(empty).contains("Own IBANs without an account").contains("No own IBANs yet.").contains("action=\"/transfers/own-ibans\"");
        assertThat(jdbc.sql("select count(*) from own_iban").query(Integer.class).single()).isZero();
        transactions.deliver(current, Source.CSV, List.of(new DeliveredTransaction(DAY, null, -10000, "EUR", "Sam Voorbeeld", "NL67XMPL0000000004",
                "Move O-OUT", TransactionStatus.BOOKED, "O-OUT", "raw"), new DeliveredTransaction(DAY.plusDays(1), null, 2500, "EUR",
                "Sam Voorbeeld", "NL67XMPL0000000004", "Move O-IN", TransactionStatus.BOOKED, "O-IN", "raw")));
        long out = idOf("O-OUT");
        long in = idOf("O-IN");
        assertThat(get("/transactions/" + out).body()).doesNotContain("Transfer to Old savings");

        HttpResponse<String> added = post("/transfers/own-ibans", Map.of("iban", " nl67 xmpl 0000 0000 04 ", "name", "Old savings", "scope", "private"));

        assertThat(added.statusCode()).isEqualTo(302);
        String page = get("/transfers/own-ibans").body();
        assertThat(page).contains("Old savings").contains("NL67XMPL0000000004").contains("Private").doesNotContain("No own IBANs yet.");
        assertThat(get("/transactions/" + out).body()).contains("Transfer to Old savings");
        assertThat(get("/transactions/" + in).body()).contains("Transfer from Old savings");
        assertThat(get("/transactions?account=" + current).body()).contains("2 transfers, not in the sums");
        long id = jdbc.sql("select id from own_iban").query(Long.class).single();
        assertThat(page).contains("action=\"/transfers/own-ibans/" + id + "/remove\"")
                .contains("aria-label=\"Remove Old savings\"");

        assertThat(post("/transfers/own-ibans/" + id + "/remove", Map.of()).statusCode()).isEqualTo(302);

        assertThat(get("/transfers/own-ibans").body()).contains("No own IBANs yet.");
        assertThat(get("/transactions/" + out).body()).doesNotContain("Transfer to Old savings");
        assertThat(post("/transfers/own-ibans/" + id + "/remove", Map.of()).statusCode()).isEqualTo(404);
    }

    @Test
    void removingOrChangingAnEntryThatWouldFreeARowWithAChoiceOfAnotherScopeIsRefusedWithTheRowsListed() throws Exception {
        post("/transfers/own-ibans", Map.of("iban", "NL67XMPL0000000004", "name", "Old savings", "scope", "business"));
        transactions.deliver(company, Source.CSV, List.of(new DeliveredTransaction(DAY, null, -10000, "EUR", "Sam Voorbeeld", "NL67XMPL0000000004",
                "Move B-OUT", TransactionStatus.BOOKED, "B-OUT", "raw")));
        transfers.recognise();
        long row = idOf("B-OUT");
        long entry = jdbc.sql("select id from own_iban").query(Long.class).single();
        long privateCategory = jdbc.sql("select id from category where scope = 'private' limit 1").query(Long.class).single();
        jdbc.sql("insert into transaction_category (transaction_id, category_id, set_at) values (?, ?, '2026-10-11T10:00:00Z')").params(row, privateCategory).update();
        assertThat(jdbc.sql("select is_transfer from transactions where id = ?").param(row).query(Integer.class).single()).isEqualTo(1);

        HttpResponse<String> changed = post("/transfers/own-ibans/" + entry, Map.of("name", "Old savings", "scope", "private"));
        HttpResponse<String> removed = post("/transfers/own-ibans/" + entry + "/remove", Map.of());

        for (HttpResponse<String> refused : List.of(changed, removed)) {
            assertThat(refused.statusCode()).isEqualTo(400);
            assertThat(refused.body()).contains("Nothing was changed").contains("id=\"own-iban-block\"").contains("href=\"/transactions/" + row + "\"");
        }
        assertThat(jdbc.sql("select scope from own_iban where id = ?").param(entry).query(String.class).single()).isEqualTo("business");
        assertThat(jdbc.sql("select is_transfer from transactions where id = ?").param(row).query(Integer.class).single()).isEqualTo(1);

        jdbc.sql("delete from transaction_category").update();
        assertThat(post("/transfers/own-ibans/" + entry + "/remove", Map.of()).statusCode()).isEqualTo(302);
        assertThat(jdbc.sql("select count(*) from own_iban").query(Integer.class).single()).isZero();
    }

    @Test
    void anEntryIsEditedOnItsOwnPageWithoutRemovingItAndARefusalKeepsWhatWasTyped() throws Exception {
        post("/transfers/own-ibans", Map.of("iban", "NL67XMPL0000000004", "name", "Old savings", "scope", "private"));
        long id = jdbc.sql("select id from own_iban").query(Long.class).single();

        String list = get("/transfers/own-ibans").body();
        assertThat(list).contains("href=\"/transfers/own-ibans/" + id + "/edit\"").contains("aria-label=\"Edit Old savings\"");
        String form = get("/transfers/own-ibans/" + id + "/edit").body();
        assertThat(form).contains("Edit an own IBAN").contains("NL67XMPL0000000004").contains("value=\"Old savings\"")
                .contains("action=\"/transfers/own-ibans/" + id + "\"").contains("href=\"/transfers/own-ibans\"");

        HttpResponse<String> refused = post("/transfers/own-ibans/" + id, Map.of("name", " ", "scope", "business"));
        assertThat(refused.statusCode()).isEqualTo(200);
        assertThat(refused.body()).contains("Give the IBAN a name. Nothing was saved.").contains("aria-invalid=\"true\"");
        assertThat(jdbc.sql("select name from own_iban").query(String.class).single()).isEqualTo("Old savings");

        HttpResponse<String> saved = post("/transfers/own-ibans/" + id, Map.of("name", "Rainy day", "scope", "business"));
        assertThat(saved.statusCode()).isEqualTo(302);
        assertThat(get("/transfers/own-ibans").body()).contains("Rainy day").contains("NL67XMPL0000000004").contains("Business").doesNotContain("Old savings");
        assertThat(jdbc.sql("select count(*) from own_iban").query(Long.class).single()).isEqualTo(1);
        assertThat(get("/transfers/own-ibans/" + (id + 99) + "/edit").statusCode()).isEqualTo(404);
        assertThat(post("/transfers/own-ibans/" + (id + 99), Map.of("name", "Rainy day", "scope", "business")).statusCode()).isEqualTo(404);
    }

    @Test
    void aRefusedEntryShowsWhyKeepsWhatWasTypedAndStoresNothing() throws Exception {
        HttpResponse<String> invalid = post("/transfers/own-ibans", Map.of("iban", "nonsense", "name", "Old savings", "scope", "private"));
        HttpResponse<String> blank = post("/transfers/own-ibans", Map.of("iban", "NL67XMPL0000000004", "name", " ", "scope", "private"));
        HttpResponse<String> scope = post("/transfers/own-ibans", Map.of("iban", "NL67XMPL0000000004", "name", "Old savings", "scope", "family"));
        long account = accounts.addManual("Pair Linked", Scope.PRIVATE, Kind.SAVINGS, "NL24XMPL0000000002").id();
        HttpResponse<String> linked = post("/transfers/own-ibans", Map.of("iban", "NL24XMPL0000000002", "name", "Linked", "scope", "private"));

        assertThat(invalid.statusCode()).isEqualTo(200);
        assertThat(invalid.body()).contains("That is not a valid IBAN. Nothing was saved.").contains("value=\"nonsense\"");
        assertThat(blank.body()).contains("Give the IBAN a name. Nothing was saved.");
        assertThat(scope.body()).contains("Choose private or business. Nothing was saved.");
        assertThat(linked.body()).contains("use the account instead");
        assertThat(jdbc.sql("select count(*) from own_iban").query(Integer.class).single()).isZero();
        jdbc.sql("update account set iban = null where id = ?").param(account).update();
    }

    // ----- the To do tab answers them (issue #743)

    private static String location(HttpResponse<String> response) {
        return response.headers().firstValue("Location").orElse("");
    }

    @Test
    void theToDoTabShowsEachProposalAsACardAndPairingFromItComesBackToTheTab() throws Exception {
        deliver(current, -10000, "T-OUT", DAY);
        deliver(savings, 10000, "T-IN", DAY.plusDays(1));
        deliver(current, -2500, "T-OUT2", DAY);
        deliver(savings, 2500, "T-IN2", DAY.plusDays(1));
        long out = idOf("T-OUT");
        long in = idOf("T-IN");

        String tab = get("/review/transfers").body();

        assertThat(tab).contains("2 possible transfers to confirm").contains("€100.00").contains("€25.00").contains("From Pair Current, 10 October 2026")
                .contains("To Pair Savings, 11 October 2026").contains("href=\"/transactions/" + out + "\"").contains("href=\"/transactions/" + in + "\"")
                .contains("action=\"/transfers/proposals/pair\"").contains("action=\"/transfers/proposals/reject\"").contains(">Pair<").contains(">Not a pair<")
                .contains("name=\"from\" value=\"todo\"").doesNotContain("Look at the possible transfers").satisfies(PageAssertions.ONLY_THE_APP_SCRIPT);
        assertThat(count(tab, "href=\"/transfers/proposals\"")).isEqualTo(1);
        assertThat(count(tab, "class=\"decision-card transfer-proposal\"")).isEqualTo(2);
        assertThat(count(tab, "class=\"filled\"")).as("one filled button per card").isEqualTo(2);

        HttpResponse<String> paired = post("/transfers/proposals/pair", Map.of("out", Long.toString(out), "in", Long.toString(in), "from", "todo"));

        assertThat(paired.statusCode()).isEqualTo(302);
        assertThat(location(paired)).endsWith("/review/transfers");
        assertThat(jdbc.sql("select transfer_with from transactions where id = ?").param(out).query(Long.class).single()).isEqualTo(in);
        assertThat(get("/review/transfers").body()).contains("1 possible transfer to confirm");
    }

    @Test
    void rejectingFromTheToDoTabComesBackToItAndAnAnswerWithoutFromKeepsItsOldRedirect() throws Exception {
        deliver(current, -10000, "U-OUT", DAY);
        deliver(savings, 10000, "U-IN", DAY.plusDays(1));
        long out = idOf("U-OUT");
        long in = idOf("U-IN");

        HttpResponse<String> other = post("/transfers/proposals/reject", Map.of("out", Long.toString(out), "in", Long.toString(in), "from", "elsewhere"));
        assertThat(other.statusCode()).isEqualTo(302);
        assertThat(location(other)).endsWith("/transfers/proposals");
        post("/transfers/rejections/undo", Map.of("out", Long.toString(out), "in", Long.toString(in)));

        HttpResponse<String> rejected = post("/transfers/proposals/reject", Map.of("out", Long.toString(out), "in", Long.toString(in), "from", "todo"));

        assertThat(location(rejected)).endsWith("/review/transfers");
        assertThat(get("/review/transfers").body()).contains("No possible transfers wait for you.").doesNotContain("transfer-proposal\"");
    }

    @Test
    void aRefusedAnswerFromTheToDoTabIsShownOnTheTabAndStoresNothing() throws Exception {
        deliver(current, -10000, "V-OUT", DAY);
        deliver(savings, 10000, "V-IN", DAY.plusDays(1));
        long out = idOf("V-OUT");
        long in = idOf("V-IN");

        HttpResponse<String> reversed = post("/transfers/proposals/reject", Map.of("out", Long.toString(in), "in", Long.toString(out), "from", "todo"));

        assertThat(reversed.statusCode()).isEqualTo(400);
        assertThat(reversed.body()).contains("class=\"todo-tab\"").contains("Nothing was saved.");
        assertThat(jdbc.sql("select count(*) from transfer_rejection").query(Integer.class).single()).isZero();
    }

    @Test
    void aRefusedAnswerWithoutFromIsStillShownOnTheProposalsPage() throws Exception {
        deliver(current, -10000, "W-OUT", DAY);
        deliver(savings, 10000, "W-IN", DAY.plusDays(1));
        long out = idOf("W-OUT");
        long in = idOf("W-IN");

        HttpResponse<String> reversed = post("/transfers/proposals/reject", Map.of("out", Long.toString(in), "in", Long.toString(out)));

        assertThat(reversed.statusCode()).isEqualTo(200);
        assertThat(reversed.body()).contains("Nothing was saved.").doesNotContain("class=\"todo-tab\"");
    }

    @Test
    void aRefusedAnswerOnTheTabShowsTheCardsThatAreLeftAndTheEmptySentenceWhenNoneIs() throws Exception {
        deliver(current, -10000, "L-OUT", DAY);
        deliver(savings, 10000, "L-IN", DAY.plusDays(1));
        long out = idOf("L-OUT");
        long in = idOf("L-IN");

        HttpResponse<String> withCard = post("/transfers/proposals/reject", Map.of("out", Long.toString(in), "in", Long.toString(out), "from", "todo"));
        assertThat(withCard.statusCode()).isEqualTo(400);
        assertThat(withCard.body()).contains("Nothing was saved.").contains("decision-card");

        assertThat(post("/transfers/proposals/pair", Map.of("out", Long.toString(out), "in", Long.toString(in), "from", "todo")).statusCode()).isEqualTo(302);
        HttpResponse<String> none = post("/transfers/proposals/pair", Map.of("out", Long.toString(out), "in", Long.toString(in), "from", "todo"));
        assertThat(none.statusCode()).isEqualTo(400);
        assertThat(none.body()).contains("class=\"todo-tab\"").contains("No possible transfers wait for you.").doesNotContain("decision-card");
    }

    @Test
    void pairingByHandFromToDoReturnsToTheNextCardAndOtherwiseStaysOnThePage() throws Exception {
        deliver(current, -10000, "TD-OUT", DAY);
        deliver(savings, 10000, "TD-IN", DAY.plusDays(1));
        deliver(current, -5000, "TD-OUT2", DAY);
        deliver(savings, 5000, "TD-IN2", DAY.plusDays(1));
        long out = idOf("TD-OUT");
        long out2 = idOf("TD-OUT2");

        HttpResponse<String> paired = post("/transactions/" + out + "/transfer/pair",
                Map.of("with", Long.toString(idOf("TD-IN")), "from", "todo", "at", "2"));

        assertThat(paired.statusCode()).isEqualTo(302);
        assertThat(paired.headers().firstValue("Location").orElse("")).endsWith("/review?view=one&at=3&done=" + out);
        HttpResponse<String> plain = post("/transactions/" + out2 + "/transfer/pair", Map.of("with", Long.toString(idOf("TD-IN2")), "at", "2"));
        assertThat(plain.headers().firstValue("Location").orElse("")).endsWith("/transactions/" + out2 + "#transfer");
    }
}
