package finances.web;

import finances.accounts.FixedCostCatchUp;
import finances.backup.AutomaticBackup;
import finances.backup.BackupException;
import finances.backup.BackupService;
import finances.backup.DataExport;
import finances.backup.PreparedBackup;
import finances.backup.RestorePlan;
import finances.categories.CategoryService;
import finances.money.AmountFormatException;
import finances.money.Money;
import finances.money.Language;
import finances.money.Regional;
import finances.outbound.BankApiException;
import finances.settings.AutomationSettings;
import finances.settings.FreshnessLimits;
import finances.settings.BusinessInNetWorth;
import finances.settings.OptionalPages;
import finances.settings.RegionalService;
import finances.settings.Theme;
import finances.settings.ThemeService;
import finances.settings.TodayLayout;
import finances.sync.AfterTaxService;
import finances.sync.BankStatus;
import finances.sync.ForecastService;
import finances.sync.LinkException;
import finances.sync.NotificationKind;
import finances.sync.NotificationService;
import finances.sync.BusinessFixedCostsService;
import finances.sync.PrivateExpensesService;
import finances.sync.SyncScheduler;
import finances.sync.WeeklyDigestScheduler;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.io.InputStream;
import java.time.Clock;
import java.time.Instant;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.multipart.MultipartFile;

/**
 * The Settings pages after the first tab (issue #730): Bank and sources, Notifications, Backup and export and Appearance; {@code /settings} opens the first tab. The rules live in {@code finances.backup}; this
 * class streams the file out, takes the upload in and shows what was refused as a message key.
 * Every action is a POST, so the same-origin filter covers it. Nothing here logs.
 */
@Controller
class SettingsController {


    private final BackupService backups;
    private final DataExport export;
    private final BankStatus bank;
    private final AfterTaxService afterTax;
    private final PrivateExpensesService privateExpenses;
    private final BusinessFixedCostsService businessFixedCosts;
    private final NotificationService notifications;
    private final Clock clock;
    private final CategoryService categories;
    private final FixedCostCatchUp fixedCosts;
    private final ThemeService themes;
    private final OptionalPages pages;
    private final RegionalService regional;
    private final RegionalText regionalText;
    private final ForecastService forecast;
    private final AutomationSettings automation;
    private final FreshnessLimits freshnessLimits;
    private final SyncScheduler syncScheduler;
    private final TodayLayout todayLayout;
    private final AutomaticBackup automaticBackup;
    private final BusinessInNetWorth businessInNetWorth;
    private final WeeklyDigestScheduler digestScheduler;

    SettingsController(BackupService backups, DataExport export, BankStatus bank, AfterTaxService afterTax, PrivateExpensesService privateExpenses,
            BusinessFixedCostsService businessFixedCosts, NotificationService notifications, WeeklyDigestScheduler digestScheduler, Clock clock, CategoryService categories, FixedCostCatchUp fixedCosts,
            ThemeService themes, OptionalPages pages, ForecastService forecast, RegionalService regional, RegionalText regionalText, AutomationSettings automation, FreshnessLimits freshnessLimits,
            SyncScheduler syncScheduler, TodayLayout todayLayout, BusinessInNetWorth businessInNetWorth, AutomaticBackup automaticBackup) {
        this.automaticBackup = automaticBackup;
        this.automation = automation;
        this.freshnessLimits = freshnessLimits;
        this.syncScheduler = syncScheduler;
        this.todayLayout = todayLayout;
        this.backups = backups;
        this.export = export;
        this.bank = bank;
        this.afterTax = afterTax;
        this.privateExpenses = privateExpenses;
        this.businessFixedCosts = businessFixedCosts;
        this.notifications = notifications;
        this.digestScheduler = digestScheduler;
        this.clock = clock;
        this.categories = categories;
        this.fixedCosts = fixedCosts;
        this.themes = themes;
        this.pages = pages;
        this.forecast = forecast;
        this.businessInNetWorth = businessInNetWorth;
        this.regional = regional;
        this.regionalText = regionalText;
    }

    /** Settings opens a short menu of its pages. Old query parameters are ignored, every internal redirect names the page. */
    @GetMapping("/settings")
    String settings() {
        return "settings";
    }

    /** Bank and sources: the bank links, the three sources, the daily update, the limits for out-of-date figures, how the business counts in net worth and the forecast warning. */
    @GetMapping("/settings/sources")
    String sources(@RequestParam(required = false) String bank, @RequestParam(required = false) String bankFailed,
            @RequestParam(required = false) String afterTax, @RequestParam(required = false) String privateExpenses,
            @RequestParam(required = false) String businessFixedCosts, @RequestParam(name = "forecast", required = false) String forecastResult,
            @RequestParam(required = false) String netWorth, Model model) {
        model.addAttribute("netWorthSaved", "saved".equals(netWorth));
        model.addAttribute("forecastSaved", "saved".equals(forecastResult));
        String notice = null;
        if (bank != null) {
            notice = switch (bank) {
                case "empty" -> "bank.notice.empty";
                case "unlinked" -> "bank.notice.unlinked";
                default -> null;
            };
        }
        return sourcesPage(model, notice, bankError(bankFailed, null), AfterTaxViews.testNotice(afterTax), PrivateExpensesViews.notice(privateExpenses),
                BusinessFixedCostsViews.notice(businessFixedCosts));
    }

