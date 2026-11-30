package pzremedy.zb;

import java.util.ArrayList;
import me.zed_0xff.zombie_buddy.Patch;
import pzremedy.Hooks;

/** ScriptParser.parseTokens: the same tokens in linear time. */
@Patch(className = "zombie.scripting.ScriptParser", methodName = "parseTokens", strictMatch = true)
public final class PatchParseTokens {
    private PatchParseTokens() {}

    @Patch.OnEnter(skipOn = true)
    public static boolean enter(String text, @Patch.Local("pzrTokens") ArrayList<String> tokens) {
        if (!Hooks.viaZombieBuddy()) return false;
        tokens = Hooks.parseTokens(text);
        return tokens != null;
    }

    @Patch.OnExit
    public static void exit(String text, @Patch.Return(readOnly = false) ArrayList<String> result,
                            @Patch.Local("pzrTokens") ArrayList<String> tokens) {
        if (tokens != null) result = tokens;
    }
}
