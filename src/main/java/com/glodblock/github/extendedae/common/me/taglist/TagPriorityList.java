package com.glodblock.github.extendedae.common.me.taglist;

import appeng.api.stacks.AEFluidKey;
import appeng.api.stacks.AEItemKey;
import appeng.api.stacks.AEKey;
import appeng.util.prioritylist.IPartitionList;

import com.gto.fastcollection.cache.WeakValueHashCache;

import it.unimi.dsi.fastutil.ints.Int2BooleanFunction;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.util.Collections;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Function;
import java.util.function.Predicate;

public class TagPriorityList implements IPartitionList, Int2BooleanFunction {

    private static final AtomicLong TAG_VERSION = new AtomicLong();
    private static final int MAX_ENTRIES = 8192;
    private static final VarHandle SLOT = MethodHandles.arrayElementVarHandle(int[].class);
    private static final TagPriorityList EMPTY = new TagPriorityList("", "");
    private static final WeakValueHashCache<Expressions, TagPriorityList> CACHE = new WeakValueHashCache<>();
    private static final Function<Expressions, TagPriorityList> FACTORY = expressions -> new TagPriorityList(expressions.whiteList(), expressions.blackList());
    @Nullable
    private final Predicate<Set<String>> whiteListPredicate;
    @Nullable
    private final Predicate<Set<String>> blackListPredicate;
    private final boolean empty;
    // 旧版用 get(int) 作缓存未命中的回调。只有外部子类可能覆写它，普通规则不需要线程上下文。
    @Nullable
    private final ThreadLocal<AEKey> callbackInput = getClass() == TagPriorityList.class ? null : new ThreadLocal<>();
    private volatile Matches matches = new Matches(TAG_VERSION.get(), new int[32]);

    // 同一槽位原子存储完整 UID 与结果，正为命中，负为未中，0 为空。冲突只会淘汰缓存。
    private record Matches(long version, int[] entries) {

        int get(int uid) {
            return (int) SLOT.getAcquire(entries, uid & (entries.length - 1));
        }

        void put(int value) {
            SLOT.setRelease(entries, Math.abs(value) & (entries.length - 1), value);
        }
    }

    /**
     * Creates a tag-based partition list using complex filter expressions.
     *
     * @param whiteListExpression The expression for the whitelist (e.g., "forge:ingots & !forge:ingots/iron").
     *                            If empty or null, the whitelist is inactive.
     * @param blackListExpression The expression for the blacklist (e.g., "minecraft:logs | minecraft:planks").
     */
    public TagPriorityList(String whiteListExpression, String blackListExpression) {
        this.whiteListPredicate = compileFilter(whiteListExpression);
        this.blackListPredicate = compileFilter(blackListExpression);
        this.empty = whiteListPredicate == null && blackListPredicate == null;
    }

    @Nullable
    private static Predicate<Set<String>> compileFilter(String raw) {
        if (raw == null || raw.isBlank()) return null;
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
                return TagExpParser.compile(sb.toString());
            }
        }
        return TagExpParser.compile(raw);
    }

    public static TagPriorityList getCached(String whiteList, String blackList) {
        if (whiteList.isBlank() && blackList.isBlank()) return EMPTY;
        return CACHE.getCache(new Expressions(whiteList, blackList), FACTORY);
    }

    public boolean isReady() {
        return this.empty;
    }

    private record Expressions(String whiteList, String blackList) {}

    /** Invalidate cached matches on live buses after tag bindings change. */
    public static void invalidateTags() {
        TAG_VERSION.incrementAndGet();
    }

    private Matches matches() {
        var current = matches;
        return current.version == TAG_VERSION.get() ? current : refresh();
    }

    private synchronized Matches refresh() {
        var current = matches;
        long version = TAG_VERSION.get();
        if (current.version == version) return current;
        return matches = new Matches(version, new int[current.entries.length]);
    }

    private synchronized Matches grow(Matches current) {
        if (matches != current) return current;
        var larger = new Matches(current.version, new int[current.entries.length * 2]);
        for (int i = 0; i < current.entries.length; i++) {
            int value = (int) SLOT.getAcquire(current.entries, i);
            if (value != 0) larger.put(value);
        }
        return matches = larger;
    }

    /** Evaluate the current subclass callback, or read a positive cached UID outside a callback. */
    @Override
    public boolean get(int key) {
        if (callbackInput != null) {
            var input = callbackInput.get();
            if (input != null) return eval(input.getPrimaryKey());
            callbackInput.remove();
        }
        var current = matches;
        return key > 0 && current.version == TAG_VERSION.get() && current.get(key) == key;
    }

    @Override
    public boolean isListed(AEKey input) {
        if (this.empty) return true;
        int uid = input.getUid();
        // 仅原生物品和流体键共用 IUnique 的编号。扩展键即使返回正数，也可能与它们重号。
        if (uid <= 0 || !(input instanceof AEItemKey || input instanceof AEFluidKey)) return evaluateInput(input, uid);
        var current = matches();
        int cached = current.get(uid);
        if (Math.abs(cached) == uid) return cached > 0;
        int size = current.entries.length;
        // 只有翻倍后能分开冲突的两个键才扩容。重入或重载时，旧计算仅写回它读到的表。
        if (cached != 0 && size < MAX_ENTRIES && ((Math.abs(cached) ^ uid) & size) != 0) {
            current = grow(current);
        }
        boolean result = evaluateInput(input, uid);
        current.put(result ? uid : -uid);
        return result;
    }

    private boolean evaluateInput(AEKey input, int uid) {
        if (callbackInput == null) return eval(input.getPrimaryKey());
        var previous = callbackInput.get();
        callbackInput.set(input);
        try {
            return get(uid);
        } finally {
            // 重入时恢复外层键，最外层退出（包括异常）不得让工作线程继续持有键。
            if (previous == null) callbackInput.remove();
            else callbackInput.set(previous);
        }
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

    private boolean eval(@NotNull Object input) {
        return (whiteListPredicate == null || TagExpParser.evaluate(whiteListPredicate, input)) &&
                (blackListPredicate == null || !TagExpParser.evaluate(blackListPredicate, input));
    }
}
