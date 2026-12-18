package net.tupenter.mixin.client;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.ParseResults;
import com.mojang.brigadier.StringReader;
import com.mojang.brigadier.suggestion.Suggestions;
import com.mojang.brigadier.suggestion.SuggestionsBuilder;
import net.minecraft.client.gui.components.CommandSuggestions;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.util.FormattedCharSequence;
import net.minecraft.commands.SuggestionBox;
import net.minecraft.commands.suggestions.SuggestionContext;
import net.tupenter.TupenterModClient;
import net.tupenter.command.ChatInputStyler;
import net.tupenter.config.TupenterConfig;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.List;
import java.util.Locale;
import java.util.concurrent.CompletableFuture;

/**
 * Two Tupenter upgrades to the chat bar:
 *
 * 1. Chain-aware suggestions: on a "/a && /b" line, the suggestion parse is
 *    re-rooted to the segment the cursor is in — the line is truncated at
 *    that segment's end and the parse starts at its '/', so autocomplete,
 *    error text, and suggestion ranges all stay in real-input coordinates
 *    (no offset remapping anywhere downstream).
 *
 * 2. Tupenter-aware highlighting: formatChat is taken over for chained
 *    lines, marker-bearing commands, and #directive lines
 *    (ChatInputStyler decides and styles).
 */
@Mixin(CommandSuggestions.class)
public abstract class MixinCommandSuggestions {

    @Shadow
    @Final
    private EditBox input;

    @Shadow
    private CompletableFuture<Suggestions> pendingSuggestions;

    @Shadow
    @Final
    private List<FormattedCharSequence> commandUsage;

    @Shadow
    private boolean allowSuggestions;

    @Shadow
    public abstract void showSuggestions(boolean narrated);

    @Unique
    private boolean tupenter$reroot;
    @Unique
    private int tupenter$cmdStart;
    @Unique
    private int tupenter$segEnd;

    /**
     * Inside an open $...$ marker, the command tree has nothing useful to
     * say — suggest Tupenter's variables and functions instead, anchored at
     * the identifier being typed ($clien| completes to client.*).
     */
    @Inject(method = "updateCommandInfo", at = @At("HEAD"), cancellable = true)
    private void tupenter$markerSuggestions(CallbackInfo ci) {
        if (!TupenterConfig.INSTANCE.enhancedCommandParsingEnabled) {
            return;
        }
        String text = this.input.getValue();
        // markers only evaluate on command (/) and directive (#) lines — see
        // MixinConnection. In plain chat a $...$ is literal, so don't offer
        // variable/function suggestions into it (matches auto-bracket's gate).
        String lead = text.stripLeading();
        if (!lead.startsWith("/") && !lead.startsWith("#")) {
            return;
        }
        int cursor = this.input.getCursorPosition();
        net.tupenter.command.ExpressionCompletion.Result completion =
                net.tupenter.command.ExpressionCompletion.forLine(text, cursor);
        if (completion == null) {
            return; // plain command text: Brigadier's suggestions
        }
        SuggestionsBuilder builder = new SuggestionsBuilder(text.substring(0, cursor), completion.start());
        for (String name : completion.suggestions()) {
            builder.suggest(name);
        }
        this.commandUsage.clear();
        this.pendingSuggestions = CompletableFuture.completedFuture(builder.build());
        if (this.allowSuggestions) {
            showSuggestions(false);
        }
        ci.cancel();
    }