    /** Notifications: the channel's state, the test button, the settings and what was sent. */
    @GetMapping("/settings/notifications")
    String notificationsGet(@RequestParam(required = false) String notification, @RequestParam(required = false) String amounts,
            @RequestParam(required = false) String link, Model model) {
        model.addAttribute("amountsOff", "off".equals(amounts));
        model.addAttribute("noLink", "none".equals(link));
        model.addAttribute("phone", NotificationViews.phone(notifications, "sent".equals(notification) || "failed".equals(notification)));
        return notificationsPage(model, NotificationViews.notice(notification), null);
    }

    /** Backup and export: download, CSV export, restore and its undo. */
    @GetMapping("/settings/backup")
    String backupGet(@RequestParam(required = false) String done, @RequestParam(required = false) String failed, Model model) {
        String notice = done == null ? null : "backup.done." + switch (done) {
            case "undone", "plan", "copy" -> done;
            default -> "restored";
        };
        String error = "copy".equals(failed) ? "autobackup.failed.now" : null;
        for (BackupException.Reason reason : BackupException.Reason.values()) {
            if (reason.name().equalsIgnoreCase(failed)) {
                error = reason.messageKey();
            }
        }
        return backupPage(model, notice, error);
    }

    /** Appearance: the language, the currency, the theme, which pages are in the menu and what Today shows. */
    @GetMapping("/settings/appearance")
    String appearance(@RequestParam(required = false) String theme, @RequestParam(required = false) String pages,
            @RequestParam(required = false) String currency, @RequestParam(required = false) String language, @RequestParam(defaultValue = "") String up,
            @RequestParam(defaultValue = "") String down, Model model) {
        model.addAttribute("languageSaved", "saved".equals(language));
        model.addAttribute("currencySaved", "saved".equals(currency));
        model.addAttribute("pagesSaved", "saved".equals(pages));
        model.addAttribute("themeSaved", "saved".equals(theme));
        return appearancePage(model, null, TodayLayout.Block.of(up.isEmpty() ? down : up).orElse(null), !up.isEmpty());
    }

    /** Only a reason this application names becomes a message: whatever else is in the address is ignored. */
    private static String bankError(String code, String otherwise) {
        if (code == null) {
            return otherwise;
        }
        for (LinkException.Reason reason : LinkException.Reason.values()) {
            if (reason != LinkException.Reason.BANK_API && reason.name().equalsIgnoreCase(code)) {
                return "bank.error." + reason.name().toLowerCase(Locale.ROOT);
            }
        }
        for (BankApiException.Reason reason : BankApiException.Reason.values()) {
            if (("api_" + reason.name()).equalsIgnoreCase(code)) {
                return "bank.error.api." + reason.name().toLowerCase(Locale.ROOT);
            }
        }
        return otherwise;
    }

    private String sourcesPage(Model model, String notice, String error) {
        return sourcesPage(model, notice, error, null, null, null);
    }

    private String sourcesPage(Model model, String notice, String error, String afterTaxNotice, String privateExpensesNotice, String businessFixedCostsNotice) {
        model.addAttribute("bank", BankViews.settings(bank, clock.getZone()));
        model.addAttribute("afterTax", AfterTaxViews.section(afterTax, clock, afterTaxNotice));
        model.addAttribute("privateExpenses", PrivateExpensesViews.section(privateExpenses, clock, privateExpensesNotice));
        model.addAttribute("businessFixedCosts", BusinessFixedCostsViews.section(businessFixedCosts, clock, businessFixedCostsNotice));
        model.addAttribute("forecastWarning", ForecastViews.warning(forecast));
        model.addAttribute("dailyUpdateOn", syncScheduler.enabled());
        model.addAttribute("dailyUpdateSet", automation.syncTime().map(java.time.LocalTime::toString).orElse(""));
        model.addAttribute("dailyUpdateTime", syncScheduler.time().toString());
        model.addAttribute("dailyUpdateConfigured", syncScheduler.configuredTime().toString());
        model.addAttribute("canSync", bank.applicationConfigured() && !bank.consents().isEmpty()); // also here: the card on Today can be hidden
        model.addAttribute("agesNow", freshnessLimits.get());
        if (!model.containsAttribute("ages")) {
            model.addAttribute("ages", AgesViews.stored(freshnessLimits.configured(), automation.stored().ages()));
        }
        model.addAttribute("netWorthChoice", businessInNetWorth.choice().value());
        model.addAttribute("netWorthCodes", java.util.Arrays.stream(BusinessInNetWorth.Choice.values()).map(BusinessInNetWorth.Choice::value).toList());
        model.addAttribute("notice", notice);
        model.addAttribute("error", error);
        return "settings-sources";
    }

    private String notificationsPage(Model model, String notificationNotice, String error) {
        model.addAttribute("notification", NotificationViews.section(notifications, clock, notificationNotice));
        if (!model.containsAttribute("phone")) {
            model.addAttribute("phone", NotificationViews.phone(notifications, false));
        }
        // The Change fold opens when one of its fields was refused, so the error is not hidden.
        model.addAttribute("formOpen", model.containsAttribute("thresholdError") || model.containsAttribute("businessThresholdError")
                || model.containsAttribute("digestDayError") || model.containsAttribute("digestTimeError"));
        model.addAttribute("error", error);
        return "settings-notifications";
    }

