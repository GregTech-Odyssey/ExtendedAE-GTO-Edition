package com.glodblock.github.extendedae.common.me.taglist;

import com.glodblock.github.extendedae.ExtendedAE;
import com.glodblock.github.extendedae.config.EPPConfig;

import net.minecraft.core.Holder;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.tags.TagKey;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.Item;
import net.minecraft.world.level.material.Fluid;

import com.google.common.cache.CacheBuilder;
import com.google.common.cache.CacheLoader;
import com.google.common.cache.LoadingCache;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.LinkedList;
import java.util.List;
import java.util.Queue;
import java.util.Set;
import java.util.function.Predicate;
import java.util.stream.Collectors;
import java.util.stream.Stream;

public final class TagExpParser {

    // Cache compiled predicates for efficiency.
    private final static LoadingCache<String, Predicate<Set<String>>> COMPILED_EXPRESSION_CACHE = CacheBuilder.newBuilder()
            .maximumSize(512) // Sensible cache size limit
            .build(new CacheLoader<>() {

                @Override
                public @NotNull Predicate<Set<String>> load(@NotNull String key) {
                    return compileInternal(key);
                }
            });

    private static final String[] EMPTY_PARTS = new String[0];
    private static final TagExpr ALWAYS_FALSE = new TagExpr() {

        @Override
        public boolean test(Set<String> tags) {
            return false;
        }

        @Override
        public boolean testKey(@NotNull Holder<?> holder, @Nullable Holder<?> associateHolder, @Nullable ResourceLocation id) {
            return false;
        }
    };
    private static final TagExpr MATCH_ALL = new TagExpr() {

        @Override
        public boolean test(Set<String> tags) {
            return !tags.isEmpty();
        }

        @Override
        public boolean testKey(@NotNull Holder<?> holder, @Nullable Holder<?> associateHolder, @Nullable ResourceLocation id) {
            return id != null || holder.tags().findAny().isPresent() || (associateHolder != null && associateHolder.tags().findAny().isPresent());
        }
    };

    // --- Public API ---

    /**
     * Compiles a tag expression string into a reusable predicate.
     * The predicate accepts a set of tag strings (e.g., ["minecraft:logs", "forge:ores/coal"])
     * and returns true if the tags match the expression.
     * <p>
     * Compiled expressions are cached.
     *
     * @param expression The tag expression string (e.g., "tag1 & (tag2 | tag3)")
     * @return A predicate for evaluating the expression against tag sets. Returns a predicate
     *         that always evaluates to {@code false} if the expression is empty or whitespace.
     */
    public static Predicate<Set<String>> compile(String expression) {
        if (expression == null || expression.isBlank()) {
            return ALWAYS_FALSE;
        }
        return COMPILED_EXPRESSION_CACHE.getUnchecked(washExpression(expression));
    }

    private static String washExpression(String expression) {
        expression = expression.replace("&&", "&");
        expression = expression.replace("||", "|");
        return expression;
    }

    /**
     * Evaluates a pre-compiled expression predicate against the tags of a given Primary Key (Item or Fluid).
     *
     * @param predicate The compiled expression predicate obtained from {@link #compile(String)}.
     * @param key       The Primary Key representing the item or fluid.
     * @return True if the key's tags match the expression, false otherwise.
     */
    @SuppressWarnings("deprecation") // Holder::tags is deprecated but necessary here.
    public static boolean evaluate(Predicate<Set<String>> predicate, Object key) {
        if (!(predicate instanceof TagExpr expr)) {
            var names = namesOf(key);
            return !names.isEmpty() && predicate.test(names);
        }
        Holder<?> holder;
        Holder<?> associateHolder = null;
        if (key instanceof Item item) {
            holder = item.builtInRegistryHolder();
            if (item instanceof BlockItem block) {
                associateHolder = block.getBlock().builtInRegistryHolder();
            }
        } else if (key instanceof Fluid fluid) {
            holder = fluid.builtInRegistryHolder();
        } else {
            return false;
        }
        var optKey = holder.unwrapKey();
        var id = optKey.isPresent() ? optKey.get().location() : null;
        // 没有注册名也没有标签时，取反表达式同样不能命中。
        if (id == null && !MATCH_ALL.testKey(holder, associateHolder, null)) return false;
        return expr.testKey(holder, associateHolder, id);
    }

