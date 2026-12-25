package com.glodblock.github.extendedae.xmod.gregtech;

import com.glodblock.github.extendedae.common.me.taglist.TagDraft;
import com.glodblock.github.extendedae.common.me.taglist.TagExpParser;

import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;
import net.minecraft.util.Unit;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Items;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.api.distmarker.OnlyIn;

import appeng.api.stacks.AEKey;

import com.gregtechceu.gtceu.api.gui.fancy.FancyMachineUIWidget;
import com.gregtechceu.gtceu.api.gui.fancy.IFancyUIProvider;
import com.gregtechceu.gtceu.uipro.Horizontal;
import com.gregtechceu.gtceu.uipro.LayoutStyle;
import com.gregtechceu.gtceu.uipro.Level;
import com.gregtechceu.gtceu.uipro.UIElement;
import com.gregtechceu.gtceu.uipro.data.SyncValue;
import com.gregtechceu.gtceu.uipro.data.UICodecs;
import com.gregtechceu.gtceu.uipro.elements.Button;
import com.gregtechceu.gtceu.uipro.elements.ConfirmButton;
import com.gregtechceu.gtceu.uipro.elements.InfoIcon;
import com.gregtechceu.gtceu.uipro.elements.Label;
import com.gregtechceu.gtceu.uipro.elements.RichText;
import com.gregtechceu.gtceu.uipro.elements.ScrollerView;
import com.gregtechceu.gtceu.uipro.elements.ServerList;
import com.gregtechceu.gtceu.uipro.elements.StatusPanel;
import com.gregtechceu.gtceu.uipro.elements.TextField;
import com.gregtechceu.gtceu.uipro.elements.TextLine;
import com.gregtechceu.gtceu.uipro.elements.TextPane;
import com.gregtechceu.gtceu.uipro.styletemplate.UISizes;
import com.gregtechceu.gtceu.uipro.styletemplate.UITheme;
import com.gregtechceu.gtceu.uipro.window.MachineWindow;
import com.gregtechceu.gtceu.uipro.window.WindowAnchor;
import com.gregtechceu.gtceu.uiwidgets.filter.TagLookupView;
import com.lowdragmc.lowdraglib.gui.modular.IUIHolder;
import com.lowdragmc.lowdraglib.gui.modular.ModularUI;
import com.lowdragmc.lowdraglib.gui.texture.IGuiTexture;
import com.lowdragmc.lowdraglib.gui.texture.ItemStackTexture;
import com.lowdragmc.lowdraglib.gui.widget.Widget;

import java.util.List;
import java.util.Set;

public final class TagEditor implements IFancyUIProvider {

    public enum Mode {
        INPUT,
        STOCK,
        VOID,
        BUS
    }

    public interface Target extends TagDraft.Host {

        Mode mode();

        boolean accepts(AEKey key);

        void back();

        default boolean pulling() {
            return true;
        }
    }

    private static final int TRAY_HEIGHT = 4 * UISizes.SLOT_SIZE + 3 * UISizes.GAP + 2 * UISizes.SECTION_GAP;
    private static final Component ALLOW = Component.translatable("gui.expatternprovider.tag_editor.white");
    private static final Component DENY = Component.translatable("gui.expatternprovider.tag_editor.black");
    private final Target target;
    private final TagDraft draft;
    private final Player player;
    private AEKey sample;
    private Set<String> candidates = Set.of();
    private List<String> names = List.of();
    private ConfirmButton confirm;
    private Component preview, feedback, summary, expression;
    private Level severity, feedbackLevel;
    private Component sampleName, candidateCount;
    private long leaveUntil;
    private boolean stale, pulling;

    public static ModularUI create(Target target, boolean whitelist, IUIHolder holder, Player player) {
        var editor = new TagEditor(target, whitelist, player);
        return MachineWindow.createUI(editor, holder, player, editor.createRules());
    }

    private TagEditor(Target target, boolean whitelist, Player player) {
        this.target = target;
        this.player = player;
        draft = new TagDraft(target, whitelist);
        update(null);
    }