    private String backupPage(Model model, String notice, String error) {
        AutomationSettings.BackupPlan plan = automation.backup();
        AutomaticBackup.State state = automaticBackup.state();
        model.addAttribute("autoEveryCodes", java.util.Arrays.stream(AutomationSettings.BackupEvery.values()).map(AutomationSettings.BackupEvery::code).toList());
        model.addAttribute("autoEvery", plan.every().code());
        model.addAttribute("autoKeep", plan.keep());
        model.addAttribute("autoLast", automaticBackup.lastGood().map(this::moment).orElse(null));
        model.addAttribute("autoFailed", state.failing() ? moment(state.failedAt()) : null);
        model.addAttribute("autoReason", state.failing() ? state.reason().messageKey() : null);
        model.addAttribute("autoLate", !state.failing() && automaticBackup.needsAttention());
        model.addAttribute("autoSameDisk", automaticBackup.onTheSameDisk().orElse(false));
        List<AutomaticBackup.Copy> copies = automaticBackup.copies();
        boolean alike = copies.stream().map(copy -> moment(copy.madeAt())).distinct().count() < copies.size(); // two in one minute: the seconds tell them apart
        model.addAttribute("autoCopies", copies.stream().map(copy -> new CopyRow(copy.name(), moment(copy.madeAt())
                + (alike ? String.format(Locale.ROOT, ":%02d", copy.madeAt().atZone(clock.getZone()).getSecond()) : ""))).toList());
        model.addAttribute("autoFormOpen", model.containsAttribute("autoForm"));
        if (!model.containsAttribute("autoForm")) {
            model.addAttribute("autoForm", new AutoBackupForm(plan.every().code(), Integer.toString(plan.keep()), plan.folder() == null ? "" : plan.folder()));
        }
        model.addAttribute("hasPrevious", backups.hasPrevious());
        model.addAttribute("previousFrom", backups.previousFrom().map(this::moment).orElse(""));
        model.addAttribute("undoWord", BackupService.UNDO_WORD);
        model.addAttribute("notice", notice);
        model.addAttribute("error", error);
        return "settings-backup";
    }

    /** One block of Today on the appearance page: whether it is shown, may be hidden, can move up or down, and which of the two buttons has the focus. */
    record TodayBlock(String code, boolean shown, boolean optional, boolean up, boolean down, String focus) {
    }

    private String appearancePage(Model model, String error) {
        return appearancePage(model, error, null, false);
    }

    /** {@code moved} is the block that was moved just now, or null: the button that moved it has the focus, or the other one at the end of the list. */
    private String appearancePage(Model model, String error, TodayLayout.Block moved, boolean up) {
        model.addAttribute("languageChoice", Regional.language().code());
        model.addAttribute("languageCodes", java.util.Arrays.stream(Language.values()).map(Language::code).toList());
        model.addAttribute("themeChoice", themes.current().value());
        model.addAttribute("themeCodes", java.util.Arrays.stream(Theme.values()).map(Theme::value).toList());
        model.addAttribute("pagesChoice", pages.choice().value());
        List<TodayLayout.Item> items = todayLayout.items();
        model.addAttribute("todayBlocks", items.stream().map(item -> new TodayBlock(item.block().code(), item.shown(), item.block().optional(),
                item != items.getFirst(), item != items.getLast(),
                item.block() != moved ? null : item == items.getFirst() ? "down" : item == items.getLast() || up ? "up" : "down")).toList());
        model.addAttribute("movedBlock", moved == null ? null : moved.code());
        model.addAttribute("pagesCodes", java.util.Arrays.stream(OptionalPages.Choice.values()).map(OptionalPages.Choice::value).toList());
        boolean currencyCanChange = regional.currencyCanChange();
        model.addAttribute("currencyCanChange", currencyCanChange);
        if (currencyCanChange) {
            model.addAttribute("currencies", regionalText.currencies());
            model.addAttribute("currencyChoice", Regional.currency());
        }
        model.addAttribute("error", error);
        return "settings-appearance";
    }

    /**
     * Stores the language of every page (docs/decisions/languages.md). A missing or unknown one stores nothing and answers 400 with the page. The start
     * card on Today sends {@code from=today} and gets Today back, in the new language; any other {@code from} goes back to Appearance.
     */
    @PostMapping("/settings/language")
    String saveLanguage(@RequestParam(required = false) String language, @RequestParam(required = false) String from, Model model,
            HttpServletResponse response) {
        java.util.Optional<Language> chosen = Language.of(language);
        if (chosen.isEmpty()) {
            response.setStatus(HttpStatus.BAD_REQUEST.value());
            return appearancePage(model, "settings.language.invalid");
        }
        regional.chooseLanguage(chosen.get());
        return "today".equals(from) ? "redirect:/" : "redirect:/settings/appearance?language=saved";
    }

    /**
     * Stores the currency of the installation (docs/decisions/main-currency.md). An unknown one stores nothing and answers 400, another one than now while
     * an amount is stored changes nothing and answers 409, both with the page.
     */
    @PostMapping("/settings/currency")
    String saveCurrency(@RequestParam(defaultValue = "") String currency, Model model, HttpServletResponse response) {
        if (!Regional.supportedCurrencies().contains(currency)) {
            response.setStatus(HttpStatus.BAD_REQUEST.value());
            model.addAttribute("errorField", "currency-code");
            return appearancePage(model, "settings.currency.invalid");
        }
        if (!regional.chooseCurrency(currency)) {
            response.setStatus(HttpStatus.CONFLICT.value());
            return appearancePage(model, "settings.currency.refused");
        }
        return "redirect:/settings/appearance?currency=saved";
    }

    /** Stores which saving and budget pages are in the menu (issue #846). A missing or unknown value stores nothing and answers 400 with the page. */
    @PostMapping("/settings/pages")
    String savePages(@RequestParam(name = "pages", required = false) String choice, Model model, HttpServletResponse response) {
        java.util.Optional<OptionalPages.Choice> chosen = OptionalPages.Choice.of(choice);
        if (chosen.isEmpty()) {
            response.setStatus(HttpStatus.BAD_REQUEST.value());
            return appearancePage(model, "settings.pages.invalid");
        }
        pages.choose(chosen.get());
        return "redirect:/settings/appearance?pages=saved";
    }

