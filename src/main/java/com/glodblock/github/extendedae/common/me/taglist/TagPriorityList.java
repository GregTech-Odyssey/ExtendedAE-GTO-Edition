package com.glodblock.github.extendedae.common.me.taglist;

import appeng.api.stacks.AEKey;
import appeng.util.prioritylist.IPartitionList;

import com.gto.fastcollection.cache.WeakValueHashCache;

import it.unimi.dsi.fastutil.ints.Int2BooleanFunction;
import it.unimi.dsi.fastutil.ints.Int2BooleanOpenHashMap;
import org.jetbrains.annotations.NotNull;

import java.util.Collections;
import java.util.Set;
import java.util.function.Function;
import java.util.function.Predicate;

public class TagPriorityList implements IPartitionList, Int2BooleanFunction {

    private static volatile int tagVersion;
    private static final TagPriorityList EMPTY = new TagPriorityList("", "");
    private static final WeakValueHashCache<Expressions, TagPriorityList> CACHE = new WeakValueHashCache<>();
    private static final Function<Expressions, TagPriorityList> FACTORY = expressions -> new TagPriorityList(expressions.whiteList(), expressions.blackList());
    private final String rawWhiteListExpression;
    private final String rawBlackListExpression;

    // Compiled predicates for efficient evaluation.
    private final Predicate<Set<String>> whiteListPredicate;
    private final Predicate<Set<String>> blackListPredicate;

    private final boolean isWhitelistActive;
    private final boolean isBlacklistActive;

    private final boolean empty;
    private final Int2BooleanOpenHashMap matchingIds = new Int2BooleanOpenHashMap();
    private int matchingVersion = tagVersion;
    private AEKey input;

    /**
     * Creates a tag-based partition list using complex filter expressions.
     *
     * @param whiteListExpression The expression for the whitelist (e.g., "forge:ingots & !forge:ingots/iron").
     *                            If empty or null, the whitelist is inactive.
     * @param blackListExpression The expression for the blacklist (e.g., "minecraft:logs | minecraft:planks").
     */
    public TagPriorityList(String whiteListExpression, String blackListExpression) {
        this.rawWhiteListExpression = this.removeBlank(whiteListExpression != null ? whiteListExpression : "");
        this.rawBlackListExpression = this.removeBlank(blackListExpression != null ? blackListExpression : "");

        // Compile the expressions using the new parser.
        this.whiteListPredicate = TagExpParser.compile(this.rawWhiteListExpression);
        this.blackListPredicate = TagExpParser.compile(this.rawBlackListExpression);

        // Determine if the whitelist/blacklist should be actively checked.
        // An empty/whitespace-only expression means the filter side doesn't restrict anything.
        this.isWhitelistActive = !this.rawWhiteListExpression.isBlank();
        this.isBlacklistActive = !this.rawBlackListExpression.isBlank();

        this.empty = !this.isWhitelistActive && !this.isBlacklistActive;
    }

    private String removeBlank(String raw) {
        for (int i = 0; i < raw.length(); i++) {
            if (Character.isWhitespace(raw.charAt(i))) {
                var sb = new StringBuilder(raw.length());
                sb.append(raw, 0, i);
                for (int j = i + 1; j < raw.length(); j++) {
                    char c = raw.charAt(j);
                    if (!Character.isWhitespace(c)) {
                        sb.append(c);
                    }
                }
                return sb.toString();
            }
        }
        return raw;
    }

    public static TagPriorityList getCached(String whiteList, String blackList) {
        if (whiteList.isBlank() && blackList.isBlank()) return EMPTY;
        return CACHE.getCache(new Expressions(whiteList, blackList), FACTORY);
    }

    public boolean isReady() {
        return this.empty;
    }

    @Override
    public boolean get(int key) {
        return eval(input.getPrimaryKey());
    }

    private record Expressions(String whiteList, String blackList) {}

    /** Invalidate cached matches on live buses after tag bindings change. */
    public static void invalidateTags() {
        tagVersion++;
    }

    @Override
    public boolean isListed(AEKey input) {
        if (this.empty) return true;
        int version = tagVersion;
        if (matchingVersion != version) {
            matchingIds.clear();
            matchingVersion = version;
        }
        this.input = input;
        var r = matchingIds.computeIfAbsent(input.getUid(), this);
        this.input = null;
        return r;
    }

    @Override
    public boolean isEmpty() {
        // The filter is considered empty if neither a whitelist nor a blacklist expression is provided.
        return this.empty;
    }

    @Override
    public Iterable<AEKey> getItems() {
        // This partition list dynamically evaluates tags, it doesn't hold a predefined list of items.
        return Collections.emptyList();
    }

    @Override
    public int size() {
        return 0;
    }

    /**
     * Evaluates if the given Primary Key matches the filter rules (whitelist/blacklist).
     * Used once while building the shared item and fluid index.
     *
     * @param input The Primary Key (Item or Fluid key) to evaluate.
     * @return True if the key passes the filter rules, false otherwise.
     */
    private boolean eval(@NotNull Object input) {
        // Apply standard filter logic with short-circuiting:
        // - If whitelist is active, must match whitelist AND NOT match blacklist.
        // - If whitelist is inactive, must NOT match blacklist.
        if (this.isWhitelistActive && !TagExpParser.evaluate(this.whiteListPredicate, input)) {
            return false;
        }
        return !this.isBlacklistActive || !TagExpParser.evaluate(this.blackListPredicate, input);
    }
}