    @Override
    public Component getTitle() {
        return Component.translatable("gui.expatternprovider.tag_editor.title");
    }

    @Override
    public IGuiTexture getTabIcon() {
        return new ItemStackTexture(Items.NAME_TAG.getDefaultInstance());
    }

    @Override
    public WindowAnchor windowAnchor() {
        return WindowAnchor.CENTER;
    }

    @Override
    public boolean showsWindowLogo() {
        return false;
    }

    @Override
    public Widget createMainPage(FancyMachineUIWidget widget) {
        if (widget instanceof MachineWindow window) {
            window.addTitleTool(() -> InfoIcon.info(Component.translatable("gui.expatternprovider.tag_editor.sample"),
                    Component.translatable("gui.expatternprovider.tag_editor.tip"), Component.translatable("gui.expatternprovider.tag_editor.logic"),
                    Component.translatable("gui.expatternprovider.tag_editor.ops")));
        }
        var name = TextLine.of(0, () -> sampleName);
        name.layout(l -> l.flex(1));
        var count = TextLine.of(UISizes.BUTTON_WIDTH, () -> candidateCount).setTextAlign(Horizontal.RIGHT).bindClientColor(UITheme::textSecondary);
        var caption = row().layout(l -> l.flex(1)).addChildren(name, count);
        var lookup = TagLookupView.keys("tag.editor.query", tag -> changed(draft.add(tag)), () -> sample, this::sample, target::accepts,
                () -> names, () -> draft.active().rows(), caption, Component.translatable("gui.expatternprovider.tag_editor.instruction"),
                Component.translatable("gui.expatternprovider.tag_editor.sample"), Component.translatable("gui.expatternprovider.tag_editor.tip"));
        return ScrollerView.page("tag.editor.page", UISizes.CONTENT_WIDTH).addScrollViewChild(lookup);
    }

    private UIElement createRules() {
        var root = new EditorRoot();
        var white = root.addSyncValue(SyncValue.ofBool(() -> draft.active() == draft.white));
        var raw = root.addSyncValue(SyncValue.ofBool(() -> draft.active().raw()));
        var tabs = row().addChildren(
                Button.text(0, ALLOW).layout(l -> l.flex(1)).setSelected(white::getValue).setOnServerClick(() -> select(true)),
                Button.text(0, DENY).layout(l -> l.flex(1)).setSelected(() -> !white.getValue()).setOnServerClick(() -> select(false)));
        var mode = Button.text(UISizes.BUTTON_WIDTH, RAW).setVariant(UITheme.ButtonVariant.SUBTLE)
                .bindClientText(() -> (raw.getValue() ? LIST : RAW).getString())
                .disabled(() -> !draft.active().canList(), Component.translatable("gui.expatternprovider.tag_editor.lock"))
                .setOnServerClick(this::toggle);
        var rule = new UIElement().layout(l -> l.flex(1).height(UISizes.STATUS_LINE_HEIGHT));
        rule.setBackground(UITheme.ETCH);
        var heading = row().layout(l -> l.gapAll(UISizes.SECTION_GAP)).addChildren(Label.of(UISizes.CONTENT_WIDTH, () -> expression), rule, mode);
        var entries = ServerList.of(UICodecs.utf(Short.MAX_VALUE), () -> draft.active().rows(), this::entry)
                .version(draft::revision).emptyText(Component.translatable("gui.expatternprovider.tag_editor.empty"));
        var tray = new ScrollerView("tag.editor.rows", UISizes.CONTENT_WIDTH, TRAY_HEIGHT)
                .setResizable(false).setBackground(UITheme.TRAY).setViewportInset(UISizes.SECTION_GAP).addScrollViewChild(entries);
        var list = UIElement.column(LayoutStyle.AUTO).addChild(tray);
        var text = new RichText();
        text.textSupplier(out -> { if (!text.isRemote()) out.add(rawText); });
        var panel = UIElement.column(LayoutStyle.AUTO).addChild(TextPane.panel("tag.editor.raw", UISizes.CONTENT_WIDTH,
                TRAY_HEIGHT, text).setResizable(false)).setDisplay(false);
        var field = TextField.of(0, () -> draft.active().field(), value -> changed(draft.edit(value)))
                .submitText(target.limit(), this::insert).bindClientPlaceholder(() -> raw.getValue() ? RAW : ENTRY);
        field.layout(l -> l.flex(1));
        var plus = UIElement.row(Button.HEIGHT).addChild(Button.text(UISizes.STEP_BUTTON_WIDTH, Component.translatable("gui.expatternprovider.tag_editor.add"))
                .setOnServerClick(this::insert));
        var input = row().addChildren(field, plus);
        raw.onChanged(v -> {
            plus.setDisplay(!v);
            list.setDisplay(!v);
            panel.setDisplay(v);
        });
        var status = new StatusPanel();
        status.addLine(Component.translatable("gui.expatternprovider.tag_editor.preview"), () -> preview).bindLevel(() -> severity).bindDetail(() -> summary);
        status.addLine(Component.translatable("gui.expatternprovider.tag_editor.state"), () -> feedback).bindLevel(() -> feedbackLevel);
        return root.addChildren(tabs, heading, list, panel, input, status, actions(root));
    }