    @SuppressWarnings("deprecation")
    public static Set<String> namesOf(Object key) {
        Holder<?> holder = null;
        Holder<?> associateHolder = null;
        if (key instanceof Item item) {
            holder = item.builtInRegistryHolder();
            if (item instanceof BlockItem block) {
                associateHolder = block.getBlock().builtInRegistryHolder();
            }
        } else if (key instanceof Fluid fluid) {
            holder = fluid.builtInRegistryHolder();
        }

        if (holder != null) {
            // Convert TagKey objects to their string representation for matching.
            Set<String> tagStrings = Stream.concat(holder.tags(), associateHolder == null ? Stream.empty() : associateHolder.tags())
                    .map(tagKey -> tagKey.location().toString())
                    .collect(Collectors.toSet());
            holder.unwrapKey().ifPresent(resourceKey -> tagStrings.add(resourceKey.location().toString()));
            return tagStrings;
        }

        return Set.of();
    }

    public static int errorPosition(String text) {
        boolean operand = true;
        int depth = 0;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (Character.isWhitespace(c)) continue;
            if (operand) {
                if (c == '!') continue;
                if (c == '(') {
                    depth++;
                    continue;
                }
                if (!isName(c)) return i + 1;
                while (i + 1 < text.length() && isName(text.charAt(i + 1))) i++;
                operand = false;
            } else if (c == ')') {
                if (--depth < 0) return i + 1;
            } else if (c == '&' || c == '|' || c == '^') {
                if (c != '^' && i + 1 < text.length() && text.charAt(i + 1) == c) i++;
                operand = true;
            } else {
                return i + 1;
            }
        }
        return depth != 0 || operand && !text.isBlank() ? text.length() + 1 : 0;
    }

    private static boolean isName(char c) {
        return c == '*' || c == ':' || c == '/' || c == '.' || c == '_' || c == '-' ||
                c >= '0' && c <= '9' || c >= 'a' && c <= 'z' || c >= 'A' && c <= 'Z';
    }

    // --- Internal Implementation ---

    private static Predicate<Set<String>> compileInternal(String expression) {
        try {
            List<Token> tokens = tokenize(expression);
            Queue<Token> rpn = convertToRPN(tokens);
            return buildExpr(rpn);
        } catch (IllegalArgumentException e) {
            if (EPPConfig.debugMode) {
                ExtendedAE.LOGGER.error("Failed to parse tag expression: '{}' - {}", expression, e.getMessage());
            }
            return ALWAYS_FALSE;
        }
    }

    // --- Tokenizer ---

    private enum TokenType {
        TAG,
        OPERATOR,
        LPAREN,
        RPAREN
    }

    private record Token(TokenType type, String value, Operator op) {

        Token(TokenType type, String value) {
            this(type, value, null);
        } // For TAG, LPAREN, RPAREN

        Token(Operator op) {
            this(TokenType.OPERATOR, op.symbol, op);
        } // For OPERATOR
    }

    // Define operators with precedence and associativity.
    // Higher precedence value means it binds tighter.
    // NOT has highest, then AND, then XOR, then OR.
    private enum Operator {

        NOT("!", 3, true),   // Right associative (though usually unary)
        AND("&", 2, false),  // Left associative
        XOR("^", 1, false),  // Left associative
        OR("|", 0, false);   // Left associative

        final String symbol;
        final int precedence;
        final boolean rightAssociative;

        Operator(String symbol, int precedence, boolean rightAssociative) {
            this.symbol = symbol;
            this.precedence = precedence;
            this.rightAssociative = rightAssociative;
        }

        static Operator fromSymbol(char symbol) {
            for (Operator op : values()) {
                if (op.symbol.charAt(0) == symbol) {
                    return op;
                }
            }
            return null;
        }
    }

    /**
     * Converts an infix expression string into a list of tokens.
     * Handles tags (including wildcards), operators (&, |, !, ^), and parentheses.
     * Ignores whitespace.
     */
    private static List<Token> tokenize(String expression) {
        List<Token> tokens = new ArrayList<>();
        StringBuilder currentTag = new StringBuilder();
        boolean expectingOperand = true; // Start expects an operand (tag or '(' or '!')
        boolean lastIsTag = false; // Last processed is a tag.
        int lp = 0; // Amount of '('

        for (int i = 0; i < expression.length(); i++) {
            char c = expression.charAt(i);

            if (Character.isWhitespace(c)) {
                continue; // Skip whitespace
            }

            Operator op = Operator.fromSymbol(c);

            if (c == '(') {
                if (!expectingOperand) {
                    throw new IllegalArgumentException("Unexpected '(' at position " + i + ". Expected operator or ')'.");
                }
                flushTag(currentTag, tokens); // Previous tag finished
                tokens.add(new Token(TokenType.LPAREN, "("));
                expectingOperand = true; // After '(', expect an operand or '!'
                lp++;
                lastIsTag = false;
            } else if (c == ')') {
                if (expectingOperand && lp <= 0) {
                    // Check if the state allows ')' (must follow an operand and have '(')
                    throw new IllegalArgumentException("Unexpected ')' at position " + i + ". Expected operand or '('.");
                }
                flushTag(currentTag, tokens); // Finish any tag before ')'
                tokens.add(new Token(TokenType.RPAREN, ")"));
                expectingOperand = false; // After ')', expect an operator or end of expression
                lp--;
                lastIsTag = false;
            } else if (op != null) {
                // Handle unary NOT vs binary operators
                if (op == Operator.NOT && expectingOperand) {
                    // Unary NOT operator
                    flushTag(currentTag, tokens); // Ensure no tag is being built
                    tokens.add(new Token(op));
                    // Still expecting an operand after '!'
                    expectingOperand = true;
                } else if (op != Operator.NOT) {
                    // Last is a tag or ')'
                    if (lastIsTag || !expectingOperand) {
                        // Binary AND, OR, XOR operator
                        flushTag(currentTag, tokens); // Finish tag before operator
                        tokens.add(new Token(op));
                        expectingOperand = true; // Expect operand after binary operator
                    }
                } else {
                    // Operator in wrong place (e.g., "tag1 && tag2", "tag1 | | tag2", or starting with binary op)
                    throw new IllegalArgumentException("Unexpected operator '" + c + "' at position " + i + ".");
                }
                lastIsTag = false;
            } else {
                // Part of a tag name (including namespace, path, '*', ':')
                if (!expectingOperand) {
                    throw new IllegalArgumentException("Unexpected character '" + c + "' at position " + i + ". Expected operator or ')'.");
                }
                currentTag.append(c);
                lastIsTag = true;
            }
        }

        flushTag(currentTag, tokens); // Flush any remaining tag

        // Check if the expression is valid
        if (tokens.isEmpty()) {
            throw new IllegalArgumentException("Expression cannot be empty.");
        }

        if (lp > 0) {
            throw new IllegalArgumentException("Missing ')' at the end of the expression.");
        }

        // If the last token is a tag, we're good. If it's an operator (especially binary op), that's invalid.
        if (expectingOperand &&
                tokens.get(tokens.size() - 1).type != TokenType.TAG &&
                tokens.get(tokens.size() - 1).type != TokenType.RPAREN) {
            throw new IllegalArgumentException("Expression ended unexpectedly. Expected operand after last token.");
        }

        return tokens;
    }

    // Helper to add a tag token if buffer is not empty
    private static void flushTag(StringBuilder currentTag, List<Token> tokens) {
        if (!currentTag.isEmpty()) {
            tokens.add(new Token(TokenType.TAG, currentTag.toString()));
            currentTag.setLength(0); // Clear buffer
            // after a tag, we expect an operator or ')'
            // expectingOperand = false; // This state change is handled in the main loop logic now
        }
    }

    // --- Shunting-Yard Algorithm ---

    /**
     * Converts a list of infix tokens to a queue of postfix (RPN) tokens.
     * Uses the Shunting-Yard algorithm.
     * This algorithm processes tokens one by one. Operands (tags) are added directly
     * to the output queue. Operators are pushed onto a temporary stack, considering
     * precedence rules. Lower precedence operators on the stack are popped to the output
     * before pushing a higher precedence operator. Parentheses are used to manage scope,
     * ensuring operators within them are evaluated first by popping them off the stack
     * when a closing parenthesis is encountered.
     */
    private static Queue<Token> convertToRPN(List<Token> tokens) {
        Queue<Token> outputQueue = new LinkedList<>();
        Deque<Token> operatorStack = new ArrayDeque<>(); // Use Deque as stack

        for (Token token : tokens) {
            switch (token.type) {
                case TAG:
                    outputQueue.offer(token);
                    break;
                case OPERATOR:
                    // Handle operator precedence and associativity
                    while (!operatorStack.isEmpty() && operatorStack.peek().type == TokenType.OPERATOR) {
                        Token topOpToken = operatorStack.peek();
                        Operator currentOp = token.op;
                        Operator topOp = topOpToken.op;

                        // Check precedence and associativity
                        if ((!currentOp.rightAssociative && currentOp.precedence <= topOp.precedence) ||
                                (currentOp.rightAssociative && currentOp.precedence < topOp.precedence)) {
                            outputQueue.offer(operatorStack.pop());
                        } else {
                            break; // Stop popping
                        }
                    }
                    operatorStack.push(token);
                    break;
                case LPAREN:
                    operatorStack.push(token);
                    break;
                case RPAREN:
                    // Pop operators until matching LPAREN is found
                    boolean foundParen = false;
                    while (!operatorStack.isEmpty()) {
                        Token topToken = operatorStack.peek();
                        if (topToken.type == TokenType.LPAREN) {
                            operatorStack.pop(); // Discard LPAREN
                            foundParen = true;
                            break;
                        } else {
                            outputQueue.offer(operatorStack.pop());
                        }
                    }
                    if (!foundParen) {
                        throw new IllegalArgumentException("Mismatched parentheses: Closing parenthesis without matching opening parenthesis.");
                    }
                    break;
            }
        }

        // Pop any remaining operators from the stack to the output queue
        while (!operatorStack.isEmpty()) {
            Token topToken = operatorStack.peek();
            if (topToken.type == TokenType.LPAREN) {
                throw new IllegalArgumentException("Mismatched parentheses: Opening parenthesis without matching closing parenthesis.");
            }
            if (topToken.type == TokenType.OPERATOR) {
                outputQueue.offer(operatorStack.pop());
            } else {
                // Should not happen if tokenization and previous logic is correct
                throw new IllegalStateException("Unexpected token type on operator stack: " + topToken.type);
            }
        }

        return outputQueue;
    }

    // --- Compiled Expression Tree ---

    private interface TagExpr extends Predicate<Set<String>> {

        boolean testKey(@NotNull Holder<?> holder, @Nullable Holder<?> associateHolder, @Nullable ResourceLocation id);
    }

    private static TagExpr buildExpr(Queue<Token> rpnQueue) {
        if (rpnQueue.isEmpty()) {
            return ALWAYS_FALSE;
        }
        Deque<TagExpr> stack = new ArrayDeque<>();
        for (Token token : rpnQueue) {
            if (token.type == TokenType.TAG) {
                stack.push(compileTagExpr(token.value));
            } else if (token.type == TokenType.OPERATOR) {
                Operator op = token.op;
                if (op == Operator.NOT) {
                    if (stack.isEmpty()) {
                        throw new IllegalArgumentException("Invalid expression: NOT operator requires one operand.");
                    }
                    TagExpr operand = stack.pop();
                    stack.push(operand instanceof NotExpr not ? not.operand : new NotExpr(operand));
                } else {
                    if (stack.size() < 2) {
                        throw new IllegalArgumentException("Invalid expression: Binary operator '" + op.symbol + "' requires two operands.");
                    }
                    TagExpr right = stack.pop();
                    TagExpr left = stack.pop();
                    stack.push(switch (op) {
                        case AND -> new AndExpr(left, right);
                        case OR -> new OrExpr(left, right);
                        case XOR -> new XorExpr(left, right);
                        default -> throw new IllegalStateException("Unexpected binary operator: " + op);
                    });
                }
            } else {
                throw new IllegalStateException("Unexpected token type in RPN queue: " + token.type);
            }
        }
        if (stack.size() == 1) {
            return stack.pop();
        }
        throw new IllegalArgumentException("Invalid RPN expression: Evaluation finished with " + stack.size() + " values on the stack (expected 1).");
    }

    private static TagExpr compileTagExpr(@NotNull String pattern) {
        int firstStar = pattern.indexOf('*');
        if (firstStar < 0) {
            return ExactTagExpr.of(pattern);
        }
        if (firstStar == 0) {
            boolean allStars = true;
            for (int i = 1; i < pattern.length(); i++) {
                if (pattern.charAt(i) != '*') {
                    allStars = false;
                    break;
                }
            }
            if (allStars) {
                return MATCH_ALL;
            }
        }
        return WildcardTagExpr.of(pattern, firstStar);
    }

    private static final class NotExpr implements TagExpr {

        private final TagExpr operand;

        private NotExpr(TagExpr operand) {
            this.operand = operand;
        }

        @Override
        public boolean test(Set<String> tags) {
            return !operand.test(tags);
        }

        @Override
        public boolean testKey(@NotNull Holder<?> holder, @Nullable Holder<?> associateHolder, @Nullable ResourceLocation id) {
            return !operand.testKey(holder, associateHolder, id);
        }
    }

    private static final class AndExpr implements TagExpr {

        private final TagExpr left;
        private final TagExpr right;

        private AndExpr(TagExpr left, TagExpr right) {
            this.left = left;
            this.right = right;
        }

        @Override
        public boolean test(Set<String> tags) {
            return left.test(tags) && right.test(tags);
        }

        @Override
        public boolean testKey(@NotNull Holder<?> holder, @Nullable Holder<?> associateHolder, @Nullable ResourceLocation id) {
            return left.testKey(holder, associateHolder, id) && right.testKey(holder, associateHolder, id);
        }
    }

    private static final class OrExpr implements TagExpr {

        private final TagExpr left;
        private final TagExpr right;

        private OrExpr(TagExpr left, TagExpr right) {
            this.left = left;
            this.right = right;
        }

        @Override
        public boolean test(Set<String> tags) {
            return left.test(tags) || right.test(tags);
        }

        @Override
        public boolean testKey(@NotNull Holder<?> holder, @Nullable Holder<?> associateHolder, @Nullable ResourceLocation id) {
            return left.testKey(holder, associateHolder, id) || right.testKey(holder, associateHolder, id);
        }
    }

    private static final class XorExpr implements TagExpr {

        private final TagExpr left;
        private final TagExpr right;

        private XorExpr(TagExpr left, TagExpr right) {
            this.left = left;
            this.right = right;
        }

        @Override
        public boolean test(Set<String> tags) {
            return left.test(tags) ^ right.test(tags);
        }

        @Override
        public boolean testKey(@NotNull Holder<?> holder, @Nullable Holder<?> associateHolder, @Nullable ResourceLocation id) {
            return left.testKey(holder, associateHolder, id) ^ right.testKey(holder, associateHolder, id);
        }
    }

    private static final class ExactTagExpr implements TagExpr {

        private final String literal;
        @Nullable
        private final ResourceLocation id;

        private ExactTagExpr(String literal, @Nullable ResourceLocation id) {
            this.literal = literal;
            this.id = id;
        }

        static ExactTagExpr of(String literal) {
            ResourceLocation rl = literal.indexOf(':') > 0 ? ResourceLocation.tryParse(literal) : null;
            return new ExactTagExpr(literal, rl);
        }

        private boolean matchesTag(TagKey<?> tag) {
            return id.equals(tag.location());
        }

        @Override
        public boolean test(Set<String> tags) {
            return tags.contains(literal);
        }

        @Override
        public boolean testKey(@NotNull Holder<?> holder, @Nullable Holder<?> associateHolder, @Nullable ResourceLocation keyId) {
            if (id == null) {
                return false;
            }
            if (id.equals(keyId)) {
                return true;
            }
            if (holder.tags().anyMatch(this::matchesTag)) {
                return true;
            }
            return associateHolder != null && associateHolder.tags().anyMatch(this::matchesTag);
        }
    }

    private static final class WildcardTagExpr implements TagExpr {

        private final String prefix;
        private final String suffix;
        private final String[] middle;
        private final int minLength;

        private WildcardTagExpr(String prefix, String suffix, String[] middle, int minLength) {
            this.prefix = prefix;
            this.suffix = suffix;
            this.middle = middle;
            this.minLength = minLength;
        }

        static WildcardTagExpr of(String pattern, int firstStar) {
            int lastStar = pattern.lastIndexOf('*');
            String prefix = pattern.substring(0, firstStar);
            String suffix = pattern.substring(lastStar + 1);
            int minLength = prefix.length() + suffix.length();
            if (firstStar == lastStar) {
                return new WildcardTagExpr(prefix, suffix, EMPTY_PARTS, minLength);
            }
            List<String> parts = new ArrayList<>();
            int start = firstStar + 1;
            while (start < lastStar) {
                int nextStar = pattern.indexOf('*', start);
                if (nextStar < 0 || nextStar > lastStar) {
                    nextStar = lastStar;
                }
                if (nextStar > start) {
                    String part = pattern.substring(start, nextStar);
                    parts.add(part);
                    minLength += part.length();
                }
                start = nextStar + 1;
            }
            return new WildcardTagExpr(prefix, suffix, parts.isEmpty() ? EMPTY_PARTS : parts.toArray(EMPTY_PARTS), minLength);
        }

        private boolean matches(String text) {
            int len = text.length();
            if (len < minLength) {
                return false;
            }
            if (!prefix.isEmpty() && !text.startsWith(prefix)) {
                return false;
            }
            if (!suffix.isEmpty() && !text.endsWith(suffix)) {
                return false;
            }
            if (middle.length == 0) {
                return true;
            }
            int pos = prefix.length();
            int limit = len - suffix.length();
            for (String part : middle) {
                int idx = text.indexOf(part, pos);
                if (idx < 0 || idx + part.length() > limit) {
                    return false;
                }
                pos = idx + part.length();
            }
            return true;
        }

        // 按 namespace:path 的逻辑位置匹配，避免为每个候选标签拼接字符串。
        private static boolean matchesAt(String namespace, String path, int offset, String part) {
            int split = namespace.length() - offset;
            if (split < 0) return path.startsWith(part, -split - 1);
            if (part.length() <= split) return namespace.startsWith(part, offset);
            return part.charAt(split) == ':' && namespace.regionMatches(offset, part, 0, split) &&
                    path.regionMatches(0, part, split + 1, part.length() - split - 1);
        }

        private boolean matches(ResourceLocation id) {
            String namespace = id.getNamespace();
            String path = id.getPath();
            int len = namespace.length() + 1 + path.length();
            int limit = len - suffix.length();
            if (len < minLength || !matchesAt(namespace, path, 0, prefix) || !matchesAt(namespace, path, limit, suffix)) {
                return false;
            }
            int pos = prefix.length();
            for (String part : middle) {
                int last = limit - part.length();
                while (pos <= last && !matchesAt(namespace, path, pos, part)) pos++;
                if (pos > last) return false;
                pos += part.length();
            }
            return true;
        }

        private boolean matchesTag(TagKey<?> tag) {
            return matches(tag.location());
        }

        @Override
        public boolean test(Set<String> tags) {
            for (String tag : tags) {
                if (matches(tag)) {
                    return true;
                }
            }
            return false;
        }

        @Override
        public boolean testKey(@NotNull Holder<?> holder, @Nullable Holder<?> associateHolder, @Nullable ResourceLocation id) {
            if (id != null && matches(id)) {
                return true;
            }
            if (holder.tags().anyMatch(this::matchesTag)) {
                return true;
            }
            return associateHolder != null && associateHolder.tags().anyMatch(this::matchesTag);
        }
    }
}