    /** Stores how the business counts in net worth. A missing or unknown value stores nothing and answers 400 with the page. */
    @PostMapping("/settings/net-worth")
    String saveBusinessInNetWorth(@RequestParam(required = false) String business, Model model, HttpServletResponse response) {
        java.util.Optional<BusinessInNetWorth.Choice> chosen = BusinessInNetWorth.Choice.of(business);
        if (chosen.isEmpty()) {
            response.setStatus(HttpStatus.BAD_REQUEST.value());
            return sourcesPage(model, null, "settings.networth.invalid");
        }
        businessInNetWorth.choose(chosen.get());
        return "redirect:/settings/sources?netWorth=saved#net-worth";
    }

    // ----- theme (issue #305)

    /** Stores the theme the owner picked. A missing or unknown value stores nothing and answers 400 with the settings page. */
    @PostMapping("/settings/theme")
    String saveTheme(@RequestParam(required = false) String theme, Model model, HttpServletResponse response) {
        java.util.Optional<Theme> chosen = Theme.of(theme);
        if (chosen.isEmpty()) {
            response.setStatus(HttpStatus.BAD_REQUEST.value());
            return appearancePage(model, "settings.theme.invalid");
        }
        themes.set(chosen.get());
        return "redirect:/settings/appearance?theme=saved";
    }

    // ----- after-tax source

    /** Fetches the source once and waits for the answer (the exchange has a hard cap); a valid answer is stored like any other. */
    @PostMapping("/settings/after-tax/test")
    String testAfterTax() {
        AfterTaxService.TestResult result = afterTax.test();
        return "redirect:/settings/sources" + switch (result) {
            case OK -> "?afterTax=ok#after-tax";
            case FAILED -> "?afterTax=failed#after-tax";
            case BUSY -> "?afterTax=busy#after-tax";
            case NOT_CONFIGURED -> "#after-tax";
        };
    }

    /** "Same source, keep the list" (issue #626): the set-apart list counts again. Idempotent; nothing is deleted either way. */
    @PostMapping("/settings/business-fixed-costs/old-list/keep")
    String keepOldBusinessFixedCostsList() {
        boolean wasSetApart = businessFixedCosts.sourceChange().isPresent();
        businessFixedCosts.keepOldList();
        if (wasSetApart) {
            businessFixedCosts.start(BusinessFixedCostsService.Trigger.USER); // the answer starts one fetch (issue #685); a failure is recorded like any
        }
        return "redirect:/settings/sources?businessFixedCosts=kept#business-fixed-costs";
    }

    /**
     * "Same source, keep the history" (issue #45): the set-apart values count again. Asked from Settings or from the business build-up page
     * ({@code from=build-up}); any other {@code from} goes back to Settings. Idempotent.
     */
    @PostMapping("/settings/after-tax/old-history/keep")
    String keepOldAfterTaxHistory(@RequestParam(required = false) String from) {
        int kept = afterTax.keepOldHistory();
        if (kept > 0) {
            afterTax.start(AfterTaxService.Trigger.USER); // the answer starts one fetch (issue #685); a failure is recorded like any
        }
        return "build-up".equals(from) ? "redirect:/build-up/business" : "redirect:/settings/sources?afterTax=kept#after-tax";
    }

    /** The confirm page of "Remove the old history": what is set apart right now, and a button that does nothing else. */
    @GetMapping("/settings/after-tax/old-history/remove")
    String confirmRemoveOldAfterTaxHistory(Model model) {
        model.addAttribute("change", AfterTaxViews.sourceChange(afterTax, clock.getZone()));
        return "after-tax-remove-history";
    }

    /** Deletes what is set apart at this moment and nothing else; with nothing set apart it deletes nothing and says so. */
    @PostMapping("/settings/after-tax/old-history/remove")
    String removeOldAfterTaxHistory() {
        int removed = afterTax.removeOldHistory();
        if (removed > 0) {
            afterTax.start(AfterTaxService.Trigger.USER); // the answer starts one fetch (issue #685)
        }
        return "redirect:/settings/sources?afterTax=" + (removed > 0 ? "removed" : "none") + "#after-tax";
    }

    // ----- private-expenses source

    /** Fetches the source once and waits for the answer (the exchange has a hard cap); a valid answer is stored like any other. */
    @PostMapping("/settings/private-expenses/test")
    String testPrivateExpenses() {
        return privateExpensesDone(privateExpenses.test());
    }

    /** Asks from the start of last year, to pick up bookings the daily window cannot see. */
    @PostMapping("/settings/private-expenses/full")
    String fetchEverythingPrivateExpenses() {
        return privateExpensesDone(privateExpenses.fetchEverything());
    }

    /** The owner confirms the removal a held-back answer would have made: fetches again and applies it. */
    @PostMapping("/settings/private-expenses/confirm")
    String confirmPrivateExpenses() {
        return privateExpensesDone(privateExpenses.confirm());
    }

    private static String privateExpensesDone(PrivateExpensesService.Result result) {
        return "redirect:/settings/sources" + switch (result) {
            case OK -> "?privateExpenses=ok#private-expenses";
            case FAILED -> "?privateExpenses=failed#private-expenses";
            case BUSY -> "?privateExpenses=busy#private-expenses";
            case SOURCE_CHANGED -> "?privateExpenses=sourcechanged#private-expenses";
            case NOT_CONFIGURED, NOTHING_TO_CONFIRM -> "#private-expenses";
        };
    }