    @Redirect(method = "updateCommandInfo", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/gui/components/EditBox;getValue()Ljava/lang/String;"))
    private String tupenter$chainAwareValue(EditBox box) {
        String full = box.getValue();
        tupenter$reroot = false;
        net.tupenter.command.ChainSuggestionScope.clear();
        if (!ChatInputStyler.chainRerootEnabled() || full.isEmpty()) {
            return full;
        }
        int[] target = ChatInputStyler.rerootTarget(full, box.getCursorPosition());
        if (target == null) {
            return full;
        }
        tupenter$reroot = true;
        tupenter$cmdStart = target[0];
        tupenter$segEnd = target[1];
        // an ask-the-server suggestion has to be asked about this segment only
        net.tupenter.command.ChainSuggestionScope.reroot(target[0]);
        String truncated = full.substring(0, target[1]);
        // '#'-led lines (prefixes, directives) must still take vanilla's
        // COMMAND branch: mask everything before the inner '/' with spaces
        // and force a '/' at position 0 — the parse redirect starts at the
        // real command anyway, and positions stay 1:1 with the input
        if (truncated.charAt(0) != '/') {
            char[] chars = truncated.toCharArray();
            chars[0] = '/';
            for (int i = 1; i < target[0]; i++) {
                chars[i] = ' ';
            }
            truncated = new String(chars);
        }
        return truncated;
    }

    @Redirect(method = "updateCommandInfo", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/gui/components/EditBox;getCursorPosition()I"))
    private int tupenter$chainAwareCursor(EditBox box) {
        int cursor = box.getCursorPosition();
        if (!tupenter$reroot) {
            return cursor;
        }
        return Math.min(Math.max(cursor, tupenter$cmdStart + 1), tupenter$segEnd);
    }

    /**
     * Parse for suggestions — twice when markers are involved: the real
     * text first, then with every $...$ span masked to same-length '0's,
     * keeping whichever parse got further. Numeric argument slots accept
     * the mask, so /setblock ~ ~ ~$1+2$ mine| still completes the block
     * argument; positions stay 1:1 with the real input either way.
     */
    @Redirect(method = "updateCommandInfo", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/commands/SuggestionBox;parse(Lcom/mojang/brigadier/StringReader;Lnet/minecraft/commands/suggestions/SuggestionContext;)Lnet/minecraft/commands/SuggestionBox$Result;"))
    private SuggestionBox.Result tupenter$chainAwareParse(SuggestionBox box, StringReader reader, SuggestionContext source) {
        if (tupenter$reroot) {
            reader.setCursor(tupenter$cmdStart + 1); // just past the segment's '/'
        }
        int start = reader.getCursor();
        SuggestionBox.Result first = box.parse(reader, source);
        if (!TupenterConfig.INSTANCE.enhancedCommandParsingEnabled) {
            return first;
        }
        String text = reader.getString();
        String masked = TupenterModClient.smartMaskMarkers(text);
        if (masked.equals(text)) {
            return first;
        }
        StringReader maskedReader = new StringReader(masked);
        maskedReader.setCursor(start);
        SuggestionBox.Result second = box.parse(maskedReader, source);
        return second.parseResults().getReader().getCursor() > first.parseResults().getReader().getCursor() ? second : first;
    }

    /**
     * Guard the vanilla completion call: with a rerooted parse (chains,
     * #directives), dragging the cursor before the parse's start node makes
     * Brigadier's findSuggestionContext throw "Can't find node before cursor"
     * — which crashed the game mid-drag. No suggestions for that frame is the
     * right outcome (you're selecting text, not completing), so swallow it.
     */
    @Redirect(method = "updateCommandInfo", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/commands/SuggestionBox$Result;computeSuggestions(I)Ljava/util/concurrent/CompletableFuture;"))
    private CompletableFuture<Suggestions> tupenter$safeCompletion(SuggestionBox.Result parse, int cursor) {
        try {
            return parse.computeSuggestions(cursor);
        } catch (RuntimeException ex) {
            return Suggestions.empty(); // Brigadier's empty() is already a completed future
        }
    }

    @Inject(method = "formatChat", at = @At("HEAD"), cancellable = true)
    private void tupenter$formatChat(String partial, int offset, CallbackInfoReturnable<FormattedCharSequence> cir) {
        String full = this.input.getValue();
        if (ChatInputStyler.shouldStyle(full)) {
            cir.setReturnValue(ChatInputStyler.format(full, partial, offset));
        }
    }
}
