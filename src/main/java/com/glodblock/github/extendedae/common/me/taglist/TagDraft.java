package com.glodblock.github.extendedae.common.me.taglist;

import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Predicate;
import java.util.regex.Pattern;

public final class TagDraft {

    public enum Result {
        OK,
        INVALID,
        DUPLICATE,
        TOO_LONG,
        PENDING,
        CONFLICT,
        DENIED
    }

    public interface Host {

        String read(boolean white);

        void write(String white, String black);

        boolean editable();

        int limit();
    }

    public static final class Rule {

        private static final Pattern OR = Pattern.compile("\\|\\|?");
        private static final Pattern SINGLE = Pattern.compile("[a-zA-Z0-9_*:/.-]+");
        private String base;
        private String value;
        private String input = "";
        private List<String> rows;
        private boolean raw, parsed;
        private int error;
        private Predicate<Set<String>> predicate;

        private void reset(String text) {
            base = text;
            input = "";
            update(text);
            raw = !canList();
        }

        private void update(String text) {
            value = text;
            error = TagExpParser.errorPosition(text);
            predicate = null;
            rows = null;
            parsed = false;
        }

        private static List<String> split(String text) {
            if (text.isBlank()) return List.of();
            String[] fields = OR.split(text, 129);
            if (fields.length > 128) return null;
            var unique = new HashSet<String>(fields.length);
            for (int i = 0; i < fields.length; i++) {
                String name = fields[i].strip();
                if (!SINGLE.matcher(name).matches() || !unique.add(name)) return null;
                fields[i] = name;
            }
            return Arrays.asList(fields);
        }

        public boolean matches(Set<String> tags) {
            if (error != 0 || empty() || tags.isEmpty()) return false;
            if (predicate == null) predicate = TagExpParser.compile(value);
            return predicate.test(tags);
        }

        public boolean empty() {
            return value.isBlank();
        }

        public boolean changed() {
            return !value.equals(base);
        }

        public boolean pending() {
            return !input.isBlank();
        }

        public boolean raw() {
            return raw;
        }

        public boolean canList() {
            if (!parsed) {
                rows = error == 0 ? split(value) : null;
                parsed = true;
            }
            return rows != null;
        }

        public int error() {
            return error;
        }

        public String value() {
            return value;
        }

        public String field() {
            return raw ? value : input;
        }

        public List<String> rows() {
            return raw || !canList() ? List.of() : rows;
        }
    }

    private final Host host;
    public final Rule white = new Rule();
    public final Rule black = new Rule();
    private Rule active;
    private int revision;

    public TagDraft(Host host, boolean whitelist) {
        this.host = host;
        active = whitelist ? white : black;
        reset();
    }

    public void reset() {
        white.reset(host.read(true));
        black.reset(host.read(false));
        revision++;
    }

    public Rule active() {
        return active;
    }

    public int revision() {
        return revision;
    }

    public boolean changed() {
        return white.changed() || black.changed();
    }

    public boolean pending() {
        return white.pending() || black.pending();
    }

    public boolean empty() {
        return white.empty() && black.empty();
    }

    public boolean valid() {
        return white.error == 0 && black.error == 0;
    }

    public void select(boolean whitelist) {
        active = whitelist ? white : black;
        revision++;
    }

    public void toggle() {
        if (active.pending() || !active.canList()) return;
        active.raw = !active.raw;
        revision++;
    }

    public Result edit(String value) {
        if (value.length() > host.limit()) return Result.TOO_LONG;
        if (active.raw) active.update(value);
        else active.input = value;
        return Result.OK;
    }

    public Result add(String name) {
        if (active.error != 0 || !Rule.SINGLE.matcher(name).matches()) return Result.INVALID;
        if (active.pending() && !active.input.strip().equals(name)) return Result.PENDING;
        if (active.canList() && active.rows.contains(name)) {
            active.input = "";
            return Result.DUPLICATE;
        }
        String text = active.empty() ? name : active.value + " | " + name;
        if (text.length() > host.limit()) return Result.TOO_LONG;
        active.update(text);
        if (!active.canList()) active.raw = true;
        if (active.input.strip().equals(name)) active.input = "";
        revision++;
        return Result.OK;
    }

    public void remove(String name) {
        if (active.raw || !active.rows().contains(name)) return;
        var rows = new java.util.ArrayList<>(active.rows);
        rows.remove(name);
        active.update(String.join(" | ", rows));
        revision++;
    }

    public boolean conflict() {
        return !white.base.equals(host.read(true)) || !black.base.equals(host.read(false));
    }

    public Result apply() {
        if (!host.editable()) return Result.DENIED;
        if (conflict()) return Result.CONFLICT;
        if (!valid()) return Result.INVALID;
        if (pending()) return Result.PENDING;
        if (white.value.length() > host.limit() || black.value.length() > host.limit()) return Result.TOO_LONG;
        if (changed()) {
            host.write(white.value, black.value);
            white.base = white.value;
            black.base = black.value;
        }
        return Result.OK;
    }
}