    /** "Same source" (issue #681): fetching goes on with the usual guard. Idempotent; nothing is deleted either way. */
    @PostMapping("/settings/private-expenses/old-source/same")
    String keepSamePrivateExpensesSource() {
        boolean wasHeld = privateExpenses.keepSameSource();
        if (wasHeld) {
            privateExpenses.start(PrivateExpensesService.Trigger.USER); // the answer starts one fetch (issue #685); a failure is recorded like any
        }
        return "redirect:/settings/sources?privateExpenses=" + (wasHeld ? "kept" : "none") + "#private-expenses";
    }

    /** The confirm page of "Another source": what is held right now, and a button that does nothing else. It changes nothing itself. */
    @GetMapping("/settings/private-expenses/old-source/another")
    String confirmAnotherPrivateExpensesSource(Model model) {
        model.addAttribute("change", PrivateExpensesViews.sourceChange(privateExpenses, clock.getZone()));
        return "private-expenses-another-source";
    }

    /** Marks the stored expenses no longer reported (nothing is deleted); with nothing held it changes nothing and says so. */
    @PostMapping("/settings/private-expenses/old-source/another")
    String anotherPrivateExpensesSource() {
        int marked = privateExpenses.anotherSource();
        if (marked >= 0) {
            privateExpenses.start(PrivateExpensesService.Trigger.USER); // the answer starts one fetch (issue #685), from the start of last year
        }
        return "redirect:/settings/sources?privateExpenses=" + (marked >= 0 ? "another" : "none") + "#private-expenses";
    }

    // ----- business-fixed-costs source (issue #175)

    /** Fetches the source once and waits for the answer (the exchange has a hard cap); a valid answer is stored like any other. */
    @PostMapping("/settings/business-fixed-costs/test")
    String testBusinessFixedCosts() {
        return "redirect:/settings/sources" + switch (businessFixedCosts.test()) {
            case OK -> "?businessFixedCosts=ok#business-fixed-costs";
            case FAILED -> "?businessFixedCosts=failed#business-fixed-costs";
            case BUSY -> "?businessFixedCosts=busy#business-fixed-costs";
            case NOT_CONFIGURED -> "#business-fixed-costs";
        };
    }

    // ----- notifications (issue #318)

    /** Makes an address with a random name on the public server, for the phone to subscribe to. {@code link} lets a message link back to this dashboard. */
    @PostMapping("/settings/notifications/phone")
    String makePhoneAddress(@RequestParam(required = false) String link, HttpServletRequest request) {
        String base = link == null ? null : linkBase(request);
        NotificationService.AddressChange change = notifications.changeAddress(address -> address.makeRandom(base));
        return change == NotificationService.AddressChange.REFUSED ? "redirect:/settings/notifications#phone" : addressSaved("address", change, link != null);
    }

    /** Stores the address of a topic on another server. What is no such address stores nothing and answers 400, the form keeping what was typed. */
    @PostMapping("/settings/notifications/address")
    String savePhoneAddress(@RequestParam(defaultValue = "") String address, @RequestParam(required = false) String link, HttpServletRequest request, Model model,
            HttpServletResponse response) {
        String base = link == null ? null : linkBase(request);
        NotificationService.AddressChange change = notifications.changeAddress(phone -> phone.set(address, base));
        if (change == NotificationService.AddressChange.REFUSED) {
            response.setStatus(HttpStatus.BAD_REQUEST.value());
            model.addAttribute("errorField", "address");
            model.addAttribute("typedAddress", address);
            model.addAttribute("typedLink", link != null);
            return notificationsPage(model, null, "error.phone.address");
        }
        return addressSaved("address", change, link != null);
    }

    /** Back to the address of the configuration, or to no messages at all. */
    @PostMapping("/settings/notifications/address/remove")
    String removePhoneAddress() {
        return addressSaved("removed", notifications.changeAddress(address -> {
            address.remove();
            return true;
        }), false);
    }

    /** Back to the part of the phone, with what else the owner has to know: amounts were switched off, or the link they asked for is not there. */
    private String addressSaved(String notice, NotificationService.AddressChange change, boolean linkAsked) {
        boolean linked = notifications.address().channel().map(channel -> channel.clickBase() != null).orElse(false);
        return "redirect:/settings/notifications?notification=" + notice + (change == NotificationService.AddressChange.AMOUNTS_OFF ? "&amounts=off" : "")
                + (linkAsked && !linked ? "&link=none" : "") + "#phone";
    }

    /** What a message links to: the address the installer configured, else the one this page was opened at. */
    private String linkBase(HttpServletRequest request) {
        return notifications.configuredLink() != null ? notifications.configuredLink() : NotificationViews.dashboardAddress(request.getHeader("Origin"));
    }

    /** Sends the test message and waits for the answer (the exchange has a hard cap). */
    @PostMapping("/settings/notifications/test")
    String testNotification() {
        String part = notifications.address().channel().isPresent() ? "#phone" : ""; // the button that was pressed is there
        return "redirect:/settings/notifications" + switch (notifications.sendTest()) {
            case SENT -> "?notification=sent" + part;
            case FAILED -> "?notification=failed" + part;
            case BUSY -> "?notification=busy" + part;
            case NOT_CONFIGURED -> "";
        };
    }