    private void toggle() {
        if (draft.active().pending()) changed(TagDraft.Result.PENDING);
        else {
            draft.toggle();
            changed(TagDraft.Result.OK);
        }
    }

    private UIElement actions(EditorRoot root) {
        var dirty = root.addSyncValue(SyncValue.ofBool(draft::changed));
        var normal = UIElement.row(Button.HEIGHT).layout(l -> l.flex(1)).addChild(Button.text(0, Component.translatable("gui.expatternprovider.tag_editor.apply"))
                .layout(l -> l.flex(1)).bindClientVariant(() -> dirty.getValue() ? UITheme.ButtonVariant.CONFIRM : UITheme.ButtonVariant.DEFAULT)
                .tooltips(Component.translatable("gui.expatternprovider.tag_editor.applyHint"))
                .disabled(() -> !draft.valid() || stale, Component.translatable("gui.expatternprovider.tag_editor.check")).setOnServerClick(() -> apply(false)));
        confirm = ConfirmButton.of(0, Component.translatable("gui.expatternprovider.tag_editor.danger"), Component.translatable("gui.expatternprovider.tag_editor.confirm")).setOnServerConfirm(() -> apply(true));
        confirm.layout(l -> l.flex(1));
        var danger = UIElement.row(Button.HEIGHT).layout(l -> l.flex(1)).addChild(confirm).setDisplay(false);
        root.addSyncValue(SyncValue.ofBool(this::dangerous).onChanged(v -> {
            normal.setDisplay(!v);
            danger.setDisplay(v);
        }));
        return row().layout(l -> l.gapAll(UISizes.SECTION_GAP)).addChildren(
                Button.text(0, Component.translatable("gui.expatternprovider.tag_editor.back")).layout(l -> l.flex(0.5f)).setOnServerClick(this::leave),
                Button.text(0, Component.translatable("gui.expatternprovider.tag_editor.undo")).layout(l -> l.flex(0.5f)).setOnServerClick(() -> {
                    draft.reset();
                    changed(TagDraft.Result.OK);
                }), normal, danger);
    }

    private static final Component ENTRY = Component.translatable("gui.expatternprovider.tag_editor.entry");
    private static final Component LIST = Component.translatable("gui.expatternprovider.tag_editor.list");
    private static final Component RAW = Component.translatable("gui.expatternprovider.tag_editor.raw");
    private Component rawText;

    private static UIElement row() {
        return UIElement.centeredRow(Button.HEIGHT).layout(l -> l.gapAll(UISizes.GAP));
    }

    private Widget entry(String name) {
        var label = Component.literal(name);
        var card = UIElement.centeredRow(UISizes.SLOT_SIZE).layout(l -> l.paddingLeft(UISizes.SECTION_GAP).paddingRight(UISizes.GAP).gapAll(UISizes.GAP));
        card.setBackground(UITheme.CARD_STATIC);
        return card.addChildren(
                TextLine.constant(0, label).layout(l -> l.flex(1)),
                Button.glyph("×").setVariant(UITheme.ButtonVariant.SUBTLE).tooltips(Component.translatable("gui.expatternprovider.tag_editor.remove"), label).setOnServerClick(() -> {
                    draft.remove(name);
                    changed(TagDraft.Result.OK);
                }));
    }

