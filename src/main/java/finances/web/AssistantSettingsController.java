package finances.web;

import finances.accounts.TransactionException;
import finances.assistant.AssistantAccess;
import finances.assistant.AssistantChanges;
import finances.assistant.AssistantEdits;
import finances.categories.BudgetException;
import finances.categories.CategoryException;
import finances.money.Money;
import finances.money.Regional;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import org.springframework.context.MessageSource;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import tools.jackson.databind.JsonNode;

/**
 * Settings, AI assistant (docs/decisions/ai-assistant.md): switching the access on and off, how far it goes, and what the assistant changed, each with a
 * button that puts it back. The key is in the answer to the form that made it and nowhere else. Nothing here logs.
 */
@Controller
class AssistantSettingsController {

    /** How many changes the page lists. */
    static final int SHOWN = 50;

    private final AssistantAccess access;
    private final AssistantChanges changes;
    private final AssistantEdits edits;
    private final MessageSource messages;
    private final Clock clock;

    AssistantSettingsController(AssistantAccess access, AssistantChanges changes, AssistantEdits edits, MessageSource messages, Clock clock) {
        this.access = access;
        this.changes = changes;
        this.edits = edits;
        this.messages = messages;
        this.clock = clock;
    }

    /** One change as the page shows it. */
    record Row(long id, String when, String what, boolean undone) {
    }

    @GetMapping("/settings/assistant")
    String page(@RequestParam(required = false) String done, Model model) {
        if (done != null && List.of("off", "level", "undone").contains(done)) {
            model.addAttribute("notice", "assistant.done." + done);
        }
        return show(model, null);
    }

    /** Makes a key and shows it once: a redirect would lose it, so this answers with the page itself. */
    @PostMapping("/settings/assistant/key")
    String makeKey(@RequestParam(required = false) String level, HttpServletRequest request, Model model, HttpServletResponse response) {
        Optional<AssistantAccess.Level> chosen = AssistantAccess.Level.of(level);
        if (chosen.isEmpty()) {
            return refused(model, response, "assistant.level.invalid");
        }
        String address = NotificationViews.dashboardAddress(request.getHeader("Origin"));
        String key = access.makeKey(chosen.get());
        response.setHeader("Cache-Control", "no-store");
        model.addAttribute("key", key);
        model.addAttribute("address", (address == null ? "https://<host>" : address) + "/mcp");
        model.addAttribute("addressKnown", address != null);
        return show(model, null);
    }

    @PostMapping("/settings/assistant/level")
    String changeLevel(@RequestParam(required = false) String level, Model model, HttpServletResponse response) {
        Optional<AssistantAccess.Level> chosen = AssistantAccess.Level.of(level);
        if (chosen.isEmpty()) {
            return refused(model, response, "assistant.level.invalid");
        }
        return access.change(chosen.get()) ? "redirect:/settings/assistant?done=level" : "redirect:/settings/assistant";
    }

    @PostMapping("/settings/assistant/off")
    String switchOff() {
        access.switchOff();
        return "redirect:/settings/assistant?done=off";
    }

    /** Puts one change back. What cannot be put back any more is answered with the page and the reason. */
    @PostMapping("/settings/assistant/changes/{id}/undo")
    String undo(@PathVariable long id, Model model, HttpServletResponse response) {
        try {
            if (edits.undo(id).back() > 0) {
                return "redirect:/settings/assistant?done=undone";
            }
        } catch (CategoryException | BudgetException | TransactionException e) {
            // nothing was put back: answered below
        }
        response.setStatus(HttpStatus.CONFLICT.value());
        changes.newest(SHOWN).stream().filter(change -> change.id() == id).findFirst().ifPresent(change -> model.addAttribute("refusedChange", what(change)));
        return show(model, null);
    }

    private String refused(Model model, HttpServletResponse response, String error) {
        response.setStatus(HttpStatus.BAD_REQUEST.value());
        return show(model, error);
    }

    private String show(Model model, String error) {
        model.addAttribute("error", error);
        model.addAttribute("level", access.level().map(AssistantAccess.Level::code).orElse(null));
        model.addAttribute("since", access.since().map(at -> DateText.moment(at, clock.getZone())).orElse(null));
        model.addAttribute("levels", Arrays.stream(AssistantAccess.Level.values()).map(AssistantAccess.Level::code).toList());
        model.addAttribute("changes", changes.newest(SHOWN).stream()
                .map(change -> new Row(change.id(), when(change.at()), what(change), change.undone())).toList());
        return "settings-assistant";
    }

    private String when(Instant at) {
        return DateText.shortDate(LocalDate.ofInstant(at, clock.getZone()), LocalDate.now(clock)) + ", " + DateText.time(at, clock.getZone());
    }

    /** A change in one sentence. */
    private String what(AssistantChanges.Change change) {
        JsonNode detail = change.detail();
        String name = detail.path("name").asString("");
        return switch (change.tool()) {
            case "set_category" -> detail.path("set").isNumber() ? text("assistant.change.category", which(detail), name)
                    : text("assistant.change." + detail.path("set").asString("none"), which(detail));
            case "categorise_older_payee" -> text("assistant.change.older", detail.path("count").asInt(), detail.path("payee").asString(""), name);
            case "add_rule" -> text("assistant.change.rule", name);
            case "add_category" -> text("assistant.change.add", name);
            case "rename_category" -> text("assistant.change.rename", detail.path("before").asString(""), name);
            case "set_note" -> text("assistant.change.note", which(detail));
            case "set_budget" -> budget(detail, name);
            default -> change.tool().replace('_', ' ').toLowerCase(Locale.ROOT);
        };
    }

    /** One transaction by its payee and day, more of them by their number. */
    private String which(JsonNode detail) {
        if (!detail.hasNonNull("date")) {
            return text("assistant.change.several", detail.path("count").asInt());
        }
        String day = DateText.shortDate(LocalDate.parse(detail.get("date").stringValue()), LocalDate.now(clock));
        return detail.hasNonNull("payee") ? detail.get("payee").stringValue() + ", " + day : text("assistant.change.of", day);
    }

    private String budget(JsonNode detail, String name) {
        String now = amount(detail, "monthly_limit");
        String before = amount(detail, "before");
        if (now == null) {
            return before == null ? text("assistant.change.noBudget", name) : text("assistant.change.noBudget.was", name, before);
        }
        return before == null ? text("assistant.change.budget", name, now) : text("assistant.change.budget.was", name, now, before);
    }

    private static String amount(JsonNode detail, String field) {
        return detail.hasNonNull(field) ? Money.parse(detail.get(field).stringValue()).format() : null;
    }

    private String text(String key, Object... values) {
        return messages.getMessage(key, values, Regional.locale());
    }
}