    /**
     * Stores the include switch, the free-to-spend threshold (issue #320) and the kinds the form showed: {@code shown} lists the switch rows the page
     * had, {@code kind} the ones that are ticked. A kind that is not in {@code shown} keeps what is stored (a page opened before an upgrade that adds
     * a kind does not switch it off). A code that is not a switchable kind, a ticked one that was not shown, or a threshold that is not an amount from
     * 0 to 1,000,000.00 stores nothing and answers 400 with the settings page. A form without the threshold field keeps the stored threshold. The
     * same holds for the Business available threshold (issue #439), field {@code businessAvailableBelow}.
     */
    @PostMapping("/settings/notifications")
    String saveNotifications(@RequestParam(name = "include", required = false) String include,
            @RequestParam(name = "freeToSpendBelow", required = false) String freeToSpendBelow,
            @RequestParam(name = "businessAvailableBelow", required = false) String businessAvailableBelow,
            @RequestParam(name = "digestDay", required = false) String digestDay,
            @RequestParam(name = "digestTime", required = false) String digestTime,
            @RequestParam(name = "shown", required = false) List<String> shown,
            @RequestParam(name = "kind", required = false) List<String> kinds, Model model, HttpServletResponse response) {
        Long below = null; // a form without the field keeps the stored threshold; an empty field is zero
        if (freeToSpendBelow != null) {
            below = threshold(freeToSpendBelow);
            if (below < 0 || below > NotificationService.MAX_THRESHOLD_CENTS) {
                model.addAttribute("thresholdError", true); // shown next to the field, which keeps what was typed and takes the focus
                model.addAttribute("typedThreshold", freeToSpendBelow);
            }
        }
        Long businessBelow = null; // the same for Business available (issue #439)
        if (businessAvailableBelow != null) {
            businessBelow = threshold(businessAvailableBelow);
            if (businessBelow < 0 || businessBelow > NotificationService.MAX_THRESHOLD_CENTS) {
                model.addAttribute("businessThresholdError", true);
                model.addAttribute("typedBusinessThreshold", businessAvailableBelow);
            }
        }
        Integer day = null; // a form without the digest fields keeps the stored day and time
        if (digestDay != null) {
            day = digestDay.matches("[1-7]") ? Integer.valueOf(digestDay) : null;
            if (day == null) {
                model.addAttribute("digestDayError", true);
            }
        }
        if (digestTime != null && !NotificationService.validDigestTime(digestTime)) {
            model.addAttribute("digestTimeError", true);
            model.addAttribute("typedDigestTime", digestTime);
        }
        if (model.containsAttribute("thresholdError") || model.containsAttribute("businessThresholdError") || model.containsAttribute("digestDayError") || model.containsAttribute("digestTimeError")) {
            response.setStatus(HttpStatus.BAD_REQUEST.value());
            return notificationsPage(model, null, null);
        }
        Set<NotificationKind> shownKinds = new LinkedHashSet<>();
        for (String code : shown == null ? List.<String>of() : shown) {
            Optional<NotificationKind> kind = NotificationKind.ofCode(code).filter(NotificationKind::switchable);
            if (kind.isEmpty()) {
                response.setStatus(HttpStatus.BAD_REQUEST.value());
                return notificationsPage(model, null, "notifications.kind.invalid");
            }
            shownKinds.add(kind.get());
        }
        Set<NotificationKind> on = new HashSet<>();
        for (String code : kinds == null ? List.<String>of() : kinds) {
            Optional<NotificationKind> kind = NotificationKind.ofCode(code).filter(NotificationKind::switchable).filter(shownKinds::contains);
            if (kind.isEmpty()) {
                response.setStatus(HttpStatus.BAD_REQUEST.value());
                return notificationsPage(model, null, "notifications.kind.invalid");
            }
            on.add(kind.get());
        }
        Map<NotificationKind, Boolean> switches = new LinkedHashMap<>();
        shownKinds.forEach(kind -> switches.put(kind, on.contains(kind)));
        NotificationService.DigestSchedule before = notifications.digestSchedule();
        notifications.save(include != null, below, businessBelow, day, digestTime, switches);
        if (!before.equals(notifications.digestSchedule())) {
            digestScheduler.reschedule();
        }
        return "redirect:/settings/notifications?notification=saved";
    }

    /** A threshold as typed: empty is zero, an amount is its cents, anything else is -1 (refused by the caller). */
    private static long threshold(String typed) {
        try {
            return typed.isBlank() ? 0L : Money.parse(typed).cents();
        } catch (AmountFormatException e) {
            return -1L;
        }
    }

    // ----- forecast warning (issue #210)

    /**
     * Stores the threshold below which the overview and the notification warn about the lowest expected balance. An empty field goes back to the
     * configuration ({@code finances.forecast.warn-below-euros}); anything that is not an amount from 0 to 1,000,000.00 stores nothing and
     * answers 400 with the settings page, the field keeping what was typed.
     */
    @PostMapping("/settings/forecast")
    String saveForecastWarning(@RequestParam(name = "warnBelow", required = false) String warnBelow, Model model, HttpServletResponse response) {
        String typed = warnBelow == null ? "" : warnBelow;
        Long cents = typed.isBlank() ? null : threshold(typed);
        if (cents != null && (cents < 0 || cents > NotificationService.MAX_THRESHOLD_CENTS)) {
            model.addAttribute("forecastThresholdError", true);
            model.addAttribute("typedForecastThreshold", typed);
            response.setStatus(HttpStatus.BAD_REQUEST.value());
            return sourcesPage(model, null, null);
        }
        notifications.saveForecastWarnBelow(cents);
        return "redirect:/settings/sources?forecast=saved#forecast";
    }

    // ----- the daily update and the limits for out-of-date figures (docs/decisions/more-settings.md)