    private void select(boolean white) {
        draft.select(white);
        changed(TagDraft.Result.OK);
    }

    private void insert() {
        if (!draft.active().raw()) changed(draft.add(draft.active().field().strip()));
    }

    private void sample(AEKey key) {
        if (key == sample || key != null && !target.accepts(key)) return;
        sample = key;
        candidates = key == null ? Set.of() : TagExpParser.namesOf(key.getPrimaryKey());
        names = candidates.stream().sorted().toList();
        update(null);
    }

    private void leave() {
        if (!target.editable()) return;
        long now = player.level().getGameTime();
        if ((draft.changed() || draft.pending()) && now >= leaveUntil) {
            leaveUntil = now + 60;
            feedbackLevel = Level.WARNING;
            feedback = Component.translatable("gui.expatternprovider.tag_editor.ask");
            return;
        }
        target.back();
    }

    private boolean dangerous() {
        return target.mode() == Mode.VOID && draft.empty() && draft.changed();
    }

    private void apply(boolean confirmed) {
        if (dangerous() && !confirmed) {
            update(Component.translatable("gui.expatternprovider.tag_editor.voidAll"));
            return;
        }
        var result = draft.apply();
        changed(result);
        if (result == TagDraft.Result.OK) {
            feedback = Component.translatable("gui.expatternprovider.tag_editor.saved");
            feedbackLevel = Level.GOOD;
        }
    }

    private void changed(TagDraft.Result result) {
        if (confirm != null) confirm.disarm();
        leaveUntil = 0;
        update(switch (result) {
            case DUPLICATE -> Component.translatable("gui.expatternprovider.tag_editor.duplicate");
            case INVALID -> Component.translatable("gui.expatternprovider.tag_editor.invalid");
            case TOO_LONG -> Component.translatable("gui.expatternprovider.tag_editor.tooLong");
            case PENDING -> Component.translatable("gui.expatternprovider.tag_editor.pending");
            case DENIED -> Component.translatable("gui.expatternprovider.tag_editor.denied");
            case CONFLICT -> Component.translatable("gui.expatternprovider.tag_editor.conflict");
            case OK -> null;
        });
    }

