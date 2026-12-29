package finances.assistant;

import finances.accounts.TransactionException;
import finances.categories.BudgetException;
import finances.categories.CategoryException;
import finances.data.VisitMemory;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * The tools of the assistant: what each is called, does and takes is in {@code assistant/tools.json}, and this class runs them. Which tools there are depends
 * on how far the access goes. A tool that fails is logged by its name and the kind of error only (hard rule 11).
 */
@Component
class AssistantTools {

    /** What a call gave: the answer, or why it was refused. */
    record Result(String text, boolean refused) {
    }

    private static final Logger LOG = LoggerFactory.getLogger(AssistantTools.class);
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final JsonNode RESOURCE = resource();

    private final AssistantReads reads;
    private final AssistantEdits edits;
    private final TransactionTemplate transaction;

    AssistantTools(AssistantReads reads, AssistantEdits edits, PlatformTransactionManager manager) {
        this.reads = reads;
        this.edits = edits;
        this.transaction = new TransactionTemplate(manager);
    }

    private static JsonNode resource() {
        try (InputStream in = AssistantTools.class.getResourceAsStream("/assistant/tools.json")) {
            return JSON.readTree(in.readAllBytes());
        } catch (IOException e) {
            throw new IllegalStateException("assistant/tools.json cannot be read", e);
        }
    }

    /** What the assistant is told before it uses anything. */
    static String instructions() {
        return RESOURCE.get("instructions").stringValue();
    }

    /** The tools for a level as the protocol describes them, always in the same order. */
    static List<JsonNode> list(AssistantAccess.Level level) {
        List<JsonNode> tools = new ArrayList<>();
        for (JsonNode one : RESOURCE.get("tools")) {
            boolean edits = one.get("level").stringValue().equals("edit");
            if (!edits || level == AssistantAccess.Level.EDIT) {
                ObjectNode tool = ((ObjectNode) one).deepCopy();
                tool.remove("level");
                tool.putObject("annotations").put("readOnlyHint", !edits).put("destructiveHint", edits).put("openWorldHint", false);
                tools.add(tool);
            }
        }
        return tools;
    }

    private static Optional<JsonNode> find(String name, AssistantAccess.Level level) {
        return list(level).stream().filter(tool -> tool.get("name").stringValue().equals(name)).findFirst();
    }

    /** Runs a tool; empty when this level has no tool with that name. */
    Optional<Result> call(String name, JsonNode arguments, AssistantAccess.Level level) {
        return find(name, level).map(tool -> {
            boolean reading = tool.get("annotations").get("readOnlyHint").booleanValue();
            if (reading) {
                VisitMemory.begin(); // as for a page: one answer asks the same things many times
            }
            try {
                return new Result(JSON.writeValueAsString(Answer.masked(run(name, checked(tool, arguments), level))), false);
            } catch (ToolRefused e) {
                return new Result(e.getMessage(), true);
            } catch (CategoryException e) {
                return refused(e.reason(), e.field());
            } catch (TransactionException e) {
                return refused(e.reason(), "transaction");
            } catch (BudgetException e) {
                return refused(e.reason(), "budget");
            } catch (RuntimeException e) {
                LOG.warn("The assistant's tool {} failed ({}).", name, e.getClass().getSimpleName());
                return new Result("The app could not do this. Look at the data again before you retry a change: it may have been made.", true);
            } finally {
                if (reading) {
                    VisitMemory.end();
                }
            }
        });
    }

    private static Result refused(Enum<?> reason, String about) {
        return new Result("The app refused this: " + reason.name().toLowerCase(Locale.ROOT).replace('_', ' ') + (about == null ? "" : " (" + about + ")") + ". Nothing was changed.", true);
    }

    /** An argument the tool does not have is refused: a filter with a typing mistake would otherwise find everything. */
    private static Arguments checked(JsonNode tool, JsonNode arguments) {
        JsonNode given = arguments == null || arguments.isNull() ? JSON.createObjectNode() : arguments;
        if (!given.isObject()) {
            throw new ToolRefused("The arguments must be an object.");
        }
        JsonNode known = tool.get("inputSchema").get("properties");
        String unknown = given.propertyNames().stream().filter(name -> !known.has(name)).collect(Collectors.joining(", "));
        if (!unknown.isEmpty()) {
            throw new ToolRefused("This tool has no argument named " + unknown + ".");
        }
        return new Arguments(given);
    }

    private Map<String, Object> run(String name, Arguments given, AssistantAccess.Level level) {
        return switch (name) {
            case "get_overview" -> reads.overview(level);
            case "get_spending_per_month" -> reads.spendingPerMonth(given);
            case "get_month" -> reads.month(given);
            case "get_category" -> reads.category(given);
            case "list_transactions" -> reads.transactions(given);
            case "list_to_categorise" -> reads.toCategorise(given);
            case "list_categories" -> reads.categories();
            case "get_plans" -> reads.plans();
            case "list_changes" -> reads.changes(given);
            case "set_category" -> noted(() -> edits.setCategory(given));
            case "categorise_older_payee" -> noted(() -> edits.categoriseOlderPayee(given));
            case "add_rule" -> noted(() -> edits.addRule(given));
            case "add_category" -> noted(() -> edits.addCategory(given));
            case "rename_category" -> noted(() -> edits.renameCategory(given));
            case "set_note" -> noted(() -> edits.setNote(given));
            case "set_budget" -> noted(() -> edits.setBudget(given));
            case "undo_change" -> edits.undo(given);
            default -> throw new IllegalStateException("a tool without code");
        };
    }

    /** The change and the note of it are stored together or not at all, so there is no change that cannot be put back. */
    private Map<String, Object> noted(Supplier<Map<String, Object>> edit) {
        return transaction.execute(status -> edit.get());
    }

    /** A stored detail as plain maps and lists, so that it is masked like the rest of an answer. */
    static Object plain(JsonNode node) {
        return JSON.treeToValue(node, Object.class);
    }
}