    /** Stores the time of the daily update; an empty field goes back to the configuration. The next run is queued at the new time at once. */
    @PostMapping("/settings/daily-update")
    String saveDailyUpdate(@RequestParam(defaultValue = "") String time, Model model, HttpServletResponse response) {
        java.util.Optional<java.time.LocalTime> chosen = AutomationSettings.time(time.strip());
        if (!time.isBlank() && chosen.isEmpty()) {
            response.setStatus(HttpStatus.BAD_REQUEST.value());
            model.addAttribute("dailyUpdateError", true);
            model.addAttribute("typedDailyUpdate", time);
            return sourcesPage(model, null, null);
        }
        automation.setSyncTime(chosen.orElse(null));
        syncScheduler.reschedule();
        return "redirect:/settings/sources?dailyUpdate=saved#daily-update";
    }

    /** Stores after how long a figure is out of date; an empty field goes back to the configuration. One field that is refused stores nothing of the form. */
    @PostMapping("/settings/ages")
    String saveAges(@RequestParam Map<String, String> typed, Model model, HttpServletResponse response) {
        AgesViews.Read read = AgesViews.read(typed);
        if (!read.refused().isEmpty()) {
            response.setStatus(HttpStatus.BAD_REQUEST.value());
            model.addAttribute("ages", AgesViews.typed(freshnessLimits.configured(), typed, read.refused()));
            return sourcesPage(model, null, null);
        }
        automation.setAges(read.ages());
        return "redirect:/settings/sources?ages=saved#ages";
    }

    /** What Today shows and in which order. A button of a block moves it one place; the ticks are stored with every button, so none is lost by moving. */
    @PostMapping("/settings/today")
    String saveToday(@RequestParam(name = "order", required = false) List<String> order, @RequestParam(name = "show", required = false) List<String> show,
            @RequestParam(defaultValue = "") String up, @RequestParam(defaultValue = "") String down, @RequestParam(defaultValue = "") String reset) {
        if (!reset.isEmpty()) {
            todayLayout.reset();
            return "redirect:/settings/appearance?today=saved#today";
        }
        List<TodayLayout.Block> blocks = blocks(order);
        java.util.Optional<TodayLayout.Block> moved = TodayLayout.Block.of(up.isEmpty() ? down : up);
        if (moved.isPresent()) {
            blocks = TodayLayout.moved(blocks, moved.get(), !up.isEmpty());
        }
        todayLayout.save(blocks, java.util.Set.copyOf(blocks(show)));
        // No fragment behind a move: with one, the browser leaves the button that was pressed without the focus.
        return "redirect:/settings/appearance?today=saved" + moved.map(block -> (up.isEmpty() ? "&down=" : "&up=") + block.code()).orElse("#today");
    }

    /** The blocks of these names, each once; a name that is not a block is left out. */
    private static List<TodayLayout.Block> blocks(List<String> codes) {
        return codes == null ? List.of() : codes.stream().flatMap(code -> TodayLayout.Block.of(code).stream()).distinct().toList();
    }

    // ----- download

    @PostMapping("/settings/backup/download")
    void download(HttpServletResponse response) throws IOException {
        try (PreparedBackup backup = backups.prepare()) {
            response.setContentType("application/zip");
            response.setHeader(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"" + backup.fileName() + "\"");
            response.setHeader(HttpHeaders.CACHE_CONTROL, "no-store");
            backup.writeTo(response.getOutputStream());
            response.flushBuffer();
        } catch (BackupException e) {
            if (!response.isCommitted()) {
                response.sendRedirect("/settings/backup?failed=" + e.reason().name().toLowerCase(Locale.ROOT));
            }
        }
    }

    // ----- export to CSV (issue #163)

    /** One zip with one CSV file per table. Streamed: nothing is kept in memory or on disk. A failure half way leaves a broken zip, never a whole one. */
    @PostMapping("/settings/export")
    void export(HttpServletResponse response) throws IOException {
        response.setContentType("application/zip");
        response.setHeader(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"" + export.fileName() + "\"");
        response.setHeader(HttpHeaders.CACHE_CONTROL, "no-store");
        export.write(response.getOutputStream());
        response.flushBuffer();
    }

    // ----- restore: upload and check, then confirm

    @PostMapping("/settings/backup/check")
    String check(@RequestParam(value = "file", required = false) MultipartFile file, Model model, HttpServletResponse response) {
        try {
            if (file == null || file.isEmpty()) {
                throw new BackupException(BackupException.Reason.NOT_A_BACKUP, "No file.");
            }
            RestorePlan plan;
            try (InputStream in = file.getInputStream()) {
                plan = backups.stage(in);
            }
            return "redirect:/settings/backup/restore/" + plan.token();
        } catch (IOException e) {
            return refused(model, response, new BackupException(BackupException.Reason.FAILED, "Upload failed.", e));
        } catch (BackupException e) {
            return refused(model, response, e);
        }
    }

    // ----- automatic backups (docs/decisions/automatic-backups.md)

    /** Stores how often a copy is made, how many are kept and where. A folder that is not there or cannot be used is refused, so it is not found out later. */
    @PostMapping("/settings/backup/automatic")
    String automaticBackup(@RequestParam(defaultValue = "") String every, @RequestParam(defaultValue = "") String keep, @RequestParam(defaultValue = "") String folder,
            Model model, HttpServletResponse response) {
        java.util.Optional<AutomationSettings.BackupEvery> often = AutomationSettings.BackupEvery.of(every);
        int copies = keep.strip().matches("[0-9]{1,3}") ? Integer.parseInt(keep.strip()) : 0;
        String typed = folder.strip();
        String error = null;
        String field = null;
        if (often.isEmpty()) {
            error = "error.autobackup.every";
            field = "every";
        } else if (copies < 1 || copies > AutomationSettings.MAX_BACKUPS) {
            error = "error.autobackup.keep";
            field = "keep";
        } else if (!typed.isEmpty()) {
            error = automaticBackup.check(typed).map(AutomaticBackup.Reason::messageKey).orElse(null);
            field = error == null ? null : "folder";
        }
        if (error != null) {
            response.setStatus(HttpStatus.BAD_REQUEST.value());
            model.addAttribute("errorField", field);
            model.addAttribute("autoForm", new AutoBackupForm(every, keep, folder));
            return backupPage(model, null, error);
        }
        AutomationSettings.BackupPlan before = automation.backup();
        automation.setBackup(new AutomationSettings.BackupPlan(often.get(), copies, typed.isEmpty() ? null : typed));
        boolean failed = automaticBackup.planChanged(before) && automaticBackup.make().isPresent();
        return "redirect:/settings/backup?" + (failed ? "failed=copy" : "done=plan");
    }

