package finances.dev;

import static org.assertj.core.api.Assertions.assertThat;

import finances.accounts.DeliveredTransaction;
import finances.accounts.FixedCostProposalService;
import finances.accounts.TransferService;
import finances.sync.AfterTaxService;
import finances.sync.BusinessFixedCostsService;
import finances.sync.FakeBusinessFixedCostsSource;
import finances.sync.FakeEnableBanking;
import finances.sync.FakeAfterTaxSource;
import finances.sync.FakeNtfy;
import finances.sync.FakePrivateExpensesSource;
import finances.sync.PrivateExpensesService;
import finances.testing.StaleSign;
import finances.testing.TemporaryDataFolder;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.ApplicationContext;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * The demo data folder (issue #111): the fictional set fills an empty folder through the services, every page then answers, and what
 * the ui-checker looks for is there (a stale mark, the business number with its age, the review inbox, a proposal, a transfer, the
 * worst cases). The set uses only names and IBANs of the fictional table of AGENTS.md, and nothing is reached beyond this machine.
 */
@ExtendWith(TemporaryDataFolder.RemovedAfterTheContext.class)
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@DirtiesContext
class DemoDataTest {

    private static final Path DATA = TemporaryDataFolder.create("finances-test-demo");
    private static FakeAfterTaxSource source;
    private static FakeEnableBanking bank;
    private static FakeNtfy ntfy;
    private static FakeBusinessFixedCostsSource costs;
    private static FakePrivateExpensesSource expenses;
    private static final HttpClient CLIENT = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER).build();

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) throws Exception {
        Files.createDirectories(DATA.resolve("secrets"));
        Files.writeString(DATA.resolve("secrets").resolve("after-tax-token"), DemoApplication.TOKEN + "\n");
        bank = new FakeEnableBanking();
        bank.install(DATA, false);
        source = new FakeAfterTaxSource();
        source.answer(FakeAfterTaxSource.valid(java.time.Instant.now()));
        ntfy = new FakeNtfy();
        costs = new FakeBusinessFixedCostsSource();
        costs.answerCosts(java.time.Instant.now(), DemoApplication.demoCosts());
        expenses = new FakePrivateExpensesSource();
        expenses.answerExpenses(java.time.Instant.now(), DemoApplication.demoExpenses());
        registry.add("finances.data-dir", DATA::toString);
        registry.add("finances.sync.enabled", () -> "false");
        registry.add("finances.outbound.enable-banking.base-url", bank::baseUrl);
        registry.add("finances.sync.redirect-url", () -> "http://127.0.0.1:8080/settings/bank/callback");
        registry.add("finances.outbound.after-tax.url", source::url);
        registry.add("finances.outbound.ntfy.url", ntfy::url);
        registry.add("finances.outbound.business-fixed-costs.url", costs::url);
        registry.add("finances.outbound.private-expenses.url", expenses::url);
    }

    @AfterAll
    static void closeTheFakes() {
        bank.close();
        source.close();
        ntfy.close();
        costs.close();
        expenses.close();
        // The data folder is removed by TemporaryDataFolder.RemovedAfterTheContext, once Spring has closed the application (issue #735).
    }

    /** For the folders of the demo's own process, deleted after that process has ended. */
    private static void delete(Path folder) throws IOException {
        try (Stream<Path> paths = Files.walk(folder)) {
            paths.sorted(Comparator.reverseOrder()).forEach(path -> path.toFile().delete());
        }
    }

    private static boolean filled;
    private static DemoBank.Linked linked;
    private static long everydayTransactionsBeforeLink;

    @LocalServerPort
    int port;

    @Autowired
    ApplicationContext context;

    @Autowired
    JdbcClient jdbc;

    @Autowired
    java.time.Clock clock;

    @Autowired
    FixedCostProposalService proposals;

    @Autowired
    TransferService transfers;

    @Autowired
    AfterTaxService afterTax;

    @Autowired
    BusinessFixedCostsService businessFixedCosts;

    @Autowired
    PrivateExpensesService privateExpenses;

    private void fillOnce() {
        if (!filled) {
            DemoData.fill(context);
            afterTax.test();
            businessFixedCosts.test();
            privateExpenses.test();
            everydayTransactionsBeforeLink = jdbc.sql("select count(*) from transactions t join account a on a.id = t.account_id where a.iban = ?")
                    .param(DemoData.PRIVATE_CURRENT_IBAN).query(Long.class).single();
            linked = DemoBank.link(context, bank);
            filled = true;
        }
    }

    /** {@code 5 January 2027}, as the pages write a date in a sentence (issue #736). */
    private static String longDate(java.time.LocalDate date) {
        return date.format(java.time.format.DateTimeFormatter.ofPattern("d MMMM uuuu", java.util.Locale.ENGLISH));
    }

    private String page(String path) throws Exception {
        HttpResponse<String> response = CLIENT.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path)).build(),
                HttpResponse.BodyHandlers.ofString());
        assertThat(response.statusCode()).as(path).isEqualTo(200);
        assertThat(response.body()).as(path).doesNotContain("Something went wrong");
        return response.body();
    }

    @Test
    void everyPageAnswersAndShowsWhatTheCheckersLookFor() throws Exception {
        fillOnce();
        long account = jdbc.sql("select min(id) from account").query(Long.class).single();
        long transaction = jdbc.sql("select min(id) from transactions").query(Long.class).single();

        String overview = page("/");
        assertThat(overview).contains("may be out of date").contains(StaleSign.SIGN).containsPattern("\\d+ transactions to categorise");
        assertThat(page("/?scope=business")).contains("Business available").contains("€12,195.00");
        // Issue #657: the ended consent of the business account (#617) is a Needs you item with Renew, next to the one that ends soon.
        assertThat(overview).contains("The consent for Example Bank has expired").containsPattern("/settings/bank/consents/\\d+/renew");
        assertThat(page("/build-up/private")).contains("Everyday (Example Bank)");
        assertThat(page("/build-up/business")).contains("as of");
        assertThat(page("/accounts")).contains("Everyday (Example Bank)");
        page("/accounts/" + account);
        assertThat(page("/transactions")).contains("Corner Grocery");
        page("/transactions/" + transaction);
        assertThat(page("/reservations")).contains("Holiday").contains("Accountant");
        // Issue #55: the booked 240.00 premium is proposed for the reservation of the same amount, as a proposal and nothing closed.
        assertThat(page("/reservations")).contains("Example Insurance yearly").contains("Looks paid").contains("€240.00 on " + finances.testing.ShownDates.shortDate(java.time.LocalDate.now(clock).minusDays(2), java.time.LocalDate.now(clock)))
                .contains("Close against it");
        assertThat(page("/goals")).contains("New bike").contains("Holiday fund").contains("Pension top-up").contains("Winter tyres")
                .contains("Past its target date").contains("Reached goals");
        assertThat(page("/fixed-costs")).contains("Example Landlord").contains("From the bookkeeping tool").contains("Office rent")
                .contains("Example Telecom").contains("Liability insurance");
        // Issue #727: the fixed costs found in the transactions are on their own page, which the list links to.
        assertThat(page("/fixed-costs")).contains("href=\"/fixed-costs/proposals\"");
        assertThat(page("/fixed-costs/proposals")).contains("Example Gym");
        assertThat(page("/fixed-costs")).as("the cost marked by hand as a transfer (issue #664) shows the word").contains("Savings jar")
                .contains("Transfer to your own account");
        assertThat(overview).contains("id=\"business-fixed-costs-coming\"").contains("(bookkeeping tool)").contains("Office rent");
        assertThat(page("/income")).contains("Salary");
        assertThat(page("/advances")).contains("Owed to you").contains("€40.00").contains("Robin Example").contains("Alex Sample").contains("of €30.00");
        assertThat(page("/budgets")).contains("Groceries").contains("Eating out").contains("Subscriptions").contains("Near the limit");
        assertThat(overview).contains("id=\"budget-attention\"").contains("Groceries");
        assertThat(page("/categories")).contains("Groceries");
        assertThat(page("/rules")).contains("Corner Grocery");
        assertThat(page("/review?view=one")).contains("Filed automatically: 2").contains("Not right?");
        assertThat(page("/review?view=list")).contains("Example Insurance").contains("Accept suggestion: Insurance").contains("Accept all suggestions on this page");
        long student = jdbc.sql("select id from account where name like 'Student loan%'").query(Long.class).single();
        assertThat(page("/accounts/" + student)).contains("Kind of debt: Student loan").contains("Paid off in")
                .contains("differs from what the calculation expected").contains("Interest in ");
        assertThat(page("/accounts/" + student + "/setup")).contains("paused: no payment");
        // Issue #287: the demo loan has three confirmed payments, one suggestion, a balance for today and the month without a link named
        long loan = jdbc.sql("select id from account where name like 'Loan (%'").query(Long.class).single();
        assertThat(page("/accounts/" + loan)).contains("Calculated for today").contains("Linked payments (3)").contains("Suggested payments")
                .contains("the monthly payment of the terms is assumed");
        assertThat(page("/runway")).contains("Savings (Sample Savings Bank)").contains("estimate");
        assertThat(overview).contains("id=\"runway-line\"");
        assertThat(page("/wealth")).contains("Net worth today").contains("class=\"line-chart\"").contains("id=\"wealth-investments\"").contains("id=\"wealth-debts\"")
                .contains("id=\"wealth-runway\"").contains("New bike").contains("Holiday fund").contains("Pension top-up").doesNotContain("Winter tyres");
        page("/settings/sources");
    }

    /**
     * Issue #656: every account in use of the full demo has had a delivery, so the blocks that rest on transactions (fixed costs still to
     * come, budgets, income) date themselves by the oldest delivery instead of saying that none arrived. The two debt accounts of the demo
     * hold no transactions of their own, but the overview reads one delivery date per account and they must have one.
     */
    @Test
    void everyAccountOfTheDemoHasHadADeliveryAndTheOverviewSaysSo() throws Exception {
        fillOnce();
        assertThat(jdbc.sql("select name from account where archived = 0 and transactions_delivered_at is null").query(String.class).list())
                .isEmpty();
        assertThat(page("/")).doesNotContain("No transactions delivered yet");
    }

    /** The pages of the full demo that the page checks walk: the lists, one of each kind of row, the forms and the settings (issues #317, #736). */
    private List<String> pagesToWalk() {
        fillOnce();
        long account = jdbc.sql("select min(id) from account").query(Long.class).single();
        // Issue #187: the first account is the one the demo bank feeds, and a bank account takes no file; the import page is another account's.
        long importAccount = jdbc.sql("select min(id) from account where source = 'csv'").query(Long.class).single();
        long transaction = jdbc.sql("select min(id) from transactions").query(Long.class).single();
        long shop = jdbc.sql("select max(t.id) from transactions t join account a on a.id = t.account_id where a.scope = 'private' and t.amount_cents < 0 and t.is_transfer = 0"
                + " and t.counterparty_name is not null").query(Long.class).single();
        long fixedCost = jdbc.sql("select min(id) from fixed_cost").query(Long.class).single();
        long incomeSource = jdbc.sql("select min(id) from income_source where builtin is null").query(Long.class).single();
        long reservation = jdbc.sql("select min(id) from reservation").query(Long.class).single();
        long goal = jdbc.sql("select min(id) from savings_goal").query(Long.class).single();
        long category = jdbc.sql("select min(id) from category").query(Long.class).single();
        long rule = jdbc.sql("select min(id) from category_rule").query(Long.class).single();
        List<String> paths = List.of("/", "/build-up/private", "/build-up/business", "/accounts", "/accounts/new", "/accounts/" + account,
                "/accounts/" + account + "/edit", "/accounts/" + account + "/transactions", "/accounts/" + account + "/balances",
                "/accounts/" + account + "/setup", "/accounts/" + importAccount + "/import", "/transactions", "/transactions/" + transaction,
                "/transactions/" + transaction + "/split", "/transactions/" + transaction + "/payback", "/review", "/review/accept-all", "/reservations", "/reservations/new",
                "/reservations/" + reservation + "/edit", "/reservations/" + reservation + "/close", "/fixed-costs", "/fixed-costs/new",
                "/fixed-costs/" + fixedCost + "/edit", "/income", "/income/new", "/income/" + incomeSource + "/edit", "/advances", "/budgets", "/budgets/new",
                "/forecast", "/monthly-review", "/spending?category=none", "/spending/payees", "/spending/payee?of=" + shop, "/yearly-review", "/wealth", "/goals", "/goals/" + goal + "/edit", "/runway", "/categories",
                "/categories/" + category + "/merge", "/rules", "/rules/new", "/rules/" + rule + "/edit", "/history-cleanup",
                "/transfers/proposals", "/transfers/own-ibans", "/settings/sources", "/settings/notifications", "/settings/backup", "/settings/assistant", "/settings/appearance", "/settings/bank/link", "/settings/bank/link?country=NL", "/settings/bank/consents/" + linked.personal().consentId(),
                "/settings/bank/consents/" + linked.business().consentId());
        List<String> every = new ArrayList<>(paths);
        every.addAll(moreGetPages(account));
        return every;
    }

    /**
     * The other pages that answer a GET (issue #731: every one of them, except the ones in {@code docs/decisions/731-accessibility-guards.md}). The ids come from the
     * demo's tables, or from a link on a page that is already walked, so a page that cannot be reached from the full demo fails here instead of dropping out.
     */
    private List<String> moreGetPages(long account) {
        try {
            long fixedCost = jdbc.sql("select min(id) from fixed_cost").query(Long.class).single();
            long ownIban = jdbc.sql("select min(id) from own_iban").query(Long.class).single();
            long builtInIncome = jdbc.sql("select min(id) from income_source where builtin is not null").query(Long.class).single();
            long balance = jdbc.sql("select min(id) from balance where account_id = ?").param(account).query(Long.class).single();
            long rule = jdbc.sql("select min(id) from category_rule").query(Long.class).single();
            long investment = jdbc.sql("select account_id from investment_flow order by id limit 1").query(Long.class).single();
            long flow = jdbc.sql("select min(id) from investment_flow where account_id = ?").param(investment).query(Long.class).single();
            long debt = jdbc.sql("select account_id from debt_terms order by id limit 1").query(Long.class).single();
            long terms = jdbc.sql("select min(id) from debt_terms where account_id = ?").param(debt).query(Long.class).single();
            long bookkeeping = jdbc.sql("select min(id) from account where source = 'bookkeeping'").query(Long.class).single();
            String review = page("/review?view=list");
            String cleanup = page("/history-cleanup");
            String advances = page("/advances");
            return List.of("/settings/sources?tab=bank", "/settings/after-tax/old-history/remove", "/settings/private-expenses/old-source/another",
                    "/review?view=list", "/review/transfers", "/review/fixed-costs", "/review/income", "/review/several", "/splits/review",
                    firstLink(review, "/review/counterparty/\\d+"), firstLink(cleanup, "/history-cleanup/group/\\d+"),
                    firstLink(advances, "/advances/\\d+/payback"), firstLink(advances, "/advances/\\d+/write-off"),
                    "/fixed-costs/" + fixedCost, "/fixed-costs/proposals", "/fixed-costs/categories", "/fixed-costs/" + fixedCost + "/match",
                    "/income/proposals", "/income/" + builtInIncome + "/rename",
                    "/rules/apply", "/rules/clear-limits", "/rules/" + rule + "/delete", "/transfers/own-ibans/" + ownIban + "/edit",
                    "/accounts/" + bookkeeping + "/rename",
                    "/accounts/" + account + "/balances/" + balance + "/edit", "/accounts/" + investment + "/flows/" + flow + "/edit",
                    "/accounts/" + debt + "/terms/" + terms + "/edit");
        } catch (Exception e) {
            throw new AssertionError("a page of the full demo could not be found: " + e, e);
        }
    }

    private static String firstLink(String page, String pattern) {
        Matcher link = Pattern.compile("href=\"(" + pattern + ")[\"?#]").matcher(page);
        assertThat(link.find()).as("a link to " + pattern + " on a page of the demo").isTrue();
        return link.group(1);
    }

    /** Issue #317: what a rendered page must have for a screen reader and a keyboard; the rules are in {@code docs/decisions/317-accessibility-pass.md}. */
    @Test
    void everyPageHasOneHeadingTheLandmarksInOrderAndNoSkippedHeadingLevel() throws Exception {
        List<String> paths = pagesToWalk();
        List<String> found = new ArrayList<>();
        for (String path : paths) {
            found.addAll(PageStructure.problems(path, page(path)));
        }
        HttpResponse<String> missing = CLIENT.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/no-such-page"))
                .header("Accept", "text/html").build(),
                HttpResponse.BodyHandlers.ofString());
        found.addAll(PageStructure.problems("the error page", missing.body()));
        assertThat(found).as("pages that break the landmarks, the headings or a text alternative").isEmpty();
    }

    /** {@code docs/decisions/main-currency.md}: in an installation in dollars no page says a word about the euro, and the amounts carry the other sign. */
    @Test
    void everyPageOfAnInstallationInAnotherCurrencyShowsThatCurrencyOnly() throws Exception {
        List<String> paths = pagesToWalk();
        // The services refuse this once there are amounts, so the test sets the database of the demo by hand.
        switchCurrency("USD");
        try {
            Pattern euro = Pattern.compile("€|\\b[Ee]uros?\\b|\\bEUR\\b");
            List<String> found = new ArrayList<>();
            for (String path : paths) {
                if (path.startsWith("/settings/bank/consents/")) {
                    continue; // names the currency of each account of the bank, and that one is the euro
                }
                Matcher left = euro.matcher(page(path).replaceAll("(?s)<option.*?</option>", ""));
                if (left.find()) {
                    found.add(path + ": " + left.group());
                }
            }
            assertThat(found).as("pages that still speak of the euro").isEmpty();
            assertThat(page("/")).contains("$");
            assertThat(page("/goals")).contains("Target (USD, without a sign)");
            assertThat(page("/settings/appearance")).contains("Every amount is in US Dollar (USD).");
        } finally {
            switchCurrency("EUR");
        }
        assertThat(page("/")).contains("€");
    }

    /** {@code docs/decisions/languages.md}: in another language no page misses a text, keeps an English one, or writes an amount or a date the English way. */
    @Test
    void everyPageOfAnInstallationInAnotherLanguageIsWhollyInThatLanguage() throws Exception {
        List<String> paths = pagesToWalk();
        String before = jdbc.sql("select language from appearance").query(String.class).single();
        java.util.ResourceBundle english = java.util.ResourceBundle.getBundle("messages", java.util.Locale.ROOT);
        try {
            for (finances.money.Language language : List.of(finances.money.Language.DUTCH, finances.money.Language.SPANISH)) {
                // Only the setting: the names in the demo stay as they are, so a page can still be asked for one of them.
                jdbc.sql("update appearance set language = ?").param(language.code()).update();
                java.util.ResourceBundle texts = java.util.ResourceBundle.getBundle("messages", language.locale());
                java.util.Set<String> own = new java.util.HashSet<>();
                java.util.Set<String> onlyEnglish = new java.util.HashSet<>();
                for (String key : java.util.Collections.list(english.getKeys())) {
                    own.add(texts.getString(key).strip());
                    if (!key.startsWith("builtin.") && english.getString(key).strip().contains(" ")) {
                        onlyEnglish.add(english.getString(key).strip());
                    }
                }
                onlyEnglish.removeAll(own);
                Pattern wrong = Pattern.compile("\\?\\?[A-Za-z0-9_.-]+\\?\\?|€\\d|\\d,\\d{3}\\b|(?<![\\d.])\\d+\\.\\d{1,2}(?![\\d.])|\\b\\d{1,2} (January|February|March|May|June|July|October|December)\\b");
                List<String> found = new ArrayList<>();
                for (String path : paths) {
                    String page = page(path);
                    assertThat(page).as(path).contains("<html lang=\"" + language.code() + "\"");
                    String shown = page.replaceAll("(?s)<(script|style)\\b.*?</\\1>", "").replaceAll("(?s)<!--.*?-->", "");
                    Matcher match = wrong.matcher(shown.replaceAll("(?s)<[^>]*>", " "));
                    while (match.find()) {
                        found.add(language.code() + " " + path + ": " + match.group());
                    }
                    for (String text : shown.split("(?s)<[^>]*>")) {
                        if (onlyEnglish.contains(org.springframework.web.util.HtmlUtils.htmlUnescape(text).strip())) {
                            found.add(language.code() + " " + path + ": " + text.strip());
                        }
                    }
                }
                assertThat(found.stream().distinct().toList()).as("pages that are not wholly in the language").isEmpty();
            }
        } finally {
            jdbc.sql("update appearance set language = ?").param(before).update();
        }
        assertThat(page("/")).contains("<html lang=\"en\"");
    }

    private void switchCurrency(String code) {
        jdbc.sql("update appearance set currency = ?").param(code).update();
        for (String table : jdbc.sql("select substr(name, 1, length(name) - length('_currency_added')) from sqlite_master where type = 'trigger'"
                + " and name like '%_currency_added'").query(String.class).list()) {
            jdbc.sql("update " + table + " set currency = ?").param(code).update();
        }
    }

    /** Issue #731: a line chart is a figure with a name from {@code messages.properties}, on every page that draws one, the build-up pages and the forecast included. */
    @Test
    void everyLineChartOfTheDemoIsAFigureWithAName() throws Exception {
        Pattern figure = Pattern.compile("<figure class=\"line-chart[^>]*>");
        List<String> found = new ArrayList<>();
        int charts = 0;
        for (String path : pagesToWalk()) {
            Matcher chart = figure.matcher(page(path));
            while (chart.find()) {
                charts++;
                if (!Pattern.compile("\\saria-label=\"[^\"]+\"").matcher(chart.group()).find()) {
                    found.add(path + " draws a line chart with no name: " + chart.group());
                }
            }
        }
        assertThat(charts).as("the demo draws line charts").isPositive();
        assertThat(found).isEmpty();
        assertThat(page("/forecast")).contains("<figure class=\"line-chart\" aria-label=\"Expected balance of your private current accounts over the coming periods, as a line chart\"");
    }

    /**
     * Issues #736 and #826: a date is read as {@code 22 Dec} or {@code 5 January 2027}, never as {@code 2026-12-22}, and a month as
     * {@code December 2026}, never as {@code 2026-12}. No page of the full demo has an ISO date or month in its text; the ISO form stays in attributes (a {@code datetime}, a form value, a link) where a program reads it.
     */
    @Test
    void noPageOfTheDemoShowsADateInTheIsoForm() throws Exception {
        List<String> paths = new ArrayList<>(pagesToWalk());
        long fixedCost = jdbc.sql("select min(id) from fixed_cost").query(Long.class).single();
        long reservation = jdbc.sql("select min(id) from reservation").query(Long.class).single();
        paths.addAll(List.of("/settings/sources?tab=bank", "/review?view=list", "/review/transfers", "/review/fixed-costs", "/review/income", "/fixed-costs/proposals",
                "/income/proposals", "/forecast", "/history-cleanup", "/splits/review", "/fixed-costs/" + fixedCost, "/fixed-costs/" + fixedCost + "/match",
                "/reservations/" + reservation + "/close"));
        // Issue #826: the pages of a month and of a year that is not the current one, and a transaction that a fixed cost is matched to
        java.time.YearMonth lastMonth = java.time.YearMonth.now(clock).minusMonths(1);
        paths.addAll(List.of("/budgets?month=" + lastMonth, "/income?month=" + lastMonth, "/monthly-review?month=" + lastMonth,
                "/yearly-review?year=" + lastMonth.getYear()));
        jdbc.sql("select transaction_id from fixed_cost_match order by matched_at limit 1").query(Long.class).optional()
                .ifPresent(transaction -> paths.add("/transactions/" + transaction));
        Pattern iso = Pattern.compile("\\b\\d{4}-\\d{2}(-\\d{2})?\\b");
        List<String> found = new ArrayList<>();
        for (String path : paths) {
            HttpResponse<String> response;
            try {
                response = CLIENT.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path)).build(), HttpResponse.BodyHandlers.ofString());
            } catch (IOException e) {
                throw new AssertionError(path + " could not be read: " + e, e);
            }
            assertThat(response.statusCode()).as(path).isEqualTo(200);
            String text = response.body().replaceAll("(?s)<(script|style)\\b.*?</\\1>", "").replaceAll("(?s)<!--.*?-->", "").replaceAll("(?s)<[^>]*>", " ");
            Matcher match = iso.matcher(text);
            while (match.find()) {
                found.add(path + " shows " + match.group() + " in: " + text.substring(Math.max(0, match.start() - 40), Math.min(text.length(), match.end() + 20)).replaceAll("\\s+", " "));
            }
        }
        assertThat(found).as("pages that show a date as yyyy-mm-dd or a month as yyyy-mm").isEmpty();
    }

    /** Issue #187: the demo has a fake Enable Banking: one consent that ends soon, an account linked, one offered and one not supported. */
    @Test
    void theDemoHasABankConsentThatEndsSoonWithALinkedAnOfferedAndAnUnsupportedAccount() throws Exception {
        fillOnce();
        assertThat(page("/settings/bank/link")).contains("Netherlands").doesNotContain("not set up")
                .doesNotContain("The address the bank sends you back to is not set");
        assertThat(page("/settings/bank/link?country=NL")).contains("Example Bank").contains("Sample Savings Bank");
        String consent = page("/settings/bank/consents/" + linked.personal().consentId());
        assertThat(consent).contains("Example Bank").contains("Accounts of this bank").contains("Everyday (Example Bank)")
                .contains("Accounts waiting for your confirmation").contains("NL24XMPL0000000002").contains("Create a new account").contains("Or attach to an existing account").contains("Not supported")
                .contains("currency XXX is not supported and is not linked");
        assertThat(jdbc.sql("select count(*) from bank_account where consent_id = ? and account_id is not null").param(linked.personal().consentId())
                .query(Long.class).single()).isEqualTo(1);
        assertThat(jdbc.sql("select count(*) from bank_account where consent_id = ? and account_id is null and currency = 'EUR'")
                .param(linked.personal().consentId()).query(Long.class).single()).isEqualTo(1);
        assertThat(jdbc.sql("select count(*) from bank_account where consent_id = ? and currency = 'XXX'").param(linked.personal().consentId())
                .query(Long.class).single()).isEqualTo(1);
        // Issue #773: Today shows at most three need cards and the rest as links (#724), so this need is a card on some dates and a link
        // (without the end date) on others. On Today assert that the need exists and its days; the end date where it is always shown.
        assertThat(page("/")).contains("id=\"consent-ends-" + linked.personal().consentId() + "\"")
                .containsPattern("The consent for Example Bank ends (on .*? \\()?in (9|10) days");
        String validUntil = jdbc.sql("select valid_until from bank_consent where id = ?").param(linked.personal().consentId()).query(String.class).single();
        assertThat(consent).contains("Consent valid until " + longDate(java.time.Instant.parse(validUntil).atZone(clock.getZone()).toLocalDate()));
        assertThat(jdbc.sql("select source from account where name = 'Everyday (Example Bank)'").query(String.class).single()).isEqualTo("bank");
        assertThat(jdbc.sql("select b.amount_cents || ' ' || b.balance_date from balance b join account a on a.id = b.account_id "
                + "where a.name = 'Everyday (Example Bank)' order by b.balance_date desc, b.id desc limit 1").query(String.class).single())
                .isEqualTo("245067 " + java.time.LocalDate.now());
        // Issue #618: the bank reported three items for the everyday account at its first sync (and nothing else was stored or removed).
        assertThat(jdbc.sql("select count(*) from transactions t join account a on a.id = t.account_id where a.iban = ?")
                .param(DemoData.PRIVATE_CURRENT_IBAN).query(Long.class).single()).isEqualTo(everydayTransactionsBeforeLink + 3);
        assertThat(bank.requests()).isNotEmpty().allMatch(FakeEnableBanking.Request::tokenValid)
                .noneMatch(request -> request.path().contains("payments"));
    }

    /**
     * Issue #618: what the bank synced is stored with the dates of today, only names and IBANs of the demo set, one pending item, a refund and a transfer
     * the dashboard recognised by IBAN; and syncing the same answer again stores nothing twice (hard rule 10).
     */
    @Test
    void theBankSyncedThreeItemsForTheEverydayAccountAndReadingThemAgainStoresNothingTwice() throws Exception {
        fillOnce();
        String sql = "select t.booking_date || '|' || t.amount_cents || '|' || t.status || '|' || coalesce(t.counterparty_name, '') || '|' || t.is_transfer"
                + " from transactions t where t.source = 'bank' and t.account_id = (select id from account where iban = ?) order by t.amount_cents";
        java.time.LocalDate today = java.time.LocalDate.now();
        List<String> rows = jdbc.sql(sql).param(DemoData.PRIVATE_CURRENT_IBAN).query(String.class).list();
        assertThat(rows).containsExactly(
                today.minusDays(3) + "|-5000|booked|Sam Voorbeeld|1",
                today + "|-750|pending|Example Gym|0",
                today.minusDays(1) + "|1250|booked|Corner Grocery|0");
        long before = jdbc.sql("select count(*) from transactions").query(Long.class).single();
        context.getBean(finances.sync.BankSyncService.class).syncAll(finances.sync.SyncTrigger.USER, java.util.Map.of());
        assertThat(jdbc.sql("select count(*) from transactions").query(Long.class).single()).isEqualTo(before);
        assertThat(jdbc.sql(sql).param(DemoData.PRIVATE_CURRENT_IBAN).query(String.class).list()).isEqualTo(rows);
        assertThat(page("/transactions")).contains("Gym day pass").contains("Refund, returned items").contains("Extra saving");
    }

    /** Issue #617: a second consent with the same bank has ended, with its own session; its account keeps its history and the page offers Renew. */
    @Test
    void theDemoHasASecondConsentThatHasEndedWithRenew() throws Exception {
        fillOnce();
        long business = linked.business().consentId();
        assertThat(business).isNotEqualTo(linked.personal().consentId());
        assertThat(jdbc.sql("select status from bank_consent where id = ?").param(business).query(String.class).single()).isEqualTo("expired");
        assertThat(jdbc.sql("select status from bank_consent where id = ?").param(linked.personal().consentId()).query(String.class).single())
                .isEqualTo("authorized");
        String page = page("/settings/bank/consents/" + business);
        assertThat(page).contains("Example Bank").contains("Consent expired.").contains("Business (Example Bank)")
                .containsPattern("<button[^>]*>Renew</button>").contains("action=\"/settings/bank/consents/" + business + "/renew\"");
        assertThat(jdbc.sql("select source from account where iban = ?").param(DemoData.BUSINESS_CURRENT_IBAN).query(String.class).single())
                .isEqualTo("bank");
        // The history of the business account stays: the ended consent only stops new data.
        assertThat(jdbc.sql("select count(*) from transactions t join account a on a.id = t.account_id where a.iban = ?")
                .param(DemoData.BUSINESS_CURRENT_IBAN).query(Long.class).single()).isGreaterThan(40L);
        assertThat(page("/")).contains("consent expired");
        // The personal consent still ends soon, and the two sessions have nothing in common (other uids, other hashes).
        assertThat(jdbc.sql("select count(distinct uid) from bank_account where consent_id in (?, ?)").params(business, linked.personal().consentId())
                .query(Long.class).single()).isEqualTo(4L);
    }

    @Test
    void theSetHasTheWorstCasesAProposalAndATransfer() throws Exception {
        fillOnce();
        assertThat(jdbc.sql("select count(*) from transactions").query(Long.class).single()).isBetween(350L, 500L);
        assertThat(jdbc.sql("select count(*) from transactions where length(counterparty_name) > 80").query(Long.class).single())
                .isGreaterThanOrEqualTo(1);
        assertThat(jdbc.sql("select count(*) from transactions where amount_cents >= 10000000").query(Long.class).single())
                .isGreaterThanOrEqualTo(1);
        assertThat(proposals.proposals()).extracting(proposal -> proposal.name()).contains("Example Gym");
        // Issue #530: one payer of no rhythm is proposed as an irregular income source with the typical month.
        assertThat(page("/income/proposals")).contains("Alex Sample").contains("about €350.00 a month").contains("Paid in 3 of the last 12 months");
        assertThat(jdbc.sql("select count(*) from transactions where is_transfer = 1").query(Long.class).single()).isGreaterThanOrEqualTo(2);
        // Issue #612 added the proposal by name (15,000 to the investments account, which has no IBAN here) to the one without any IBAN (7,500).
        assertThat(transfers.proposals()).extracting(proposal -> proposal.amount().cents()).containsExactlyInAnyOrder(7_500L, 15_000L);
        assertThat(page("/")).contains("2 possible transfers to confirm");
        assertThat(page("/transfers/proposals")).contains("€75.00").contains("€150.00");
        assertThat(source.requests(FakeAfterTaxSource.PATH)).isNotEmpty();
    }

    /** Issue #612: the by-name proposal of issue #229 is a proposal, never a recognition: neither row is a transfer until the owner confirms. */
    @Test
    void theDemoHasAProposalByNameForAMoveToAnAccountWithoutAnIbanAndRecognisesNothingOfIt() throws Exception {
        fillOnce();
        var byName = transfers.proposals().stream().filter(proposal -> proposal.amount().cents() == 15_000L).toList();
        assertThat(byName).hasSize(1);
        assertThat(byName.getFirst().outAccountName()).isEqualTo("Everyday (Example Bank)");
        assertThat(byName.getFirst().inAccountName()).isEqualTo(DemoData.INVESTMENTS_NAME);
        assertThat(jdbc.sql("select count(*) from account where name = ? and coalesce(iban, '') = ''").param(DemoData.INVESTMENTS_NAME)
                .query(Long.class).single()).isEqualTo(1L);
        assertThat(jdbc.sql("select count(*) from transactions where is_transfer = 1 and abs(amount_cents) = 15000").query(Long.class).single()).isZero();
        assertThat(jdbc.sql("select counterparty_iban from transactions where amount_cents = -15000").query(String.class).single())
                .isEqualTo(DemoData.INVESTMENTS_IBAN);
        assertThat(page("/transfers/proposals")).contains(DemoData.INVESTMENTS_NAME);
    }

    @Test
    void theDemoHasItsSentNotificationsAndTheFakeReceivedExactlyThose() throws Exception {
        fillOnce();
        // Issue #467: the weekly digest is sent once, through the service, so the list of what was sent shows it (the test message is the other).
        assertThat(jdbc.sql("select kind from notification_attempts order by id").query(String.class).list()).containsExactly("test", "fixed_cost_price_changed", "fixed_cost_missing", "fixed_cost_found", "goal_under_water", "goal_under_water", "goal_under_water", "goal_past_date", "weekly_digest", "weekly_spending");
        assertThat(jdbc.sql("select count(*) from notification_sent where kind = 'weekly_digest'").query(Long.class).single()).isEqualTo(1);
        assertThat(ntfy.requests(FakeNtfy.PATH)).hasSize(ntfy.requests().size()).hasSize(10);
        String settings = page("/settings/notifications");
        assertThat(settings).contains("A notification channel is configured (plain http).").contains("Last message sent").contains("Last ten sent")
                .contains(">Test<").doesNotContain("No message has been sent yet.").doesNotContain("Last try failed");
    }

    /** Issue #461: the events of #321 and #458 are in the data, so the demo sends them and the pages show what the messages are about. */
    @Test
    void theDemoHasAPriceChangeAMissingChargeAndAGoalUnderWater() throws Exception {
        fillOnce();
        assertThat(jdbc.sql("select kind from notification_sent where kind like 'fixed_cost_%' or kind like 'goal_%' order by id")
                .query(String.class).list()).containsExactly("fixed_cost_price_changed", "fixed_cost_missing", "fixed_cost_found", "goal_under_water", "goal_under_water", "goal_under_water", "goal_past_date");
        assertThat(page("/fixed-costs")).contains("The latest charge, booked").contains("€99.00, not €85.00").contains("No payment arrived for the charge expected")
                .contains("Contents insurance");
        assertThat(page("/goals")).contains("Car repairs").contains("Under water by €600.00");
    }

    /** Issue #729: the three Wealth pages open on their figure, name their charts and keep their prose short; the words outside a Details are counted. */
    @Test
    void theWealthPagesOpenOnTheirFigureNameTheirChartsAndKeepEachCardToTwoSentences() throws Exception {
        fillOnce();
        for (String path : new String[] {"/wealth", "/runway", "/goals"}) {
            assertThat(page(path)).as(path).doesNotContain("class=\"page-help\"");
        }
        for (String path : new String[] {"/wealth", "/runway"}) {
            String page = page(path);
            String tabs = page.substring(page.indexOf("class=\"tabs\""));
            String beforeFigure = tabs.substring(tabs.indexOf("</div>") + 6, tabs.indexOf("class=\"amount"));
            assertThat(beforeFigure.replaceAll("(?s)<[^>]*>", " ").replaceAll("\\s+", " ").trim()).as(path + ": only a heading before the figure")
                    .doesNotContain(".").hasSizeLessThan(40);
        }
        String wealth = page("/wealth");
        assertThat(wealth).contains("aria-label=\"Net worth over time\"").contains("aria-label=\"Value and amount put in over time\"");
        assertThat(page("/runway")).contains("aria-label=\"How it moved\"");
        // A break in a line is explained once per chart (the caption), not again in the text around it.
        String gapNote = "A break in the line means no current balance was known for that stretch";
        assertThat(wealth.split(gapNote, -1)).as("two charts, one sentence each").hasSize(3);
        assertThat(page("/runway").split("A break in the line", -1)).as("one chart, one sentence").hasSize(2);
        assertThat(wealth.indexOf("id=\"wealth-total\"")).isLessThan(wealth.indexOf("id=\"wealth-history\""));
        assertThat(wealth.indexOf("id=\"wealth-history\"")).isLessThan(wealth.indexOf("class=\"cards\""));
        for (String path : new String[] {"/wealth", "/runway", "/goals"}) {
            String page = page(path);
            Matcher cards = Pattern.compile("(?s)<section\\b[^>]*class=\"(?:card|goal-block)\"[^>]*>.*?</section>").matcher(page);
            int seen = 0;
            while (cards.find()) {
                seen++;
                assertThat(sentencesOutsideDetails(cards.group())).as(path + ": " + cards.group().substring(0, Math.min(90, cards.group().length()))).isLessThanOrEqualTo(2);
            }
            assertThat(seen).as(path + " has cards").isPositive();
        }
    }

    /** Issue #765: the two reviews open on their figures, name their charts and keep each card to two sentences outside a Details. */
    @Test
    void theReviewPagesOpenOnTheirFiguresNameTheirChartsAndKeepEachCardToTwoSentences() throws Exception {
        fillOnce();
        for (String path : new String[] {"/monthly-review", "/yearly-review"}) {
            String page = page(path);
            assertThat(page).as(path).doesNotContain("class=\"page-help\"").doesNotContain("<details class=\"help\">").doesNotContain("review-table");
            String tabs = page.substring(page.indexOf("class=\"tabs\""));
            String beforeFigure = tabs.substring(tabs.indexOf("</div>") + 6, tabs.indexOf("class=\"card review-figure\""));
            assertThat(beforeFigure.replaceAll("(?s)<(?!/?p\\b)[^>]*>", " ").replaceAll("(?s)<p class=\"month-nav actions\">.*?</p>", " ")).as(path + ": no paragraph before the figures")
                    .doesNotContain("<p");
            assertThat(beforeFigure.replaceAll("(?s)<p class=\"month-nav actions\">.*?</p>", " ").replaceAll("(?s)<[^>]*>", " ")).as(path + ": no sentence before the figures")
                    .doesNotContain(".");
            String summary = page.substring(page.indexOf("<section id=\"summary\""), page.indexOf("</section>", page.indexOf("<section id=\"summary\"")));
            // The monthly review opens on the spending alone (docs/decisions/spending-this-month.md), the yearly one on its three figures.
            assertThat(summary.split("class=\"card review-figure", -1)).as(path + ": its figures").hasSize(path.equals("/monthly-review") ? 2 : 4);
            assertThat(page.indexOf("class=\"cards review-cards\"")).as(path).isGreaterThan(page.indexOf("id=\"summary\""));
            assertThat(page.indexOf("<details class=\"details review-intro\">")).as(path + ": the page's own text is the last thing").isGreaterThan(page.lastIndexOf("</section>"));
            Matcher cards = Pattern.compile("(?s)<section\\b[^>]*class=\"card\"[^>]*>.*?</section>").matcher(page);
            int seen = 0;
            while (cards.find()) {
                seen++;
                assertThat(sentencesOutsideDetails(cards.group())).as(path + ": " + cards.group().substring(0, Math.min(90, cards.group().length()))).isLessThanOrEqualTo(2);
            }
            assertThat(seen).as(path + " has cards").isGreaterThanOrEqualTo(4);
        }
        String yearly = page("/yearly-review");
        assertThat(yearly).contains("<figure class=\"month-figure\" aria-labelledby=\"months-heading\">").contains("id=\"months-heading\"")
                .containsPattern("role=\"group\" aria-label=\"Spending per month: [^\"]+\"").contains("aria-label=\"Spending per month: Not categorised\"");
    }

    /**
     * Issue #847 (Easy to read rules 3 and 6): the long notes of the named pages keep two sentences in view and fold the rest, and a product word is
     * explained in one sentence with a "?" where the page first uses it. A notice paragraph counts here, unlike in {@code sentencesOutsideDetails}.
     */
    @Test
    void longNotesKeepTwoSentencesInViewAndProductWordsAreExplainedWithAHelp() throws Exception {
        fillOnce();
        String backup = page("/settings/backup");
        String notice = backup.substring(backup.indexOf("<div class=\"notice\">"), backup.indexOf("<h2", backup.indexOf("<div class=\"notice\">")));
        assertThat(visibleSentences(notice)).as("backup note").isLessThanOrEqualTo(2);
        assertThat(visibleText(notice)).contains("only you can read").contains("bank links must be renewed");
        String export = backup.substring(backup.indexOf("Export"), backup.indexOf("<form", backup.indexOf("Export")));
        assertThat(visibleSentences(export)).as("export").isLessThanOrEqualTo(2);
        assertThat(visibleText(export)).contains("cannot be restored");
        assertThat(export).contains("One CSV file for each kind of data");
        String restore = backup.substring(backup.indexOf("Restoring replaces"), backup.indexOf("<form", backup.indexOf("Restoring replaces")));
        assertThat(visibleSentences(restore)).as("restore").isLessThanOrEqualTo(2);
        assertThat(restore).contains("so one restore can be undone");

        String income = page("/income");
        Matcher builtIn = Pattern.compile("(?s)<p class=\"muted builtin-note\".*?</details>").matcher(income);
        assertThat(builtIn.find()).as("the built-in row of income").isTrue();
        assertThat(visibleSentences(builtIn.group())).as("paid by the business").isLessThanOrEqualTo(2);
        assertThat(builtIn.group()).contains("it counts where it arrives");

        int boxes = 0;
        for (String path : new String[] {"/forecast", "/runway", "/wealth", "/monthly-review", "/yearly-review"}) {
            String page = page(path);
            Matcher gaps = Pattern.compile("(?s)<(div|section)\\b[^>]*(?:id=\"forecast-average-gaps\"|class=\"runway-gaps\"|id=\"incomplete\")[^>]*>.*?</details>").matcher(page);
            while (gaps.find()) {
                boxes++;
                assertThat(visibleSentences(gaps.group())).as(path + " gap box").isLessThanOrEqualTo(2);
                assertThat(gaps.group()).as(path).contains("<details class=\"details\">").contains("<li>");
            }
        }

        assertThat(boxes).as("the full demo shows at least one gap box").isPositive();

        String history = page("/history-cleanup");
        assertThat(history.indexOf("id=\"progress\"")).as("progress before the intro").isPositive().isLessThan(history.indexOf("class=\"muted\">Transactions booked before"));
        assertThat(history).contains("Using this page is optional.");

        String today = page("/");
        assertThat(today).contains("id=\"runway-line\"");
        String runway = today.substring(today.indexOf("id=\"runway-line\""));
        assertThat(runway.substring(0, runway.indexOf("</div>", runway.indexOf("</div>") + 6))).contains("<details class=\"help\">").contains("Runway is how many months");
        assertThat(today).contains("class=\"headline-buildup\"").contains("The build-up shows which balances and reservations make this number.");

        long account = jdbc.sql("select a.id from account a join bank_account b on b.account_id = a.id order by a.id limit 1").query(Long.class).single();
        String accountPage = page("/accounts/" + account);
        assertThat(accountPage).contains("(CLBD)").contains("<details class=\"help\">").contains("CLBD is the booked balance at the close of a day");

        String sources = page("/settings/sources");
        int plain = 0;
        Matcher http = Pattern.compile("(?s)<p>A source is configured \\((plain http|https)\\)\\.</p>(.{0,120})").matcher(sources);
        while (http.find()) {
            boolean helped = http.group(2).trim().startsWith("<details class=\"help\">");
            assertThat(helped).as(http.group(1)).isEqualTo(http.group(1).equals("plain http"));
            plain += helped ? 1 : 0;
        }
        assertThat(plain).as("every plain http line of the sources page has its help").isEqualTo(sources.split("\\(plain http\\)", -1).length - 1);
    }

    @Test
    void theFormsExplainTheirProductWords() throws Exception {
        fillOnce();
        String whose = "your own, or that of your business";
        assertThat(visibleText(page("/accounts/" + anyId("account") + "/edit"))).contains(whose).contains("not counted as free to spend");
        assertThat(visibleText(page("/reservations/" + anyId("reservation") + "/edit"))).contains(whose).contains("Money you set aside for a bill that is still to come.");
        String fixedCost = page("/fixed-costs/" + anyId("fixed_cost") + "/edit");
        assertThat(visibleText(fixedCost)).contains(whose).contains("A bill that keeps coming back");
        assertThat(fixedCost).contains("the app finds the payment and marks the bill as paid");
        assertThat(visibleText(page("/income/" + anyId("income_source where builtin is null") + "/edit"))).contains("Where money comes in from").contains("It pays ");
        assertThat(visibleText(page("/rules/" + anyId("category_rule") + "/edit"))).contains("the shop, company or person on the other side of the payment");
        assertThat(page("/transfers/own-ibans/" + anyId("own_iban") + "/edit")).contains("<details class=\"help\">").contains("money you moved yourself");
        assertThat(page("/rules/clear-limits")).as("nothing to explain without such a rule").contains("Nothing to remove").doesNotContain("since that account changed");
        long out = jdbc.sql("select min(id) from transactions where amount_cents < 0").query(Long.class).single();
        String split = page("/transactions/" + out + "/split");
        assertThat(split).containsOnlyOnce("id=\"person-hint\"").contains("aria-describedby=\"person-hint\"").contains("so it is not your spending");
    }

    private long anyId(String table) {
        return jdbc.sql("select min(id) from " + table).query(Long.class).single();
    }

    private static String visibleText(String html) {
        String text = html.replaceAll("(?s)<!--.*?-->", "");
        String previous;
        do {
            previous = text;
            text = text.replaceAll("(?s)<(details|figure)\\b(?:(?!<(?:details|figure)\\b).)*?</\\1>", "");
        } while (!text.equals(previous));
        return text.replaceAll("(?s)<[^>]*>", " ").replaceAll("\\s+", " ").trim();
    }

    private static int visibleSentences(String html) {
        return (int) Pattern.compile("[.!?](\\s|$)").matcher(visibleText(html)).results().count();
    }

    /** The sentences (full stops) of the paragraphs of a card that are not inside a Details or a figure; a notice (one per account) is a warning, not prose. */
    private static int sentencesOutsideDetails(String card) {
        String text = card.replaceAll("(?s)<!--.*?-->", "");
        String previous;
        do {
            previous = text;
            text = text.replaceAll("(?s)<(details|figure)\\b(?:(?!<(?:details|figure)\\b).)*?</\\1>", "");
        } while (!text.equals(previous));
        int sentences = 0;
        Matcher paragraphs = Pattern.compile("(?s)<p\\b([^>]*)>(.*?)</p>").matcher(text);
        while (paragraphs.find()) {
            if (paragraphs.group(1).contains("notice")) {
                continue;
            }
            String words = paragraphs.group(2).replaceAll("(?s)<[^>]*>", " ").replaceAll("[-+]?€\\s?[\\d.,]+", "AMOUNT").replaceAll("\\d+\\.\\d+", "N").trim();
            sentences += (int) Pattern.compile("[.!?](\\s|$)").matcher(words).results().count();
        }
        return sentences;
    }

    /**
     * Issue #299: the bookkeeping account holds a purchase paid with the company card, a refund of part of it and an expense to an own IBAN. The last is a
     * transfer; the other two are counted as spending, and as income "Paid by the business" (38.50 less 10.00).
     */
    @Test
    void theBookkeepingAccountHasACardPurchaseARefundAndAnOwnIbanExpense() throws Exception {
        fillOnce();
        long bookkeeping = jdbc.sql("select id from account where source = 'bookkeeping'").query(Long.class).single();
        assertThat(jdbc.sql("select count(*) from transactions where account_id = ?").param(bookkeeping).query(Long.class).single()).isEqualTo(3);
        assertThat(jdbc.sql("select amount_cents from transactions where account_id = ? and is_transfer = 0 order by booking_date").param(bookkeeping)
                .query(Long.class).list()).containsExactly(-3_850L, 1_000L);
        assertThat(jdbc.sql("select c.name from transaction_category h join category c on c.id = h.category_id join transactions t on t.id = h.transaction_id "
                + "where t.reference = 'demo-exp-2'").query(String.class).list()).containsExactly("Groceries");
        assertThat(jdbc.sql("select counterparty_iban from transactions where account_id = ? and is_transfer = 1").param(bookkeeping)
                .query(String.class).list()).containsExactly(DemoData.PRIVATE_CURRENT_IBAN);
        assertThat(jdbc.sql("select count(*) from income_source where builtin = 'business_paid'").query(Long.class).single()).isEqualTo(1);
        assertThat(page("/income")).contains("Paid by the business");
        assertThat(page("/transactions")).contains("Groceries paid with the company card").contains("Refund of the groceries paid with the company card");
    }

    /** Issue #235: an own IBAN without an account, and the one-sided transfer that names it. */
    @Test
    void theDemoHasAnOwnIbanWithoutAnAccountAndATransferNamingIt() throws Exception {
        fillOnce();
        assertThat(jdbc.sql("select iban from own_iban").query(String.class).list()).containsExactly(DemoData.OTHER_OWN_IBAN);
        assertThat(jdbc.sql("select iban from account where iban = ?").param(DemoData.OTHER_OWN_IBAN).query(String.class).list()).isEmpty();
        assertThat(jdbc.sql("select count(*) from transactions where counterparty_iban = ? and is_transfer = 1 and transfer_with is null")
                .param(DemoData.OTHER_OWN_IBAN).query(Long.class).single()).isEqualTo(1);
        assertThat(page("/transfers/own-ibans")).contains("Pocket savings (Example Bank)").contains(DemoData.OTHER_OWN_IBAN);
        assertThat(page("/transactions")).contains("Transfer to Pocket savings (Example Bank)");
    }

    /** Issue #204: a payment delivered with a cut-off name is shown with the longer name of the same IBAN, and its delivered text keeps the cut-off one. */
    @Test
    void aCutOffCounterpartyNameIsRepairedAndStillShownAsDelivered() throws Exception {
        fillOnce();
        long cutOff = jdbc.sql("select id from transactions where counterparty_name = ?").param(DemoData.CUT_OFF_NAME).query(Long.class).single();
        assertThat(jdbc.sql("select clean_counterparty from transactions where id = ?").param(cutOff).query(String.class).single())
                .isEqualTo("Example Telecom");
        assertThat(page("/transactions/" + cutOff)).contains("Example Telecom").contains("As delivered").contains(DemoData.CUT_OFF_NAME);
    }

    /** Issue #249: the history reaches back to the January of the year before the latest reviewable year, so the yearly review has its comparison to show. */
    @Test
    void theYearlyReviewComparesWithTheYearBefore() throws Exception {
        fillOnce();
        String oldest = jdbc.sql("select min(booking_date) from transactions").query(String.class).single();
        java.time.LocalDate today = java.time.LocalDate.now();
        java.time.LocalDate januaryOfTheYearBefore = java.time.LocalDate.of((today.getMonthValue() == 1 ? today.getYear() - 2 : today.getYear() - 1), 1, 1);
        assertThat(java.time.LocalDate.parse(oldest)).isBefore(januaryOfTheYearBefore.plusMonths(1));
        // In January nothing of the current year is over, so the latest reviewable year is asked for by name.
        int reviewed = today.getMonthValue() == 1 ? today.getYear() - 1 : today.getYear();
        assertThat(page("/yearly-review?year=" + reviewed)).contains("Year before:").doesNotContain("There is no full year before").doesNotContain("the year before has data from");
    }

    /** Issue #188: the demo has a fake bookkeeping tool; its fetch is in the source status and changes nothing that was stored (nothing is stored twice). */
    @Test
    void theFakePrivateExpensesSourceWasFetchedAndNothingWasStoredTwice() throws Exception {
        fillOnce();
        assertThat(expenses.requests(FakePrivateExpensesSource.PATH)).isNotEmpty();
        assertThat(expenses.requests(FakePrivateExpensesSource.PATH).getFirst().query()).startsWith("from=");
        long bookkeeping = jdbc.sql("select id from account where source = 'bookkeeping'").query(Long.class).single();
        assertThat(jdbc.sql("select count(*) from transactions where account_id = ?").param(bookkeeping).query(Long.class).single()).isEqualTo(3);
        assertThat(jdbc.sql("select count(*) from transactions where account_id = ? and no_longer_reported_at is not null").param(bookkeeping)
                .query(Long.class).single()).isZero();
        assertThat(privateExpenses.appliedAsOf()).isPresent();
        assertThat(privateExpenses.lastFailure()).isNull();
        assertThat(jdbc.sql("select count(*) from private_expenses_fetch where outcome = 'ok'").query(Long.class).single()).isGreaterThanOrEqualTo(1);
        assertThat(page("/settings/sources")).contains("A source is configured (plain http).").contains("The list is as of").contains("Last fetch")
                .doesNotContain("No private-expenses source is configured").doesNotContain("Nothing stored yet.");
    }

    /** Issue #567: a proposal with a counterparty IBAN, and a budget with a committed fixed cost whose date has passed. */
    @Test
    void aProposalHasACounterpartyIbanAndABudgetHasAnOverdueCommittedFixedCost() throws Exception {
        fillOnce();
        assertThat(proposals.proposals()).anySatisfy(proposal -> {
            assertThat(proposal.name()).isEqualTo("Example Gym");
            assertThat(proposal.counterpartyIban()).isEqualTo(DemoData.GYM_IBAN);
        });
        assertThat(jdbc.sql("select count(*) from fixed_cost where counterparty_iban = ?").param(DemoData.GYM_IBAN).query(Long.class).single()).isZero();
        assertThat(page("/budgets")).contains("Meal box");
        // On the first of a month the date of the cost is today: due, not overdue. Every other day the budget counts it as overdue.
        org.junit.jupiter.api.Assumptions.assumeTrue(java.time.LocalDate.now().getDayOfMonth() > 1, "the first day of a month has nothing overdue yet");
        assertThat(page("/budgets")).contains("is overdue");
    }

    @Test
    void everyDemoAccountHasTwoYearsOfBalancesAndTheSavingsGapShowsAsABreak() throws Exception {
        fillOnce();
        List<Long> ids = jdbc.sql("select id from account where source <> 'bookkeeping'").query(Long.class).list();
        assertThat(ids).hasSize(6);
        for (long id : ids) {
            long days = jdbc.sql("select max(julianday(balance_date)) - min(julianday(balance_date)) from balance where account_id = ?")
                    .param(id).query(Long.class).single();
            assertThat(days).as("days of history of account %d", id).isGreaterThan(600);
        }
        long savings = jdbc.sql("select id from account where kind = 'savings'").query(Long.class).single();
        List<String> dates = jdbc.sql("select balance_date from balance where account_id = ? order by balance_date").param(savings)
                .query(String.class).list();
        long longestGap = 0;
        for (int i = 1; i < dates.size(); i++) {
            longestGap = Math.max(longestGap, java.time.temporal.ChronoUnit.DAYS.between(java.time.LocalDate.parse(dates.get(i - 1)),
                    java.time.LocalDate.parse(dates.get(i))));
        }
        assertThat(longestGap).isGreaterThan(45);
        assertThat(page("/accounts/" + savings + "/balances")).contains("<svg").contains("not zero");
    }

    @Test
    void everyNameAndIbanIsOneOfTheFictionalTable() {
        fillOnce();
        List<String> names = jdbc.sql("select distinct counterparty_name from transactions where counterparty_name is not null")
                .query(String.class).list();
        assertThat(names).isNotEmpty().allMatch(name -> DemoData.NAMES.contains(name) || name.equals(DemoData.LONG_NAME));
        assertThat(jdbc.sql("select distinct counterparty_iban from transactions where counterparty_iban is not null").query(String.class)
                .list()).isNotEmpty().allMatch(DemoData.IBANS::contains);
        assertThat(jdbc.sql("select iban from account where iban is not null").query(String.class).list()).allMatch(DemoData.IBANS::contains);
        assertThat(jdbc.sql("select counterparty_name from fixed_cost where counterparty_name is not null").query(String.class).list()).allMatch(DemoData.NAMES::contains);
        assertThat(jdbc.sql("select counterparty from business_fixed_cost").query(String.class).list()).isNotEmpty().allMatch(DemoData.NAMES::contains);

        List<DeliveredTransaction> delivered = DemoData.everything(context);
        assertThat(delivered).allSatisfy(row -> {
            assertThat(row.counterpartyName()).matches(name -> DemoData.NAMES.contains(name) || name.equals(DemoData.LONG_NAME));
            if (row.counterpartyIban() != null) {
                assertThat(DemoData.IBANS).contains(row.counterpartyIban());
            }
            assertThat(row.currency()).isEqualTo("EUR");
        });
    }

    @Test
    void theApplicationIsOnlyToldAddressesOnThisMachine() {
        List<String> arguments = DemoApplication.arguments(DATA, "8090", "http://127.0.0.1:12340", "http://127.0.0.1:12345/after-tax.json",
                "http://127.0.0.1:12346/topic", "http://127.0.0.1:12347/business-fixed-costs.json", "http://127.0.0.1:12348/private-expenses.json");
        assertThat(arguments).contains("--finances.sync.enabled=false", "--server.address=127.0.0.1");
        assertThat(arguments).contains("--finances.outbound.ntfy.url=http://127.0.0.1:12346/topic",
                "--finances.outbound.business-fixed-costs.url=http://127.0.0.1:12347/business-fixed-costs.json",
                "--finances.outbound.private-expenses.url=http://127.0.0.1:12348/private-expenses.json");
        assertThat(arguments).contains("--finances.outbound.enable-banking.base-url=http://127.0.0.1:12340",
                "--finances.sync.redirect-url=http://127.0.0.1:8090/settings/bank/callback")
                .doesNotContain("--finances.outbound.enable-banking.base-url=http://127.0.0.1:9");
        assertThat(arguments).filteredOn(argument -> argument.contains("http")).isNotEmpty()
                .allMatch(argument -> argument.contains("=http://127.0.0.1:"));
    }

    // ----- the starting program itself, in a process of its own

    private static Process start(Path folder, Path envFolder) throws IOException {
        int freePort;
        try (java.net.ServerSocket socket = new java.net.ServerSocket(0)) {
            freePort = socket.getLocalPort();
        }
        ProcessBuilder builder = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "java").toString(), "-cp",
                System.getProperty("java.class.path"), DemoApplication.class.getName(), folder.toString(), String.valueOf(freePort));
        if (envFolder != null) {
            builder.environment().put("FINANCES_DATA_DIR", envFolder.toString());
        }
        builder.redirectErrorStream(true);
        return builder.start();
    }

    @Test
    void aFolderThatHoldsAnythingIsRefusedAndLeftAsItWas() throws Exception {
        Path folder = Files.createTempDirectory("finances-test-demo-refused");
        try {
            Path file = folder.resolve("finances.db");
            Files.writeString(file, "pretend this is somebody's database");
            Process process = start(folder, null);
            String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            assertThat(process.waitFor()).isEqualTo(DemoApplication.REFUSED);
            assertThat(output).contains("is not empty");
            assertThat(Files.readString(file)).isEqualTo("pretend this is somebody's database");
            try (Stream<Path> entries = Files.list(folder)) {
                assertThat(entries.toList()).containsExactly(file);
            }
        } finally {
            delete(folder);
        }
    }

    /**
     * Issue #573: the demo reads only the bundled settings, so the test build's switch does not reach it. The start-up catch-up would
     * then write at the same moment as {@link DemoData#fill} and one of them would get {@code SQLITE_BUSY}.
     */
    @Test
    void theDemoStartsWithoutTheStartUpCatchUp() {
        assertThat(DemoApplication.arguments(Path.of("demo"), "8080", "http://127.0.0.1:5", "http://127.0.0.1:1",
                "http://127.0.0.1:2", "http://127.0.0.1:3", "http://127.0.0.1:4")).contains("--finances.start-up-catch-up.enabled=false");
    }

    @Test
    void theEnvironmentOfTheCallerNeverReachesTheDemo() throws Exception {
        Path own = Files.createTempDirectory("finances-test-demo-own");
        Path other = Files.createTempDirectory("finances-test-demo-other");
        try {
            Files.writeString(other.resolve("marker.txt"), "an installation of somebody else");
            String before = listing(other);
            Process process = start(own, other);
            try {
                java.io.BufferedReader reader = new java.io.BufferedReader(new java.io.InputStreamReader(process.getInputStream(),
                        StandardCharsets.UTF_8));
                String line;
                boolean ready = false;
                StringBuilder seen = new StringBuilder();
                while ((line = reader.readLine()) != null) {
                    seen.append(line).append('\n');
                    if (line.startsWith("Demo ready")) {
                        ready = true;
                        break;
                    }
                }
                assertThat(ready).as(seen.toString()).isTrue();
                assertThat(own.resolve("finances.db")).exists();
            } finally {
                process.destroy();
                process.waitFor();
            }
            assertThat(listing(other)).isEqualTo(before);
            assertThat(Files.readString(other.resolve("marker.txt"))).isEqualTo("an installation of somebody else");
        } finally {
            delete(own);
            delete(other);
        }
    }

    private static String listing(Path folder) throws IOException {
        try (Stream<Path> entries = Files.walk(folder)) {
            return entries.sorted().map(path -> folder.relativize(path) + ":" + size(path)).toList().toString();
        }
    }

    private static long size(Path path) {
        try {
            return Files.isRegularFile(path) ? Files.size(path) + Files.readString(path).hashCode() : 0;
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }
}