    private void update(Component note) {
        stale = draft.conflict();
        pulling = target.pulling();
        sampleName = sample == null ? Component.translatable("gui.expatternprovider.tag_editor.drop") : sample.getDisplayName();
        candidateCount = sample == null ? Component.empty() : Component.translatable("gui.expatternprovider.tag_editor.candidates", names.size());
        var current = draft.active();
        expression = current.raw() ? Component.translatable("gui.expatternprovider.tag_editor.pre") : current.empty() ? Component.translatable("gui.expatternprovider.tag_editor.unset") : Component.translatable("gui.expatternprovider.tag_editor.count", current.rows().size());
        rawText = current.empty() ? Component.translatable("gui.expatternprovider.tag_editor.unset") : Component.literal(current.value());
        boolean w = sample != null && draft.white.matches(candidates);
        boolean b = sample != null && draft.black.matches(candidates);
        boolean accepted = !b && (draft.white.empty() || w);
        severity = Level.NORMAL;
        if (!draft.valid()) {
            boolean first = draft.white.error() != 0;
            preview = Component.translatable("gui.expatternprovider.tag_editor.syntax", first ? ALLOW : DENY, first ? draft.white.error() : draft.black.error());
            severity = Level.ERROR;
        } else if (target.mode() == Mode.VOID && draft.empty()) {
            preview = Component.translatable("gui.expatternprovider.tag_editor.voidAll");
            severity = Level.WARNING;
        } else if (target.mode() == Mode.INPUT && draft.empty()) preview = Component.translatable("gui.expatternprovider.tag_editor.stopped");
        else if (target.mode() == Mode.STOCK && !pulling) preview = Component.translatable("gui.expatternprovider.tag_editor.stock");
        else if (draft.empty()) preview = Component.translatable("gui.expatternprovider.tag_editor.unrestricted");
        else if (sample == null) preview = Component.translatable("gui.expatternprovider.tag_editor.pick");
        else {
            if (target.mode() == Mode.VOID) preview = accepted ? Component.translatable("gui.expatternprovider.tag_editor.voidHit") : Component.translatable("gui.expatternprovider.tag_editor.voidMiss");
            else preview = accepted ? Component.translatable("gui.expatternprovider.tag_editor.allowed") : b ? w ? Component.translatable("gui.expatternprovider.tag_editor.both") : Component.translatable("gui.expatternprovider.tag_editor.blocked") : Component.translatable("gui.expatternprovider.tag_editor.miss");
            severity = accepted ? Level.GOOD : Level.WARNING;
        }
        summary = sample == null || !draft.valid() ? Component.translatable("gui.expatternprovider.tag_editor.tip") : Component.translatable("gui.expatternprovider.tag_editor.summary",
                ALLOW.copy().append(" ").append(draft.white.empty() ? Component.translatable("gui.expatternprovider.tag_editor.noLimit") : w ? Component.translatable("gui.expatternprovider.tag_editor.hit") : Component.translatable("gui.expatternprovider.tag_editor.notHit")),
                DENY.copy().append(" ").append(draft.black.empty() ? Component.translatable("gui.expatternprovider.tag_editor.none") : b ? Component.translatable("gui.expatternprovider.tag_editor.hit") : Component.translatable("gui.expatternprovider.tag_editor.notHit")));
        feedbackLevel = stale || note != null || draft.pending() || dangerous() ? Level.WARNING : Level.NORMAL;
        if (stale) feedback = Component.translatable("gui.expatternprovider.tag_editor.conflict");
        else if (note != null) feedback = note;
        else if (draft.pending()) feedback = Component.translatable("gui.expatternprovider.tag_editor.pending");
        else if (dangerous()) feedback = Component.translatable("gui.expatternprovider.tag_editor.warning");
        else feedback = draft.changed() ? Component.translatable("gui.expatternprovider.tag_editor.dirty") : Component.translatable("gui.expatternprovider.tag_editor.unchanged");
    }

    private final class EditorRoot extends UIElement {

        private final com.gregtechceu.gtceu.uipro.data.RPC<Unit> back = addRPC(UICodecs.UNIT, (p, u) -> leave());

        EditorRoot() {
            layout(l -> l.column().width(UISizes.CONTENT_WIDTH).gapAll(UISizes.SECTION_GAP));
            if (isRemote()) fitWidth();
        }

        @OnlyIn(Dist.CLIENT)
        private void fitWidth() {
            int free = Minecraft.getInstance().getWindow().getGuiScaledWidth() - UISizes.WINDOW_WIDTH - UISizes.SECTION_GAP - 2 * (UISizes.WINDOW_PADDING_X + UISizes.SCREEN_MARGIN);
            layout(l -> l.width(Math.clamp(free, UISizes.INLINE_ADJUSTER_WIDTH, UISizes.CONTENT_WIDTH)));
        }

        @OnlyIn(Dist.CLIENT)
        @Override
        public void onScreenSizeUpdate(int width, int height) {
            super.onScreenSizeUpdate(width, height);
            fitWidth();
        }

        @Override
        public void detectAndSendChanges() {
            if (!isRemote() && (stale != draft.conflict() || pulling != target.pulling() ||
                    leaveUntil > 0 && player.level().getGameTime() >= leaveUntil)) {
                leaveUntil = 0;
                update(null);
            }
            super.detectAndSendChanges();
        }

        @OnlyIn(Dist.CLIENT)
        @Override
        public boolean keyPressed(int key, int scan, int modifiers) {
            if (super.keyPressed(key, scan, modifiers)) return true;
            if (key != 256 && !Minecraft.getInstance().options.keyInventory.matches(key, scan)) return false;
            back.send(Unit.INSTANCE);
            return true;
        }
    }
}