    /** Makes a copy now: also how the owner finds out that the folder works. */
    @PostMapping("/settings/backup/automatic/now")
    String automaticBackupNow() {
        return "redirect:/settings/backup" + (automaticBackup.make().isEmpty() ? "?done=copy" : "?failed=copy");
    }

    /** Checks one of the automatic copies, then asks to confirm the restore like for an uploaded file. */
    @PostMapping("/settings/backup/automatic/check")
    String checkCopy(@RequestParam(defaultValue = "") String name, Model model, HttpServletResponse response) {
        try {
            return "redirect:/settings/backup/restore/" + automaticBackup.stage(name).token();
        } catch (BackupException e) {
            response.setStatus(HttpStatus.BAD_REQUEST.value());
            return backupPage(model, null, switch (e.reason()) { // the texts of an upload would send the owner to another form
                case UNKNOWN_UPLOAD -> "autobackup.copy.gone";
                case NOT_A_BACKUP, DAMAGED -> "autobackup.copy.damaged";
                default -> e.reason().messageKey();
            });
        }
    }

    /** The form for automatic backups as it was typed, or as it is stored. */
    record AutoBackupForm(String every, String keep, String folder) {
    }

    /** One automatic copy on the page. */
    record CopyRow(String name, String madeAt) {
    }

    @GetMapping("/settings/backup/restore/{token}")
    String confirmForm(@PathVariable String token, Model model, HttpServletResponse response) {
        try {
            return confirmPage(model, backups.staged(token), null);
        } catch (BackupException e) {
            return refused(model, response, e);
        }
    }

    @PostMapping("/settings/backup/restore/{token}")
    String restore(@PathVariable String token, @RequestParam(defaultValue = "") String confirm, Model model, HttpServletResponse response) {
        try {
            backups.restore(token, confirm);
            regional.refresh(); // first: the restored database may be in another currency
            afterTax.claimUnmarked(); // values of a backup from before the source was recorded count as this source's (issue #45)
            privateExpenses.claimUnmarked(); // so does the applied answer of a backup from before V66 (issue #681)
            businessFixedCosts.claimUnmarked(); // so does the list of a backup from before V62 (issue #626)
            categories.catchUpAfterChange();
            fixedCosts.afterChange();
            syncScheduler.reschedule(); // the other data may hold another time for the daily update
            return "redirect:/settings/backup?done=restored";
        } catch (BackupException e) {
            if (e.reason() == BackupException.Reason.NOT_CONFIRMED) {
                try {
                    response.setStatus(HttpStatus.BAD_REQUEST.value());
                    return confirmPage(model, backups.staged(token), e.reason().messageKey());
                } catch (BackupException gone) {
                    return refused(model, response, gone);
                }
            }
            return refused(model, response, e);
        }
    }

    @PostMapping("/settings/backup/restore/{token}/cancel")
    String cancel(@PathVariable String token) {
        backups.discardStaged(token);
        return "redirect:/settings/backup";
    }

    private String confirmPage(Model model, RestorePlan plan, String error) {
        model.addAttribute("plan", plan);
        model.addAttribute("manifest", plan.manifest());
        model.addAttribute("madeAt", moment(plan.manifest().createdAt()));
        model.addAttribute("restoreWord", BackupService.RESTORE_WORD);
        model.addAttribute("error", error);
        model.addAttribute("errorField", error == null ? null : "confirm");
        return "restore-confirm";
    }

    // ----- undo

    @PostMapping("/settings/backup/undo")
    String undo(@RequestParam(defaultValue = "") String confirm, Model model, HttpServletResponse response) {
        try {
            backups.undoRestore(confirm);
            regional.refresh();
            afterTax.claimUnmarked();
            privateExpenses.claimUnmarked();
            businessFixedCosts.claimUnmarked();
            categories.catchUpAfterChange();
            fixedCosts.afterChange();
            syncScheduler.reschedule(); // the other data may hold another time for the daily update
            return "redirect:/settings/backup?done=undone";
        } catch (BackupException e) {
            return refused(model, response, e, e.reason() == BackupException.Reason.NOT_CONFIRMED ? "undo-confirm" : null);
        }
    }

    private String refused(Model model, HttpServletResponse response, BackupException e) {
        return refused(model, response, e, FieldErrors.field(e.reason().messageKey()));
    }

    /** The settings page with the reason a backup action was refused; {@code field} is the field of the posted form it belongs to (or null). */
    private String refused(Model model, HttpServletResponse response, BackupException e, String field) {
        model.addAttribute("errorField", field);
        response.setStatus(e.reason() == BackupException.Reason.BUSY || e.reason() == BackupException.Reason.FAILED
                ? HttpStatus.SERVICE_UNAVAILABLE.value() : HttpStatus.BAD_REQUEST.value());
        return backupPage(model, null, e.reason().messageKey());
    }

    private String moment(Instant instant) {
        return DateText.moment(instant, clock.getZone());
    }
}
