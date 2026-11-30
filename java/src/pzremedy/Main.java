package pzremedy;

/** ZombieBuddy runs this when it loads PZRemedy's jar; the patches are in pzremedy.zb. */
public final class Main {
    private Main() {}

    public static void main(String[] args) {
        if (Hooks.agent()) {
            Log.info("ZombieBuddy loaded PZRemedy too; the Java agent already does the work");
            return;
        }
        Hooks.announce("through ZombieBuddy (folder scan from mod loading on, Viewpoint pack paths)");
        // At start-up, Java mods after PZRemedy in the mod list get their patches batched (put
        // PZRemedy first). If PZRemedy is only loaded later (a save with a different mod list),
        // there is no start-up to batch.
        if (!Hooks.mainMenuSeen()) Hooks.modsLoading();
    }
}
