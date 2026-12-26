package finances.settings;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.EnumSet;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

/**
 * Which blocks Today shows and in which order (docs/decisions/more-settings.md). Hiding a block hides nothing that needs the owner: {@link Block#NEEDS}, with what
 * is out of date, can be moved and never hidden. Like the theme it is read on every page and never cached.
 */
@Service
public class TodayLayout {

    /** The blocks, in the order of the app. A block added later goes behind the ones an owner ordered before it existed, and is shown. */
    public enum Block {
        SPENT, NUMBER, NEEDS, COMING, BUDGETS, RESERVED, GOALS, ACCOUNTS;

        public String code() {
            return name().toLowerCase(Locale.ROOT);
        }

        /** Whether the owner may hide it. */
        public boolean optional() {
            return this != NEEDS;
        }

        /** A small card, that stands beside other small cards on a wide screen. */
        boolean card() {
            return ordinal() >= COMING.ordinal();
        }

        /** What is planned: these stand under each other in one cell of the grid when they are neighbours. */
        boolean stacks() {
            return this == BUDGETS || this == RESERVED || this == GOALS;
        }

        public static Optional<Block> of(String code) {
            return Arrays.stream(values()).filter(block -> block.code().equals(code)).findFirst();
        }
    }

    /** One block and whether it is shown. */
    public record Item(Block block, boolean shown) {
    }

    /**
     * What the page draws, top to bottom: a large block, the number with what needs the owner under it, or a grid of small cards.
     *
     * @param kind {@code spent}, {@code top} or {@code grid}
     * @param cells the blocks by {@link Block#code()}; a grid has one or more in each cell, the others have one cell
     */
    public record Part(String kind, List<List<String>> cells) {

        public boolean has(String code) {
            return cells.stream().anyMatch(cell -> cell.contains(code));
        }

        /** Whether the blocks of this cell stand in a stack: what is planned always does, so a second one that comes or goes moves nothing else. */
        public boolean stack(List<String> cell) {
            return Block.of(cell.getFirst()).orElseThrow().stacks();
        }
    }

    private final JdbcClient jdbc;

    public TodayLayout(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** What is stored, null when the owner changed nothing. */
    public String stored() {
        return jdbc.sql("select today_blocks from appearance where id = 1").query((rs, row) -> Optional.ofNullable(rs.getString(1))).optional()
                .flatMap(value -> value).orElse(null);
    }

    public List<Item> items() {
        return read(stored());
    }

    /** Every block once, whatever is stored: a name this version does not know is left out, one that is missing is shown at the end. */
    static List<Item> read(String stored) {
        List<Item> items = new ArrayList<>();
        Set<Block> seen = EnumSet.noneOf(Block.class);
        for (String word : stored == null || stored.isBlank() ? new String[0] : stored.strip().split("\\s+")) {
            boolean hidden = word.startsWith("-");
            Block.of(hidden ? word.substring(1) : word).filter(seen::add).ifPresent(block -> items.add(new Item(block, !hidden || !block.optional())));
        }
        for (Block block : Block.values()) {
            if (seen.add(block)) {
                items.add(new Item(block, true));
            }
        }
        return List.copyOf(items);
    }

    /** Stores the order as given and what is shown. A block that is not in {@code order} keeps its place at the end. */
    public void save(List<Block> order, Set<Block> shown) {
        String value = read(order.stream().map(Block::code).collect(Collectors.joining(" "))).stream()
                .map(item -> (shown.contains(item.block()) || !item.block().optional() ? "" : "-") + item.block().code()).collect(Collectors.joining(" "));
        jdbc.sql("update appearance set today_blocks = ? where id = 1").param(value).update();
    }

    /** The order of the app again, with every block shown. */
    public void reset() {
        jdbc.sql("update appearance set today_blocks = null where id = 1").update();
    }

    /** {@code order} with {@code block} one place up or down; unchanged at the end of the list. */
    public static List<Block> moved(List<Block> order, Block block, boolean up) {
        List<Block> moved = new ArrayList<>(order);
        int from = moved.indexOf(block);
        int to = up ? from - 1 : from + 1;
        if (from >= 0 && to >= 0 && to < moved.size()) {
            Collections.swap(moved, from, to);
        }
        return moved;
    }

    /**
     * The parts of the page. The number and what needs the owner right behind it are one part. Small cards that follow each other share a grid, and the
     * budgets, the reservations and the savings goals share a cell of it when they are neighbours.
     *
     * @param always the blocks to show although the owner hid them (the accounts, while there is none: that card is where one is added)
     * @param empty the blocks that have nothing to show now
     */
    public static List<Part> parts(List<Item> items, Set<Block> always, Set<Block> empty) {
        List<Part> parts = new ArrayList<>();
        Block before = null;
        for (Item item : items) {
            Block block = item.block();
            if ((!item.shown() && !always.contains(block)) || empty.contains(block)) {
                continue;
            }
            List<List<String>> open = parts.isEmpty() ? List.of() : parts.getLast().cells();
            if (before == Block.NUMBER && block == Block.NEEDS || before != null && before.stacks() && block.stacks()) {
                open.getLast().add(block.code());
            } else if (block.card() && before != null && before.card()) {
                open.add(new ArrayList<>(List.of(block.code())));
            } else {
                parts.add(new Part(block.card() ? "grid" : block == Block.SPENT ? "spent" : "top", new ArrayList<>(List.of(new ArrayList<>(List.of(block.code()))))));
            }
            before = block;
        }
        return parts;
    }
}
